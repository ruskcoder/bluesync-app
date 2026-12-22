//! FaceTime calls, on top of rustpush's `facetime` (signaling) and `avconference` (media).
//!
//! Media crosses this boundary encoded in both directions. Kotlin owns capture, `MediaCodec` and
//! the speaker; Rust packetizes, encrypts and sends what it is handed, and hands back whole
//! Annex-B access units and audio frames as they arrive. Nothing here touches pixels or PCM.
//!
//! One [`FaceTime`] per session pumps the push socket for FaceTime traffic. Each call is a
//! [`FaceTimeCall`]; its media is driven by a task that follows the AV session's control channel —
//! which streams to send on, who is in the call, rate and key-frame requests — and rebuilds the
//! senders whenever that changes.

use std::{
    collections::HashMap,
    net::{IpAddr, UdpSocket},
    sync::{atomic::{AtomicBool, Ordering}, Arc, Mutex, Weak},
};

use log::{debug, info, warn};
use rustpush::{
    avconference::{
        AVControlCommand, AVSession, AudioSender, ChannelFrame, ChannelMessage, ChannelType,
        DecoderConfiguration, ImageDescription, VCControlData, VCGenerateKeyFrame, VideoFrameInfo, VideoRotation, VideoSender,
    },
    facetime::{FTClient, FTMember, FTMessage, FTMode, FTSession},
    APSMessage,
};
use tokio::sync::broadcast;
use uuid::Uuid;

use super::{session::Session, ImError, Result};
use crate::api::api;

const CAMERA_GROUP: u32 = 1;
/// How often each remote participant is asked for its stream group state.
const STREAM_STATE_POLL: std::time::Duration = std::time::Duration::from_secs(1);
const MIC_GROUP: u32 = 2;
const SCREEN_GROUP: u32 = 3;
/// System audio (`sysa`): what an iPhone plays while it shares its screen. Its own stream, AAC-ELD
/// at 48kHz (payload 101, 40ms packets) on a 48kHz clock, as rustpush's `AVConfig` negotiates it.
const SYSTEM_AUDIO_GROUP: u32 = 4;

/// Payload types as they appear on the wire, which is also how Kotlin names them.
const PT_EVS: u8 = 108;

/// How many received audio frames to dump as hex, while the AAC-ELD framing is being worked out.
const AUDIO_DUMP_FRAMES: u32 = 250;

fn hex(data: &[u8]) -> String {
    data.iter().map(|b| format!("{b:02x}")).collect()
}
const PT_AAC_ELD: u8 = 104;
const PT_AAC_ELD_48: u8 = 101;

/// RTP clocks per stream group (`StreamId::clock_rate`): camera and microphone run at 24kHz,
/// screen sharing at 48kHz.
const CAMERA_CLOCK: u64 = 24_000;
const MIC_CLOCK: u64 = 24_000;
const SCREEN_CLOCK: u64 = 48_000;

/// Where a call stands, as the call UI needs it.
#[derive(uniffi::Enum, Debug, Clone, Copy, PartialEq, Eq)]
pub enum CallState {
    RingingIn,
    RingingOut,
    Connecting,
    Connected,
    Ended,
}

#[derive(uniffi::Record, Debug, Clone)]
pub struct CallMember {
    pub id: u64,
    pub handle: String,
}

/// Told about calls that ring this device.
#[uniffi::export(with_foreign)]
pub trait FaceTimeListener: Send + Sync + std::fmt::Debug {
    fn on_incoming_call(&self, call: Arc<FaceTimeCall>, caller: String, video: bool);
}

/// Everything one call reports back. Called from protocol threads; must not block.
#[uniffi::export(with_foreign)]
pub trait CallEvents: Send + Sync + std::fmt::Debug {
    fn on_state(&self, state: CallState);
    fn on_participants(&self, participants: Vec<CallMember>);
    /// New decoder configuration for a remote stream, as Annex-B parameter sets.
    fn on_video_config(&self, participant: u64, screen: bool, hevc: bool, parameter_sets: Vec<u8>, width: i32, height: i32);
    /// One Annex-B access unit for a remote stream, judged by the sender's own frame numbering
    /// (see [FrameChain]). `lost`: a frame it builds on never arrived, so it must not be decoded —
    /// the decoder waits, and a recovery frame is asked for. `recovers`: predicted only from a
    /// long-term reference that did arrive whole, so decoding can resume on it without an IDR.
    fn on_video_sample(&self, participant: u64, screen: bool, data: Vec<u8>, pts_us: i64, lost: bool, recovers: bool);
    /// The remote camera's orientation, clockwise degrees.
    fn on_video_rotation(&self, participant: u64, degrees: i32);
    /// Which of a participant's video streams are on, from its stream group state. A stream that
    /// stops (screen sharing ended, camera turned off) sends no last frame, so this is the only
    /// sign that its picture should go away.
    fn on_remote_video_state(&self, participant: u64, camera: bool, screen: bool);
    /// Whether a participant's microphone is muted, sent when it changes.
    fn on_remote_audio_state(&self, participant: u64, muted: bool);
    /// One codec frame from a remote audio stream: the microphone, or with `screen` the system
    /// audio that comes with a screen share. The two need their own decoders.
    fn on_audio_frame(&self, participant: u64, screen: bool, payload_type: u8, frame: Vec<u8>);
    fn on_key_frame_requested(&self, screen: bool);
    fn on_target_bitrate(&self, screen: bool, bits_per_second: u32);
    fn on_ended(&self, reason: Option<String>);
}

/// The FaceTime client for a session, and the calls it knows about.
#[derive(uniffi::Object)]
pub struct FaceTime {
    client: Arc<FTClient>,
    calls: Mutex<HashMap<String, Arc<FaceTimeCall>>>,
    listener: Arc<dyn FaceTimeListener>,
    me: Weak<FaceTime>,
}

#[uniffi::export(async_runtime = "tokio")]
impl Session {
    /// Build the FaceTime client and start listening for calls. Needs a registered account.
    pub async fn start_facetime(&self, listener: Arc<dyn FaceTimeListener>) -> Result<Arc<FaceTime>> {
        let client = self.require_client().await?;
        let ft = api::make_facetime(self.dir.clone(), &self.conn, &client).await;
        ft.set_local_interfaces(&local_interfaces()).await;

        let facetime = Arc::new_cyclic(|me| FaceTime {
            client: ft,
            calls: Mutex::new(HashMap::new()),
            listener,
            me: me.clone(),
        });

        let pump = Arc::downgrade(&facetime);
        let mut aps = api::subscribe_conn(&self.conn);
        tokio::spawn(async move {
            loop {
                let message = match aps.recv().await {
                    Ok(message) => message,
                    Err(broadcast::error::RecvError::Lagged(skipped)) => {
                        warn!("FaceTime push reader lagged, dropped {skipped}");
                        continue;
                    }
                    Err(broadcast::error::RecvError::Closed) => break,
                };
                let Some(facetime) = pump.upgrade() else { break };
                // Each message on its own task, awaited so they still go in order: rustpush has
                // `expect`s and `unwrap`s on what comes off the wire, and a panic here used to end
                // this loop, after which no call ever rang again until the app restarted.
                if let Err(err) = tokio::spawn(async move { facetime.handle(message).await }).await {
                    warn!("FaceTime: handling a push panicked; carrying on: {err}");
                }
            }
            info!("FaceTime push reader stopped");
        });

        Ok(facetime)
    }
}

#[uniffi::export(async_runtime = "tokio")]
impl FaceTime {
    /// Ring `handles` from our first handle. The call starts out ringing; media follows once
    /// somebody answers.
    ///
    /// When a call with exactly these people is already going on without us (a group call we
    /// missed, declined or left), this joins that call instead of starting a second one beside it,
    /// the way an iPhone's FaceTime button in a group offers "Join".
    ///
    /// Never for one person: a one-to-one conversation's session outlives the call, with the other
    /// side still marked active, so "joining" it rang nobody and the call sat there until it was
    /// hung up — which is why calling someone took several tries.
    pub async fn place_call(&self, handles: Vec<String>, video: bool) -> Result<Arc<FaceTimeCall>> {
        if handles.len() > 1 {
            if let Some(guid) = self.ongoing_with(&handles).await {
                return self.join_call(guid, video).await;
            }
        }
        let my_handle = self
            .client
            .identity
            .get_handles()
            .await
            .into_iter()
            .next()
            .ok_or_else(|| ImError::msg("This account has no handle to call from"))?;

        let interfaces = local_interfaces();
        info!("FaceTime: placing {} call to {} handle(s), local interfaces {:?}",
            if video { "video" } else { "audio" }, handles.len(), interfaces);
        self.client.set_local_interfaces(&interfaces).await;

        let guid = Uuid::new_v4().to_string().to_uppercase();
        let call = self.track(&guid, handles.clone(), CallState::RingingOut, video);
        if let Err(err) = self.client.create_session(guid.clone(), my_handle, &handles, video).await {
            warn!("FaceTime: placing call {guid} failed: {err} ({err:?})");
            self.forget(&guid);
            return Err(err.into());
        }
        info!("FaceTime: call {guid} is ringing");
        call.start_media().await;
        call.give_up_ringing(CallState::RingingOut, std::time::Duration::from_secs(60));
        Ok(call)
    }

    /// Whether a call with exactly these people is going on without us, the one [place_call] would
    /// join. The chat header asks this to offer "Join" instead of the plain FaceTime button.
    pub async fn has_ongoing(&self, handles: Vec<String>) -> bool {
        handles.len() > 1 && self.ongoing_with(&handles).await.is_some()
    }

    /// Join a call that is already going on, by its conversation id.
    pub async fn join_call(&self, guid: String, video: bool) -> Result<Arc<FaceTimeCall>> {
        self.client.set_local_interfaces(&local_interfaces()).await;
        let mine = my_handles(&self.client).await;
        let remote = {
            let state = self.client.state.read().await;
            let session = state.sessions.get(&guid).ok_or_else(|| ImError::msg("That call is over"))?;
            remote_members(session, &mine)
        };
        info!("FaceTime: joining ongoing call {guid} with {} other(s)", remote.len());
        let call = self.track(&guid, remote, CallState::Connecting, video);
        {
            let mut state = self.client.state.write().await;
            let joined = match state.sessions.get_mut(&guid) {
                Some(session) => {
                    drop_stale_connection(session).await;
                    // As chosen now, not as the conversation's previous call left it: joining as
                    // audio after a video call in the same group announced us as video.
                    session.is_video = video;
                    self.client.join(session, false).await.map_err(ImError::from)
                }
                None => Err(ImError::msg("That call is over")),
            };
            if let Err(err) = joined {
                warn!("FaceTime: joining call {guid} failed: {err}");
                drop(state);
                self.forget(&guid);
                return Err(err);
            }
        }
        call.start_media().await;
        call.give_up_ringing(CallState::Connecting, std::time::Duration::from_secs(30));
        Ok(call)
    }

    /// Tell the client which local addresses to offer the relay, after a network change.
    pub async fn set_local_interfaces(&self, addresses: Vec<String>) {
        let parsed: Vec<IpAddr> = addresses.iter().filter_map(|a| a.parse().ok()).collect();
        let interfaces = if parsed.is_empty() { local_interfaces() } else { parsed };
        self.client.set_local_interfaces(&interfaces).await;
    }
}

impl FaceTime {
    fn track(&self, guid: &str, remote: Vec<String>, state: CallState, video: bool) -> Arc<FaceTimeCall> {
        let mut calls = self.calls.lock().unwrap();
        if let Some(call) = calls.get(guid) {
            return call.clone();
        }
        let call = Arc::new(FaceTimeCall {
            guid: guid.to_string(),
            client: self.client.clone(),
            owner: self.me.clone(),
            remote,
            video,
            state: Mutex::new(state),
            events: Mutex::new(None),
            media: Arc::new(Media::default()),
        });
        call.media.video_on.store(video, Ordering::Relaxed);
        calls.insert(guid.to_string(), call.clone());
        call
    }

    /// A call somebody else is in right now whose other members are exactly `handles`, and that we
    /// are not connected to.
    async fn ongoing_with(&self, handles: &[String]) -> Option<String> {
        let wanted: std::collections::HashSet<String> = handles.iter().map(|h| h.to_lowercase()).collect();
        let mine = my_handles(&self.client).await;
        let token = { use base64::Engine; base64::engine::general_purpose::STANDARD.encode(self.client.conn.get_token().await) };
        let state = self.client.state.read().await;
        state.sessions.values()
            .filter(|s| s.connection.is_none() && !self.calls.lock().unwrap().contains_key(&s.group_id))
            .filter(|s| s.participants.values().any(|p| p.active.is_some() && p.token.as_deref() != Some(token.as_str())))
            .find(|s| {
                let members: std::collections::HashSet<String> = remote_members(s, &mine).iter().map(|h| h.to_lowercase()).collect();
                members == wanted
            })
            .map(|s| s.group_id.clone())
    }

    fn call(&self, guid: &str) -> Option<Arc<FaceTimeCall>> {
        self.calls.lock().unwrap().get(guid).cloned()
    }

    fn forget(&self, guid: &str) {
        self.calls.lock().unwrap().remove(guid);
    }

    async fn handle(&self, message: APSMessage) {
        let event = match self.client.handle(message).await {
            Ok(Some(event)) => event,
            Ok(None) => return,
            Err(err) => {
                warn!("FaceTime push failed: {err}");
                return;
            }
        };
        info!("FaceTime event {event:?}");
        match event {
            FTMessage::Ring { guid } => self.ring(&guid, None).await,
            FTMessage::JoinEvent { guid, ring: true, handle, .. } => self.ring(&guid, Some(handle)).await,
            FTMessage::AddMembers { guid, ring: true, .. } => self.ring(&guid, None).await,
            FTMessage::JoinEvent { guid, .. } | FTMessage::AddMembers { guid, .. } => {
                if let Some(call) = self.call(&guid) {
                    call.participants_changed().await;
                }
            }
            FTMessage::LeaveEvent { guid, .. } | FTMessage::RemoveMembers { guid, .. } => {
                let Some(call) = self.call(&guid) else { return };
                if !call.anyone_else_active().await {
                    call.end(None).await;
                } else {
                    call.participants_changed().await;
                }
            }
            FTMessage::Decline { guid } => {
                let Some(call) = self.call(&guid) else { return };
                // Somebody else turning down the same group invitation that is ringing us is no
                // reason for ours to stop; our own other devices answer as RespondedElsewhere.
                if call.current_state() == CallState::RingingIn {
                    return;
                }
                // A group call is over only once everyone has declined and nobody is in it. Ending
                // it on the first decline hung up on the people who had answered or were ringing.
                let declined = call.media.declines.fetch_add(1, Ordering::Relaxed) as usize + 1;
                if call.remote.len() <= 1 || (declined >= call.remote.len() && !call.anyone_else_active().await) {
                    call.end(Some("Declined".to_string())).await;
                } else {
                    info!("FaceTime: {declined} of {} declined call {guid}; still going", call.remote.len());
                    call.participants_changed().await;
                }
            }
            FTMessage::RespondedElsewhere { guid } => {
                if let Some(call) = self.call(&guid) {
                    if call.current_state() == CallState::RingingIn {
                        call.end(Some("Answered on another device".to_string())).await;
                    }
                }
            }
            _ => {}
        }
    }

    /// An invitation for us. Raised once per call however many messages announce it.
    ///
    /// `rang_by` is whoever's join rang us, when the message says. Without it the caller was the
    /// first of a `HashSet`: any member of a group, in no particular order.
    async fn ring(&self, guid: &str, rang_by: Option<String>) {
        if self.call(guid).is_some() {
            return;
        }
        let mine = my_handles(&self.client).await;
        let (caller, remote, video) = {
            let mut state = self.client.state.write().await;
            let Some(session) = state.sessions.get_mut(guid) else {
                warn!("FaceTime: ring for unknown call {guid}");
                return;
            };
            // Every path here is one rustpush already decided rings us (an invitation, a join into
            // an empty call from someone else, or our being added). iPhones reuse a conversation's
            // id for every call with the same people, so the mode the last call left behind
            // (Missed, or Outgoing for one we placed) is no reason to stay quiet for this one. Only
            // a call we are connected to ourselves is not ours to ring for.
            if matches!(session.mode, Some(FTMode::Outgoing)) && session.connection.is_some() {
                info!("FaceTime: not ringing for {guid}: it is our own call");
                return;
            }
            session.mode = Some(FTMode::Incoming);
            // A connection still attached from an earlier call in this conversation is dead: its
            // control channel went with that call, and answering on it would bring up no media.
            drop_stale_connection(session).await;
            let mut remote = remote_members(session, &mine);
            let caller = rang_by
                .filter(|h| !h.is_empty() && !is_mine(h, session, &mine))
                .or_else(|| remote.first().cloned())
                .unwrap_or_default();
            // The caller first, so whatever reads only the first handle names the right person.
            if !caller.is_empty() {
                remote.retain(|h| !h.eq_ignore_ascii_case(&caller));
                remote.insert(0, caller.clone());
            }
            (caller, remote, session.is_video)
        };
        info!("FaceTime: ringing for {guid} from {caller}, {} in it besides us", remote.len());
        let call = self.track(guid, remote, CallState::RingingIn, video);
        call.give_up_ringing(CallState::RingingIn, std::time::Duration::from_secs(90));
        self.listener.on_incoming_call(call, caller, video);
    }
}

/// Every handle this account answers to, lowercased. A session only records the handle each
/// message reached us on, so its member list can still name our phone number when the call came
/// to our email, and a call with one other person read as a group of two.
async fn my_handles(client: &FTClient) -> std::collections::HashSet<String> {
    client.identity.get_handles().await.into_iter().map(|h| h.to_lowercase()).collect()
}

fn is_mine(handle: &str, session: &FTSession, mine: &std::collections::HashSet<String>) -> bool {
    mine.contains(&handle.to_lowercase()) || session.my_handles.iter().any(|h| h.eq_ignore_ascii_case(handle))
}

/// Drop an AV session left on a conversation by a call that is over. Its control channel was taken
/// by that call's media task, so a call that reuses it never hears which streams to send on: it
/// connects with no audio and no video in either direction.
async fn drop_stale_connection(session: &mut FTSession) {
    let stale = match &session.connection {
        Some(connection) => connection.control.lock().await.is_none(),
        None => false,
    };
    if !stale {
        return;
    }
    info!("FaceTime: dropping the dead AV session left on {}", session.group_id);
    if let Some(connection) = session.connection.take() {
        tokio::spawn(async move {
            if let Err(err) = connection.link.unalloc_bind().await {
                warn!("FaceTime: unbinding a dead AV session failed: {err}");
            }
        });
    }
}

/// Everyone in a conversation but us: its members, and anyone in the call the member list has not
/// caught up with. Link guests (`temp:` handles) are left out; they name no conversation.
fn remote_members(session: &FTSession, mine: &std::collections::HashSet<String>) -> Vec<String> {
    let mut members: Vec<String> = session.members.iter().map(|m| m.handle.clone()).collect();
    members.sort();
    let mut joined: Vec<String> = session
        .participants
        .values()
        .filter(|p| p.active.is_some())
        .map(|p| p.handle.clone())
        .collect();
    joined.sort();
    let mut seen = std::collections::HashSet::new();
    members
        .into_iter()
        .chain(joined)
        .filter(|h| !h.is_empty() && !h.starts_with("temp:") && !is_mine(h, session, mine))
        .filter(|h| seen.insert(h.to_lowercase()))
        .collect()
}

/// The senders for one call, rebuilt whenever the AV session changes what we should send on.
#[derive(Default)]
struct Media {
    audio: Mutex<Option<AudioSender>>,
    camera: Mutex<Option<(VideoSender, u16, u16)>>,
    screen: Mutex<Option<(VideoSender, u16, u16)>>,
    /// The conversation activity session our screen share is announced under, while sharing.
    screen_activity: Mutex<Option<String>>,
    /// The parameter sets most recently handed over, per source, replayed into a new sender.
    camera_config: Mutex<Option<DecoderConfiguration>>,
    screen_config: Mutex<Option<DecoderConfiguration>>,
    layout: Mutex<Layout>,
    /// The encoder sizes Kotlin last prepared, so senders can be rebuilt without asking again.
    camera_size: Mutex<Option<(u16, u16)>>,
    screen_size: Mutex<Option<(u16, u16)>>,
    audio_payload: Mutex<u8>,
    muted: std::sync::atomic::AtomicBool,
    /// One-shot log flags, re-armed whenever the senders are rebuilt.
    /// The control stream id each remote video stream arrives with, which a key-frame request names.
    remote_stream_ids: Mutex<HashMap<(u64, bool), u32>>,
    key_frame_requests: Mutex<HashMap<(u64, bool), std::time::Instant>>,
    /// One timebase for every stream we send, started when the call connects. Each source's own
    /// clock (camera timestamps count from boot, the microphone from zero) is pinned to it at its
    /// first frame, so audio and video carry RTP timestamps the receiver can line up.
    clock_epoch: Mutex<Option<std::time::Instant>>,
    /// Per source (audio, camera, screen): microseconds to add to its own timestamps.
    clock_offsets: Mutex<HashMap<u8, i64>>,
    /// The camera bitrate the AV session last asked for, replayed to a listener that attaches late.
    last_bitrate: std::sync::atomic::AtomicU32,
    /// Whether our camera stream is on, as the remote side should be told.
    video_on: AtomicBool,
    /// Audio frames logged so far in each direction, for the hex dumps below.
    rx_audio_logged: std::sync::atomic::AtomicU32,
    /// System-audio packets received, to show whether a screen share's sound arrives at all.
    rx_system_audio: std::sync::atomic::AtomicU32,
    tx_audio_logged: std::sync::atomic::AtomicU32,
    /// Bumped on every participant change, so a delayed "everyone left" check can tell it is stale.
    empty_generation: std::sync::atomic::AtomicU64,
    audio_sent: AtomicBool,
    camera_irap_logged: AtomicBool,
    screen_irap_logged: AtomicBool,
    camera_sent: AtomicBool,
    screen_sent: AtomicBool,
    audio_dropped: AtomicBool,
    video_dropped: AtomicBool,
    /// Set when a sender is (re)built: it sends nothing until a key frame, since a delta frame the
    /// receiver has no reference for is decoded into garbage, and an iPhone shown one asks for a
    /// key frame over and over instead of showing the stream.
    camera_awaiting_key: AtomicBool,
    screen_awaiting_key: AtomicBool,
    /// Key frames sent on the screen stream, each logged, to show whether requests are answered.
    screen_key_frames: std::sync::atomic::AtomicU32,
    /// Declines received for this call, so a group call ends only once everyone has said no.
    declines: std::sync::atomic::AtomicU32,
    /// Per participant: when their microphone audio last arrived, and how many frames so far. Used
    /// to log gaps in it, so a call shows how an iPhone's mute arrives (it is not a control message).
    rx_audio_seen: Mutex<HashMap<u64, (std::time::Instant, u64)>>,
    /// Per participant: whether their microphone was last reported muted, so a change is sent once.
    remote_muted: Mutex<HashMap<u64, bool>>,
    /// Each participant's stream group state as last reported, so a repeated answer to our
    /// polling is not logged again.
    remote_groups: Mutex<HashMap<u64, HashMap<u32, u8>>>,
}

impl Media {
    /// `source_us` on the call's shared timebase, in microseconds.
    fn shared_us(&self, source: u8, source_us: i64) -> i64 {
        let epoch = *self.clock_epoch.lock().unwrap().get_or_insert_with(std::time::Instant::now);
        let mut offsets = self.clock_offsets.lock().unwrap();
        let offset = *offsets.entry(source).or_insert_with(|| epoch.elapsed().as_micros() as i64 - source_us);
        (source_us + offset).max(0)
    }
}

const SOURCE_AUDIO: u8 = 0;
const SOURCE_CAMERA: u8 = 1;
const SOURCE_SCREEN: u8 = 2;

/// True the first time it is called after the flag was last cleared.
fn first(flag: &AtomicBool) -> bool {
    !flag.swap(true, Ordering::Relaxed)
}

/// What the AV session last said to send on: `None` streams means one-to-one (U1) mode.
#[derive(Default, Clone)]
struct Layout {
    known: bool,
    streams: Option<HashMap<u32, Vec<u32>>>,
    active: bool,
}

#[derive(uniffi::Object)]
pub struct FaceTimeCall {
    guid: String,
    client: Arc<FTClient>,
    owner: Weak<FaceTime>,
    remote: Vec<String>,
    video: bool,
    state: Mutex<CallState>,
    events: Mutex<Option<Arc<dyn CallEvents>>>,
    media: Arc<Media>,
}

#[uniffi::export(async_runtime = "tokio")]
impl FaceTimeCall {
    pub fn remote_handles(&self) -> Vec<String> {
        self.remote.clone()
    }

    pub fn is_video(&self) -> bool {
        self.video
    }

    pub fn set_events(&self, events: Option<Arc<dyn CallEvents>>) {
        // The first bitrate target usually arrives before the call screen is listening.
        let bitrate = self.media.last_bitrate.load(Ordering::Relaxed);
        if let (Some(events), true) = (&events, bitrate != 0) {
            events.on_target_bitrate(false, bitrate);
        }
        *self.events.lock().unwrap() = events.clone();
        // What happened before anyone was listening is otherwise lost: `set_state` drops it. A call
        // joined into one already going on connects within moments, often before the call screen
        // attaches, and a lost Connected left it never starting its microphone or camera.
        if let Some(events) = events {
            match self.current_state() {
                CallState::Connected => events.on_state(CallState::Connected),
                CallState::Ended => events.on_ended(None),
                _ => {}
            }
        }
    }

    /// Everyone this call is with as the conversation stands now, which can be more than it rang
    /// with: a group's members arrive over several messages, and people join and get added. What
    /// the call was set up with is kept too, so nobody it once named is lost.
    pub async fn current_handles(&self) -> Vec<String> {
        let mine = my_handles(&self.client).await;
        let live = {
            let state = self.client.state.read().await;
            state.sessions.get(&self.guid).map(|s| remote_members(s, &mine)).unwrap_or_default()
        };
        let mut seen = std::collections::HashSet::new();
        self.remote.iter().cloned().chain(live).filter(|h| seen.insert(h.to_lowercase())).collect()
    }

    /// The audio payload this side sends: EVS when the app has an EVS codec, AAC-ELD otherwise.
    pub fn set_audio_payload(&self, payload_type: u8) {
        *self.media.audio_payload.lock().unwrap() = payload_type;
        if let Some(sender) = self.media.audio.lock().unwrap().as_mut() {
            sender.set_payload_type(payload_type);
        }
    }

    /// Answer a ringing incoming call.
    pub async fn accept(self: Arc<Self>, video: bool) -> Result<()> {
        // Answered twice (the call screen and a headset, or Telecom and the notification): a second
        // join re-announces us and races the first one's media setup.
        if self.current_state() != CallState::RingingIn {
            info!("FaceTime: call {} already answered ({:?})", self.guid, self.current_state());
            return Ok(());
        }
        // What the remote side is told about our camera follows the answer, not the offer: a video
        // call answered as audio said our camera was on and sent nothing, a black tile on their end.
        self.media.video_on.store(video, Ordering::Relaxed);
        self.client.set_local_interfaces(&local_interfaces()).await;
        self.set_state(CallState::Connecting);
        {
            let mut state = self.client.state.write().await;
            let session = state
                .sessions
                .get_mut(&self.guid)
                .ok_or_else(|| ImError::msg("The call is gone"))?;
            drop_stale_connection(session).await;
            if video && !session.is_video {
                session.is_video = true;
            }
            if let Err(err) = self.client.join(session, false).await {
                warn!("FaceTime: answering call {} failed: {err} ({err:?})", self.guid);
                drop(state);
                // Said so, rather than left at Connecting with a screen that never gets anywhere.
                self.end(Some("The call could not be answered".to_string())).await;
                return Err(err.into());
            }
        }
        info!("FaceTime: answered call {}", self.guid);
        self.start_media().await;
        self.give_up_ringing(CallState::Connecting, std::time::Duration::from_secs(30));
        Ok(())
    }

    /// Turn down a ringing incoming call.
    pub async fn decline(&self) -> Result<()> {
        {
            let mut state = self.client.state.write().await;
            if let Some(session) = state.sessions.get_mut(&self.guid) {
                self.client.decline_invite(session).await?;
            }
        }
        self.finish(None);
        Ok(())
    }

    /// Leave the call, an outgoing one that is still ringing included.
    pub async fn hang_up(&self) -> Result<()> {
        self.drop_senders();
        {
            let mut state = self.client.state.write().await;
            if let Some(session) = state.sessions.get_mut(&self.guid) {
                if session.connection.is_some() {
                    self.client.leave(session).await?;
                }
            }
        }
        self.finish(None);
        Ok(())
    }

    /// Bring more people into the call. Apple rings them; they show up through the usual
    /// participant updates once they answer.
    pub async fn add_members(&self, handles: Vec<String>) -> Result<()> {
        let mut state = self.client.state.write().await;
        let session = state.sessions.get_mut(&self.guid).ok_or_else(|| ImError::msg("The call is gone"))?;
        let members = handles.into_iter().map(|handle| FTMember { nickname: None, handle }).collect();
        if let Err(err) = self.client.add_members(session, members, false, None).await {
            warn!("FaceTime: adding to call {} failed: {err} ({err:?})", self.guid);
            return Err(err.into());
        }
        info!("FaceTime: added members to call {}", self.guid);
        Ok(())
    }

    /// Muting keeps the audio stream running (silence is sent from Kotlin); nothing to signal.
    pub fn set_muted(&self, muted: bool) {
        self.media.muted.store(muted, std::sync::atomic::Ordering::Relaxed);
    }

    pub async fn set_video_enabled(&self, enabled: bool) -> Result<()> {
        self.media.video_on.store(enabled, Ordering::Relaxed);
        // Turning the camera on in an audio call: the stream state alone left the far end treating
        // it as FaceTime Audio. Ask for the upgrade the way an iPhone does, which also re-announces
        // us as a video participant. A no-op once the call is video.
        if enabled {
            if let Err(err) = self.client.upgrade_to_video(&self.guid, true).await {
                warn!("FaceTime: could not upgrade call {} to video: {err}", self.guid);
            }
        }
        if let Some(av) = self.av_session().await {
            av.set_video_enabled(enabled).await?;
        }
        if !enabled {
            *self.media.camera.lock().unwrap() = None;
            *self.media.camera_size.lock().unwrap() = None;
        }
        Ok(())
    }

    pub async fn set_screen_enabled(&self, enabled: bool) -> Result<()> {
        if let Some(av) = self.av_session().await {
            av.set_screen_enabled(enabled).await?;
        }
        // The stream alone is received but never shown: an iPhone presents a shared screen only
        // inside the screen-sharing activity, announced and ended over the conversation like its own.
        let previous = self.media.screen_activity.lock().unwrap().take();
        if let Some(activity) = previous {
            if let Err(err) = self.client.remove_activity(&self.guid, &activity).await {
                warn!("FaceTime: could not end screen-sharing activity: {err}");
            }
        }
        if enabled {
            match self.client.add_screen_share_activity(&self.guid).await {
                Ok(activity) => {
                    info!("FaceTime: started screen-sharing activity {activity}");
                    *self.media.screen_activity.lock().unwrap() = Some(activity);
                }
                Err(err) => warn!("FaceTime: could not start screen-sharing activity: {err}"),
            }
        }
        if !enabled {
            *self.media.screen.lock().unwrap() = None;
            *self.media.screen_size.lock().unwrap() = None;
        }
        Ok(())
    }

    /// One encoded HEVC access unit (or parameter-set frame when `config`) in Annex-B.
    pub fn send_video(&self, screen: bool, data: Vec<u8>, config: bool, width: u32, height: u32, rotation: i32, pts_us: i64) {
        let (slot, config_slot, clock) = if screen {
            (&self.media.screen, &self.media.screen_config, SCREEN_CLOCK)
        } else {
            (&self.media.camera, &self.media.camera_config, CAMERA_CLOCK)
        };
        if config {
            let desc = match ImageDescription::from_annex_b_hevc(&data, width as u16, height as u16) {
                Ok(desc) => DecoderConfiguration::ImageDescription(desc),
                Err(err) => {
                    warn!("Parameter sets not usable as an image description ({err}); sending them inline");
                    DecoderConfiguration::Raw(data, ChannelType::H265)
                }
            };
            *config_slot.lock().unwrap() = Some(desc);
            return;
        }
        let mut slot = slot.lock().unwrap();
        let Some((sender, w, h)) = slot.as_mut() else {
            if first(&self.media.video_dropped) {
                info!("FaceTime: dropping {} video ({width}x{height}): no sender yet", if screen { "screen" } else { "camera" });
            }
            return;
        };
        if *w != width as u16 || *h != height as u16 {
            // Resolution changed under the sender; the driver builds a fresh one on the next tick.
            *slot = None;
            return;
        }
        let awaiting = if screen { &self.media.screen_awaiting_key } else { &self.media.camera_awaiting_key };
        if awaiting.load(Ordering::Relaxed) {
            if !is_hevc_irap(&data) {
                return;
            }
            awaiting.store(false, Ordering::Relaxed);
        }
        sender.camera_source.orientation = rotation_from_degrees(rotation);
        // Parameter sets travel as a decoder configuration, never as frame data: Apple's receiver
        // configures from the description and does not pick them out of the stream. Encoders that
        // repeat VPS/SPS/PPS ahead of each IDR supply them here as well as (or instead of) through
        // a separate config buffer.
        let params: Vec<&[u8]> = nal_units(&data).filter(|nal| matches!((nal[0] >> 1) & 0x3f, 32..=34)).collect();
        if params.len() >= 3 {
            let annex: Vec<u8> = params.iter().flat_map(|nal| [&[0u8, 0, 0, 1][..], nal].concat()).collect();
            if let Ok(desc) = ImageDescription::from_annex_b_hevc(&annex, width as u16, height as u16) {
                *config_slot.lock().unwrap() = Some(DecoderConfiguration::ImageDescription(desc));
            }
        }
        let mut frames = Vec::new();
        if let Some(desc) = config_slot.lock().unwrap().clone() {
            // Sent with every key frame so a receiver that joins late can configure its decoder.
            if is_hevc_irap(&data) {
                frames.push(ChannelFrame::Configuration(desc));
            }
        }
        frames.extend(
            nal_units(&data)
                .filter(|nal| !matches!((nal[0] >> 1) & 0x3f, 32..=34))
                .map(|nal| ChannelFrame::Sample(nal.to_vec())),
        );
        let shared = self.media.shared_us(if screen { SOURCE_SCREEN } else { SOURCE_CAMERA }, pts_us);
        let timestamp = (shared as u64 * clock / 1_000_000) as u32;
        match sender.send_video_frame(frames, timestamp) {
            Ok(()) => {
                let flag = if screen { &self.media.screen_sent } else { &self.media.camera_sent };
                if first(flag) {
                    info!("FaceTime: first {} video frame sent ({} bytes, {width}x{height}) NALs {:?}, config {}",
                        if screen { "screen" } else { "camera" }, data.len(), nal_summary(&data),
                        config_slot.lock().unwrap().as_ref().map(describe_config).unwrap_or_else(|| "none".into()));
                }
                if is_hevc_irap(&data) && first(if screen { &self.media.screen_irap_logged } else { &self.media.camera_irap_logged }) {
                    info!("FaceTime: first {} key frame sent, NALs {:?}", if screen { "screen" } else { "camera" }, nal_summary(&data));
                }
                if screen && is_hevc_irap(&data) {
                    let n = self.media.screen_key_frames.fetch_add(1, Ordering::Relaxed) + 1;
                    info!("FaceTime: screen key frame #{n} sent ({} bytes)", data.len());
                }
            }
            Err(err) => warn!("FaceTime: video send failed: {err}"),
        }
    }

    /// One encoded audio frame. `samples` counts PCM samples at `sample_rate` since capture began.
    pub fn send_audio(&self, payload_type: u8, frame: Vec<u8>, samples: i64, sample_rate: u32) {
        let mut slot = self.media.audio.lock().unwrap();
        let Some(sender) = slot.as_mut() else {
            if first(&self.media.audio_dropped) {
                info!("FaceTime: dropping audio (payload {payload_type}): no sender yet");
            }
            return;
        };
        sender.set_payload_type(payload_type);
        let source_us = samples.max(0) * 1_000_000 / sample_rate.max(1) as i64;
        let shared = self.media.shared_us(SOURCE_AUDIO, source_us);
        let timestamp = (shared as u64 * MIC_CLOCK / 1_000_000) as u32;
        // Framed the way the receiving side splits it: one length byte ahead of the codec frame.
        let frame = if matches!(payload_type, PT_AAC_ELD | PT_AAC_ELD_48) && !frame.is_empty() && frame.len() <= 255 {
            let mut framed = Vec::with_capacity(frame.len() + 1);
            framed.push(frame.len() as u8);
            framed.extend_from_slice(&frame);
            framed
        } else {
            frame
        };
        let n = self.media.tx_audio_logged.fetch_add(1, Ordering::Relaxed);
        if n < AUDIO_DUMP_FRAMES / 5 {
            info!("FaceTime: tx audio #{n} pt={payload_type} ts={timestamp} len={} {}", frame.len(), hex(&frame));
        }
        match sender.send_audio_frame(&frame, timestamp) {
            Ok(()) => if first(&self.media.audio_sent) {
                info!("FaceTime: first audio frame sent (payload {payload_type}, {} bytes)", frame.len());
            },
            Err(err) => warn!("FaceTime: audio send failed: {err}"),
        }
    }

    /// Ask one remote stream for an IDR, over the AV session's control channel. Throttled, since
    /// a decoder waiting on one asks on every frame it has to throw away.
    /// Ask a remote stream for a frame to decode from. With `recovery`, the sender's own recovery
    /// path: a frame predicted from a long-term reference (FIR type 2), which is what an iPhone
    /// asks for after a loss and costs far less than an IDR. Without it, an IDR forced past the
    /// sender's throttling (type 4) — for a decoder that has nothing at all to build on.
    pub async fn request_key_frame(&self, participant: u64, screen: bool, recovery: bool) {
        {
            let mut last = self.media.key_frame_requests.lock().unwrap();
            let now = std::time::Instant::now();
            if last.get(&(participant, screen)).is_some_and(|at| now.duration_since(*at) < std::time::Duration::from_millis(500)) {
                return;
            }
            last.insert((participant, screen), now);
        }
        let Some(av) = self.av_session().await else { return };
        let stream_id = self.media.remote_stream_ids.lock().unwrap().get(&(participant, screen)).copied().unwrap_or(0);
        // The group is named by its four-character code ("came", "scre"), as the iPhone's own
        // requests to us show, not by the stream group number.
        let request = VCGenerateKeyFrame {
            stream_id,
            stream_group_id: u32::from_be_bytes(if screen { *b"scre" } else { *b"came" }),
            // 2: send an LTR frame; 4: force an IDR past throttling.
            fir_type: if recovery { 2 } else { 4 },
        };
        match av.send_control_message(participant, VCControlData::GenerateKeyFrame(request)).await {
            Ok(()) => info!("FaceTime: asked {participant} for a {} (screen {screen}, stream {stream_id})",
                if recovery { "recovery frame" } else { "key frame" }),
            Err(err) => warn!("FaceTime: key frame request to {participant} failed: {err}"),
        }
    }
}

impl FaceTimeCall {
    fn events(&self) -> Option<Arc<dyn CallEvents>> {
        self.events.lock().unwrap().clone()
    }

    fn current_state(&self) -> CallState {
        *self.state.lock().unwrap()
    }

    fn set_state(&self, state: CallState) {
        {
            let mut current = self.state.lock().unwrap();
            if *current == state || *current == CallState::Ended {
                return;
            }
            info!("FaceTime: call {} {:?} -> {:?}", self.guid, *current, state);
            *current = state;
        }
        match self.events() {
            Some(events) => events.on_state(state),
            None => warn!("FaceTime: call {} has no listener for {state:?}", self.guid),
        }
    }

    fn finish(&self, reason: Option<String>) {
        self.drop_senders();
        let was = std::mem::replace(&mut *self.state.lock().unwrap(), CallState::Ended);
        if let Some(owner) = self.owner.upgrade() {
            owner.forget(&self.guid);
        }
        if was != CallState::Ended {
            if let Some(events) = self.events() {
                events.on_ended(reason);
            }
        }
    }

    async fn end(&self, reason: Option<String>) {
        {
            let mut state = self.client.state.write().await;
            if let Some(session) = state.sessions.get_mut(&self.guid) {
                if session.connection.is_some() {
                    if let Err(err) = self.client.leave(session).await {
                        warn!("leave failed: {err}");
                    }
                }
            }
        }
        self.finish(reason);
    }

    /// Give up on a call still in `ringing` after `after`. Nothing else ever did: a call nobody
    /// answered rang out until it was hung up by hand, and one whose caller's "left" never reached
    /// us rang here for good. Ringing out, the others are told (their phones stop too) and it ends
    /// as no answer; ringing in, it just stops here, and is filed as missed.
    fn give_up_ringing(self: &Arc<Self>, ringing: CallState, after: std::time::Duration) {
        let weak = Arc::downgrade(self);
        tokio::spawn(async move {
            tokio::time::sleep(after).await;
            let Some(call) = weak.upgrade() else { return };
            if call.current_state() != ringing {
                return;
            }
            // Answered just now, with the media still coming up: not unanswered.
            if ringing == CallState::RingingOut && call.anyone_else_active().await {
                return;
            }
            info!("FaceTime: call {} rang for {}s unanswered; giving up", call.guid, after.as_secs());
            match ringing {
                CallState::RingingOut => call.end(Some("No answer".to_string())).await,
                // Answered or joined, but the media never came up and nothing said it failed.
                CallState::Connecting => call.end(Some("The call could not be connected".to_string())).await,
                _ => call.finish(None),
            }
        });
    }

    fn drop_senders(&self) {
        *self.media.audio.lock().unwrap() = None;
        *self.media.camera.lock().unwrap() = None;
        *self.media.screen.lock().unwrap() = None;
    }

    async fn av_session(&self) -> Option<Arc<AVSession>> {
        let state = self.client.state.read().await;
        state.sessions.get(&self.guid)?.connection.clone()
    }

    async fn anyone_else_active(&self) -> bool {
        let token = { use base64::Engine; base64::engine::general_purpose::STANDARD.encode(self.client.conn.get_token().await) };
        let state = self.client.state.read().await;
        let Some(session) = state.sessions.get(&self.guid) else { return false };
        session
            .participants
            .values()
            .any(|p| p.active.is_some() && p.token.as_deref() != Some(token.as_str()))
    }

    async fn participants_changed(&self) {
        let token = { use base64::Engine; base64::engine::general_purpose::STANDARD.encode(self.client.conn.get_token().await) };
        let members: Vec<CallMember> = {
            let state = self.client.state.read().await;
            let Some(session) = state.sessions.get(&self.guid) else { return };
            session
                .participants
                .values()
                .filter(|p| p.active.is_some() && p.token.as_deref() != Some(token.as_str()))
                .map(|p| CallMember { id: p.participant_id, handle: p.handle.clone() })
                .collect()
        };
        if let Some(events) = self.events() {
            events.on_participants(members);
        }
    }

    /// Wire the AV session up: incoming frames to the events, and its control channel to a task
    /// that keeps the senders matching what we are asked to send.
    async fn start_media(self: &Arc<Self>) {
        let Some(av) = self.av_session().await else {
            warn!("call {} has no AV session to start media on", self.guid);
            return;
        };

        let incoming = Arc::downgrade(self);
        let rotations: Mutex<HashMap<u64, i32>> = Mutex::new(HashMap::new());
        let chains: Mutex<HashMap<(u64, bool), FrameChain>> = Mutex::new(HashMap::new());
        let seen: Mutex<std::collections::HashSet<(u64, u32, bool)>> = Mutex::new(Default::default());
        av.frame_handler.configure_handler(Box::new(move |message| {
            let is_config = matches!(message.frame, ChannelFrame::Configuration(_));
            let key = (message.stream.participant, message.stream.stream_index, is_config);
            if matches!(message.stream.stream_index, 1 | 3 | 5) {
                if let Some(call) = incoming.upgrade() {
                    call.media.remote_stream_ids.lock().unwrap()
                        .insert((message.stream.participant, message.stream.stream_index == 3), message.control_stream_id);
                }
            }
            if let (2 | 6, ChannelFrame::Sample(data)) = (message.stream.stream_index, &message.frame) {
                if let Some(call) = incoming.upgrade() {
                    let n = call.media.rx_audio_logged.fetch_add(1, Ordering::Relaxed);
                    if n < AUDIO_DUMP_FRAMES {
                        info!("FaceTime: rx audio #{n} {:?} ts={} dropped={} len={} {}", message.r#type, message.timestamp,
                            message.prev_dropped, data.len(), hex(data));
                    }
                    // Muting on an iPhone sends nothing on the control channel or over IDS (checked
                    // on a one-to-one call), so it must show in the audio itself. Log every gap and
                    // a sample of frame sizes until a call says which.
                    let now = std::time::Instant::now();
                    let mut seen = call.media.rx_audio_seen.lock().unwrap();
                    let entry = seen.entry(message.stream.participant).or_insert((now, 0));
                    let gap = now.duration_since(entry.0);
                    if gap >= std::time::Duration::from_millis(500) {
                        info!("FaceTime: mic audio from {} resumed after {}ms ({:?}, {} bytes, ts {}, dropped {}): {}",
                            message.stream.participant, gap.as_millis(), message.r#type, data.len(), message.timestamp,
                            message.prev_dropped, hex(&data[..data.len().min(24)]));
                    } else if entry.1 % 250 == 0 {
                        info!("FaceTime: mic audio from {} frame #{} ({:?}, {} bytes): {}", message.stream.participant,
                            entry.1, message.r#type, data.len(), hex(&data[..data.len().min(24)]));
                    }
                    *entry = (now, entry.1 + 1);
                }
            }
            if let (4, ChannelFrame::Sample(data)) = (message.stream.stream_index, &message.frame) {
                if let Some(call) = incoming.upgrade() {
                    let n = call.media.rx_system_audio.fetch_add(1, Ordering::Relaxed);
                    if n < 20 || n % 500 == 0 {
                        info!("FaceTime: rx system audio #{n} from participant {} {:?} ts={} dropped={} len={} {}",
                            message.stream.participant, message.r#type, message.timestamp, message.prev_dropped,
                            data.len(), hex(&data[..data.len().min(32)]));
                    }
                }
            }
            if seen.lock().unwrap().insert(key) {
                let size = match &message.frame {
                    ChannelFrame::Sample(data) => data.len(),
                    ChannelFrame::Configuration(config) => config.annex_b().len(),
                };
                info!("FaceTime: first {} from participant {} stream {} ({:?}, {size} bytes, rtp ts {})",
                    if is_config { "decoder config" } else { "frame" }, key.0, key.1, message.r#type, message.timestamp);
                match &message.frame {
                    ChannelFrame::Configuration(config) => info!("FaceTime: rx decoder config is {} {}",
                        describe_config(config), hex(&config.annex_b())),
                    ChannelFrame::Sample(data) if matches!(message.stream.stream_index, 1 | 3 | 5) => info!(
                        "FaceTime: rx video NALs {:?} camera_meta {:?} footer {:?}", nal_summary(data), message.camera_meta,
                        message.metadata.iter().map(|(k, v)| (*k, hex(v))).collect::<std::collections::BTreeMap<_, _>>()),
                    _ => {}
                }
            }
            let Some(call) = incoming.upgrade() else { return };
            let Some(events) = call.events() else { return };
            deliver(&*events, &rotations, &chains, message);
        }));
        info!("FaceTime: media started for call {}", self.guid);

        let Some(mut control) = av.control.lock().await.take() else {
            warn!("AV control channel already taken for {}", self.guid);
            return;
        };
        let session = Arc::downgrade(&av);
        drop(av);

        // Asked rather than inferred. Which streams a participant is sending — the camera on,
        // paused or off — is its stream group state, and the session announces changes to it. But
        // an announcement can go missing (a camera turned off and the picture stayed frozen on its
        // last frame), so the participant is asked for it outright, the way the session's own
        // `FetchStreamGroupsState` request does it, and its answer is what the picture follows.
        {
            let call = Arc::downgrade(self);
            let session = session.clone();
            tokio::spawn(async move {
                loop {
                    tokio::time::sleep(STREAM_STATE_POLL).await;
                    let (Some(call), Some(av)) = (call.upgrade(), session.upgrade()) else { break };
                    if call.current_state() == CallState::Ended {
                        break;
                    }
                    let participants: std::collections::BTreeSet<u64> =
                        call.media.remote_stream_ids.lock().unwrap().keys().map(|(participant, _)| *participant).collect();
                    for participant in participants {
                        if let Err(err) = av.send_control_message(participant, VCControlData::FetchStreamGroupState).await {
                            debug!("FaceTime: asking {participant} for its stream state failed: {err}");
                        }
                    }
                }
            });
        }

        let call = Arc::downgrade(self);
        tokio::spawn(async move {
            while let Some(command) = control.recv().await {
                let (Some(call), Some(av)) = (call.upgrade(), session.upgrade()) else { break };
                call.on_control(&av, command).await;
            }
            info!("AV control loop finished");
            if let Some(call) = call.upgrade() {
                if call.current_state() != CallState::Ended {
                    // `end` rather than `finish`: it also leaves, which takes the AV session off
                    // the conversation so the next call with these people starts a fresh one.
                    call.end(None).await;
                }
            }
        });
    }

    async fn on_control(self: &Arc<Self>, av: &Arc<AVSession>, command: AVControlCommand) {
        match &command {
            AVControlCommand::SelectStreams(None) => info!("FaceTime: AV session selects one-to-one (U1) streams"),
            AVControlCommand::SelectStreams(Some(map)) => info!("FaceTime: AV session selects group streams {map:?}"),
            AVControlCommand::ActiveParticipants(set) => info!("FaceTime: AV session active participants {set:?}"),
            AVControlCommand::SelectVideoBitrate(bps) => info!("FaceTime: target video bitrate {bps}"),
            AVControlCommand::AVControl { participant, data } => info!("FaceTime: control from {participant}: {data:?}"),
            AVControlCommand::CallFailed => {}
        }
        match command {
            AVControlCommand::SelectStreams(streams) => {
                {
                    let mut layout = self.media.layout.lock().unwrap();
                    // Group mode sends only on the streams the others subscribed to, and a state
                    // update can arrive listing none of ours for the microphone (published streams
                    // only, or before anyone has subscribed). Taking that at its word left the call
                    // with no audio sender at all: everyone else heard nothing. The microphone is
                    // always wanted, so keep the last mic selection, or failing that the mic
                    // group's own lowest stream.
                    let mut streams = streams;
                    if let Some(map) = streams.as_mut() {
                        let has_mic = map.get(&MIC_GROUP).is_some_and(|s| !s.is_empty());
                        if !has_mic {
                            let previous = layout.streams.as_ref()
                                .and_then(|m| m.get(&MIC_GROUP))
                                .filter(|s| !s.is_empty())
                                .cloned();
                            let fallback = previous.or_else(|| {
                                av.av_config.stream_groups.get(&MIC_GROUP)
                                    .and_then(|g| g.streams.keys().min().copied())
                                    .map(|i| vec![i])
                            });
                            if let Some(mic) = fallback {
                                info!("FaceTime: selection had no microphone stream; keeping mic on {mic:?}");
                                map.insert(MIC_GROUP, mic);
                            }
                        }
                    }
                    layout.known = true;
                    layout.streams = streams;
                }
                self.rebuild_senders(av).await;
            }
            AVControlCommand::ActiveParticipants(set) => {
                let active = !set.is_empty();
                self.media.layout.lock().unwrap().active = active;
                // Any change cancels a pending "everyone left" check.
                let generation = self.media.empty_generation.fetch_add(1, Ordering::Relaxed) + 1;
                if active {
                    self.set_state(CallState::Connected);
                    // The remote side only renders the streams it has been told are on, and the AV
                    // session only says so when asked or when something is toggled.
                    let video = self.media.video_on.load(Ordering::Relaxed);
                    match av.set_video_enabled(video).await {
                        Ok(()) => info!("FaceTime: told participants our streams (camera {})", if video { "on" } else { "off" }),
                        Err(err) => warn!("FaceTime: could not send our stream state: {err}"),
                    }
                } else if self.current_state() == CallState::Connected {
                    // The other side hanging up shows here first; the IDS "left" message may never
                    // come. Waited out briefly, since the session can report an empty call in passing.
                    let weak = Arc::downgrade(self);
                    tokio::spawn(async move {
                        tokio::time::sleep(std::time::Duration::from_secs(4)).await;
                        let Some(call) = weak.upgrade() else { return };
                        if call.media.empty_generation.load(Ordering::Relaxed) == generation
                            && call.current_state() == CallState::Connected
                        {
                            info!("FaceTime: everyone else left call {}", call.guid);
                            call.end(None).await;
                        }
                    });
                }
                self.rebuild_senders(av).await;
                self.participants_changed().await;
            }
            AVControlCommand::SelectVideoBitrate(bps) => {
                let bps = bps.min(u32::MAX as usize) as u32;
                self.media.last_bitrate.store(bps, Ordering::Relaxed);
                if let Some(events) = self.events() {
                    events.on_target_bitrate(false, bps);
                }
            }
            AVControlCommand::AVControl { data: VCControlData::GenerateKeyFrame(request), .. } => {
                if let Some(events) = self.events() {
                    let screen = request.stream_group_id == SCREEN_GROUP || request.stream_group_id == u32::from_be_bytes(*b"scre");
                    events.on_key_frame_requested(screen);
                }
            }
            AVControlCommand::AVControl { participant, data: VCControlData::StreamGroupState(groups) } => {
                if let Some(events) = self.events() {
                    // 1 is on; 0 is off and 2 is paused (the camera toggled off mid-call).
                    let on = |group: u32| groups.get(&group) == Some(&1);
                    let changed = self.media.remote_groups.lock().unwrap().insert(participant as u64, groups.clone()).as_ref() != Some(&groups);
                    if changed {
                        info!("FaceTime: participant {participant} stream groups {groups:?} (system audio {})",
                            if on(SYSTEM_AUDIO_GROUP) { "on" } else { "off" });
                    }
                    events.on_remote_video_state(participant as u64, on(CAMERA_GROUP), on(SCREEN_GROUP));
                    // The microphone group read the way the camera's is: anything but on is muted.
                    // Unconfirmed as an iPhone's mute: in a one-to-one call it stayed on (1) while
                    // the iPhone muted, so there the signal is elsewhere (see `rx_audio_seen`).
                    if let Some(&mic) = groups.get(&MIC_GROUP) {
                        let muted = mic != 1;
                        let changed = self.media.remote_muted.lock().unwrap().insert(participant as u64, muted) != Some(muted);
                        if changed {
                            info!("FaceTime: participant {participant} microphone {}", if muted { "muted" } else { "on" });
                            events.on_remote_audio_state(participant as u64, muted);
                        }
                    }
                }
            }
            AVControlCommand::AVControl { .. } => {}
            AVControlCommand::CallFailed => {
                warn!("call {} failed in the AV session", self.guid);
                self.end(Some("The call could not be connected".to_string())).await;
            }
        }
    }

    /// Senders for the current layout. U1 sends on each group's one-to-one SSRC; group mode sends
    /// on the first stream the session selected for the group and mirrors onto the rest.
    async fn rebuild_senders(&self, av: &Arc<AVSession>) {
        let layout = self.media.layout.lock().unwrap().clone();
        if !layout.known || !layout.active {
            self.drop_senders();
            return;
        }
        let pick = |group: u32| -> Option<(Option<u32>, Vec<u32>)> {
            match &layout.streams {
                None => Some((None, vec![])),
                Some(map) => {
                    let streams = map.get(&group)?;
                    let (first, rest) = streams.split_first()?;
                    Some((Some(*first), rest.to_vec()))
                }
            }
        };

        for flag in [&self.media.audio_sent, &self.media.camera_sent, &self.media.screen_sent, &self.media.audio_dropped, &self.media.video_dropped] {
            flag.store(false, Ordering::Relaxed);
        }
        let audio = match pick(MIC_GROUP) {
            Some((stream, extra)) => {
                info!("FaceTime: audio sender on stream {stream:?} (extra {extra:?})");
                let mut sender = av.create_audio_sender(MIC_GROUP, stream, &extra).await;
                sender.set_payload_type(*self.media.audio_payload.lock().unwrap());
                Some(sender)
            }
            None => {
                warn!("FaceTime: the AV session selected no microphone stream; sending no audio");
                None
            }
        };
        *self.media.audio.lock().unwrap() = audio;
        *self.media.camera.lock().unwrap() = None;
        *self.media.screen.lock().unwrap() = None;
        let camera = *self.media.camera_size.lock().unwrap();
        let screen = *self.media.screen_size.lock().unwrap();
        if let Some((w, h)) = camera {
            self.ensure_video_sender(av, false, w, h).await;
        }
        if let Some((w, h)) = screen {
            self.ensure_video_sender(av, true, w, h).await;
        }
    }
}

impl FaceTimeCall {
    /// Build the video sender for a source on demand, once the encoder's size is known.
    async fn ensure_video_sender(&self, av: &Arc<AVSession>, screen: bool, width: u16, height: u16) {
        let layout = self.media.layout.lock().unwrap().clone();
        if !layout.known || !layout.active {
            return;
        }
        let group = if screen { SCREEN_GROUP } else { CAMERA_GROUP };
        let (stream, extra) = match &layout.streams {
            None => (None, vec![]),
            Some(map) => {
                let Some(streams) = map.get(&group) else { return };
                let Some((first, rest)) = streams.split_first() else { return };
                (Some(*first), rest.to_vec())
            }
        };
        info!("FaceTime: {} video sender {width}x{height} on stream {stream:?} (extra {extra:?})", if screen { "screen" } else { "camera" });
        let sender = av.create_video_sender(group, stream, &extra, width, height).await;
        let slot = if screen { &self.media.screen } else { &self.media.camera };
        *slot.lock().unwrap() = Some((sender, width, height));
        // A new sender's first frame has to be decodable on its own: hold back delta frames until the
        // key frame asked for here comes out of the encoder.
        if screen { &self.media.screen_awaiting_key } else { &self.media.camera_awaiting_key }.store(true, Ordering::Relaxed);
        if let Some(events) = self.events() {
            events.on_key_frame_requested(screen);
        }
    }
}

#[uniffi::export(async_runtime = "tokio")]
impl FaceTimeCall {
    /// Make sure a sender exists for the given source and size. Kotlin calls this when its encoder
    /// is configured and again whenever its output size changes.
    pub async fn prepare_video(&self, screen: bool, width: u32, height: u32) {
        let size_slot = if screen { &self.media.screen_size } else { &self.media.camera_size };
        *size_slot.lock().unwrap() = Some((width as u16, height as u16));
        let slot = if screen { &self.media.screen } else { &self.media.camera };
        let ready = matches!(&*slot.lock().unwrap(), Some((_, w, h)) if *w == width as u16 && *h == height as u16);
        if ready {
            return;
        }
        if let Some(av) = self.av_session().await {
            self.ensure_video_sender(&av, screen, width as u16, height as u16).await;
        }
    }
}

/// What to do with one remote video frame.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
enum Verdict {
    Decode,
    /// Built on something that never arrived.
    Lost,
    /// The first frame after a loss that can be decoded: predicted from a long-term reference
    /// the decoder has.
    Recovers,
    /// Older than, or the same as, a frame already passed on — late or repeated.
    Stale,
}

/// Whether the chain of frames a remote stream's decoder is building on is whole.
///
/// Judged the way the sender numbers its frames rather than by packet sequence: every frame's RTP
/// extension carries the sender's frame counter, so a gap there is a frame that never arrived.
/// Packet sequence gaps are not that — FEC parity packets take sequence numbers and never reach
/// the frame builder, and a frame repaired by FEC or a retransmission is whole.
///
/// Recovery follows the sender's own scheme. FaceTime video keeps long-term references (LTR), and
/// a frame predicted from one carries that reference's RTP timestamp in its extension. If that
/// reference was decoded on a whole chain, so can this frame be, and there is no need to wait
/// for an IDR.
#[derive(Default)]
struct FrameChain {
    /// The SSRC and frame number of the last frame passed on.
    last: Option<(u32, u16)>,
    broken: bool,
    /// RTP timestamps of frames decoded while the chain was whole, newest last.
    intact: std::collections::VecDeque<u32>,
    ltr_logged: u32,
}

impl FrameChain {
    fn judge(&mut self, info: Option<VideoFrameInfo>, timestamp: u32, key: bool) -> Verdict {
        let verdict = self.judge_inner(info, key);
        if matches!(verdict, Verdict::Decode | Verdict::Recovers) {
            self.intact.push_back(timestamp);
            while self.intact.len() > 256 {
                self.intact.pop_front();
            }
        }
        verdict
    }

    fn judge_inner(&mut self, info: Option<VideoFrameInfo>, key: bool) -> Verdict {
        let Some(info) = info else {
            // No extension to go by (older senders): only a key frame mends a broken chain.
            if key {
                self.broken = false;
            }
            return if self.broken { Verdict::Lost } else { Verdict::Decode };
        };
        if let Some(r) = info.ltr_timestamp {
            if self.ltr_logged < 40 {
                self.ltr_logged += 1;
                info!("FaceTime: rx frame {} on ssrc {} references LTR ts {r} (ltr bits {:#x}, have it: {}, chain broken: {})",
                    info.sequence, info.ssrc, info.ltr_bits, self.intact.contains(&r), self.broken);
            }
        }
        match self.last {
            Some((ssrc, sequence)) if ssrc == info.ssrc => {
                let ahead = info.sequence.wrapping_sub(sequence);
                if ahead == 0 || ahead >= 0x8000 {
                    return Verdict::Stale;
                }
                if ahead > 1 && !key && !self.broken {
                    info!("FaceTime: rx video frames {}..{} on ssrc {} never arrived", sequence.wrapping_add(1), info.sequence, info.ssrc);
                    self.broken = true;
                }
            }
            // A new SSRC is a new encoder stream with a count of its own: nothing before it is a
            // reference for it, so it starts on a key frame or not at all.
            Some(_) if !key && !self.broken => {
                info!("FaceTime: rx video switched to ssrc {} mid-stream (frame {})", info.ssrc, info.sequence);
                self.broken = true;
            }
            _ => {}
        }
        self.last = Some((info.ssrc, info.sequence));
        if key {
            self.broken = false;
            return Verdict::Decode;
        }
        if self.broken {
            if let Some(reference) = info.ltr_timestamp {
                if self.intact.contains(&reference) {
                    info!("FaceTime: rx video frame {} recovers from LTR ts {reference}", info.sequence);
                    self.broken = false;
                    return Verdict::Recovers;
                }
            }
            return Verdict::Lost;
        }
        Verdict::Decode
    }
}

/// Whether an access unit is a key frame: an IRAP picture for HEVC, an IDR slice for H.264.
fn is_key_frame(data: &[u8], hevc: bool) -> bool {
    if hevc {
        is_hevc_irap(data)
    } else {
        nal_units(data).any(|nal| nal[0] & 0x1f == 5)
    }
}

fn deliver(events: &dyn CallEvents, rotations: &Mutex<HashMap<u64, i32>>, chains: &Mutex<HashMap<(u64, bool), FrameChain>>, message: ChannelMessage) {
    let participant = message.stream.participant;
    match message.stream.stream_index {
        // camera (U1 and group), screen
        1 | 5 | 3 => {
            let screen = message.stream.stream_index == 3;
            let clock = message.stream.clock_rate() as i64;
            if !screen {
                if let Some(meta) = &message.camera_meta {
                    let degrees = degrees_from_rotation(meta.orientation);
                    let changed = rotations.lock().unwrap().insert(participant, degrees) != Some(degrees);
                    if changed {
                        events.on_video_rotation(participant, degrees);
                    }
                }
            }
            match message.frame {
                ChannelFrame::Configuration(config) => {
                    let (width, height) = config.get_dimens();
                    let hevc = !matches!(message.r#type, ChannelType::H264);
                    events.on_video_config(participant, screen, hevc, config.annex_b(), width, height);
                }
                ChannelFrame::Sample(data) => {
                    let pts_us = message.timestamp as i64 * 1_000_000 / clock.max(1);
                    let key = is_key_frame(&data, !matches!(message.r#type, ChannelType::H264));
                    let verdict = chains.lock().unwrap().entry((participant, screen)).or_default()
                        .judge(message.video_frame, message.timestamp, key);
                    if verdict == Verdict::Stale {
                        return;
                    }
                    events.on_video_sample(participant, screen, data, pts_us, verdict == Verdict::Lost, verdict == Verdict::Recovers);
                }
            }
        }
        // microphone (group and U1), and the system audio that comes with a screen share
        2 | 6 | 4 => {
            let screen = message.stream.stream_index == SYSTEM_AUDIO_GROUP;
            let ChannelFrame::Sample(data) = message.frame else { return };
            let payload_type = match message.r#type {
                ChannelType::Evs => PT_EVS,
                ChannelType::Aac => PT_AAC_ELD,
                ChannelType::Aac48 => PT_AAC_ELD_48,
                _ => return,
            };
            // A payload is a run of codec frames, each behind a one-byte length (what avconference's
            // `AudioParser` walks). Handed to a decoder whole, the length bytes decode as noise.
            match length_prefixed_frames(&data) {
                Some(frames) => {
                    for frame in frames {
                        events.on_audio_frame(participant, screen, payload_type, frame.to_vec());
                    }
                }
                None => events.on_audio_frame(participant, screen, payload_type, data),
            }
        }
        _ => {}
    }
}

/// Split `[len][frame][len][frame]…`, or `None` when the payload does not divide exactly that way.
fn length_prefixed_frames(data: &[u8]) -> Option<Vec<&[u8]>> {
    let mut frames = Vec::new();
    let mut rest = data;
    while let Some((&len, tail)) = rest.split_first() {
        let len = len as usize;
        if len == 0 || len > tail.len() {
            return None;
        }
        frames.push(&tail[..len]);
        rest = &tail[len..];
    }
    (!frames.is_empty()).then_some(frames)
}

fn degrees_from_rotation(rotation: VideoRotation) -> i32 {
    match rotation {
        VideoRotation::NoRotation => 0,
        VideoRotation::Rotate90Deg => 90,
        VideoRotation::Rotate180Deg => 180,
        VideoRotation::RotateMinus90Deg => 270,
    }
}

fn rotation_from_degrees(degrees: i32) -> VideoRotation {
    match degrees.rem_euclid(360) {
        90 => VideoRotation::Rotate90Deg,
        180 => VideoRotation::Rotate180Deg,
        270 => VideoRotation::RotateMinus90Deg,
        _ => VideoRotation::NoRotation,
    }
}

/// `(type, length)` for each HEVC NAL unit, for comparing our stream with Apple's.
fn nal_summary(data: &[u8]) -> Vec<(u8, usize)> {
    nal_units(data).map(|nal| ((nal[0] >> 1) & 0x3f, nal.len())).take(12).collect()
}

fn describe_config(config: &DecoderConfiguration) -> String {
    match config {
        DecoderConfiguration::ImageDescription(desc) => format!("ImageDescription({}x{})", desc.desc.width, desc.desc.height),
        DecoderConfiguration::Raw(raw, kind) => format!("Raw({kind:?}, {} bytes)", raw.len()),
    }
}

/// The NAL units of an Annex-B buffer, start codes stripped.
fn nal_units(data: &[u8]) -> impl Iterator<Item = &[u8]> {
    let mut starts = Vec::new();
    let mut i = 0;
    while i + 3 <= data.len() {
        if data[i] == 0 && data[i + 1] == 0 && data[i + 2] == 1 {
            starts.push(i + 3);
            i += 3;
        } else {
            i += 1;
        }
    }
    let mut bounds = Vec::with_capacity(starts.len());
    for (n, &start) in starts.iter().enumerate() {
        let mut end = starts.get(n + 1).map(|next| next - 3).unwrap_or(data.len());
        // A four-byte start code leaves its leading zero on the previous unit.
        while end > start && data[end - 1] == 0 {
            end -= 1;
        }
        bounds.push((start, end));
    }
    bounds.into_iter().filter(|(s, e)| e > s).map(move |(s, e)| &data[s..e])
}

/// Whether an HEVC access unit holds an IRAP picture (IDR, CRA, BLA).
fn is_hevc_irap(data: &[u8]) -> bool {
    nal_units(data).any(|nal| (16..=21).contains(&((nal[0] >> 1) & 0x3f)))
}

/// The addresses this device would be reached on: whatever the default routes use, found by
/// asking the OS which source it would pick. Nothing is sent.
fn local_interfaces() -> Vec<IpAddr> {
    let mut found = Vec::new();
    for (bind, target) in [("0.0.0.0:0", "8.8.8.8:80"), ("[::]:0", "[2001:4860:4860::8888]:80")] {
        if let Ok(socket) = UdpSocket::bind(bind) {
            if socket.connect(target).is_ok() {
                if let Ok(addr) = socket.local_addr() {
                    found.push(addr.ip());
                }
            }
        }
    }
    found
}
