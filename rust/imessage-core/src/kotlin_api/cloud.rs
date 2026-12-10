//! Messages in iCloud: the history Apple keeps in CloudKit, end-to-end encrypted.
//!
//! Ported from OpenBubbles' `rustpush_service.dart` (`joinClique`, `doCloudKitSyncPrivate`) and
//! `message.dart` (`applyFromCloud`). Reading anything means first joining the account's iCloud
//! Keychain: the zone keys are only shared with trusted peers, and the way in is another device's
//! escrowed bottle, opened with that device's passcode. This device then leaves a bottle of its own,
//! sealed with a random six-digit code, the same way OpenBubbles does.
//!
//! Records are flattened into the same [`IncomingEvent`]s a live push produces, so the app files
//! history down exactly the path it files new messages, and ends up with the same rows.

use std::{collections::HashMap, future::Future, panic::AssertUnwindSafe, path::PathBuf, sync::Arc};

use log::{info, warn};
use rand::Rng;
use rustpush::{
    cloud_messages::{CloudAttachment, CloudChat, CloudMessage, CloudMessageType, CloudMessagesClient, MessageFlags},
    cloudkit::{CloudKitClient, CloudKitState},
    cloudkit_proto::EscrowData,
    keychain::{KeychainClient, KeychainClientState},
    coder_decode_flattened, DebugRwLock, DefaultAnisetteProvider, NSAttributedString, NSNumber, NSString, PushError,
};

use super::{
    messaging::{AttachmentInfo, ChatTarget, IncomingEvent, TapbackKind},
    ImError, Result, Session,
};
use crate::api::api;

/// This device's own escrow code, sealed by the keystore.
const DEVICE_CODE_FILE: &str = "icloud_keychain_code.bin";

/// Nanoseconds from the Unix epoch to Apple's, 2001-01-01.
const APPLE_EPOCH_MS: i64 = 978_307_200_000;

/// What `FetchRecordChangesOperation` reports once there is nothing more to page through.
const SYNC_COMPLETE: i32 = 3;

#[derive(Clone)]
struct CloudClients {
    keychain: Arc<KeychainClient<DefaultAnisetteProvider>>,
    messages: Arc<CloudMessagesClient<DefaultAnisetteProvider>>,
}

/// An attachment record, as much of it as a message needs to point at it.
#[derive(Clone)]
struct IndexedAttachment {
    record: String,
    name: String,
    mime: String,
    uti: String,
    size: u64,
    sticker: bool,
}

/// What the iCloud page has built and read so far in this process.
/// How long a failure to reach iCloud is the answer before it is tried again.
const CLIENTS_RETRY: std::time::Duration = std::time::Duration::from_secs(5 * 60);

#[derive(Default)]
pub(crate) struct CloudState {
    clients: Option<CloudClients>,
    /// Why building the clients last failed, and when. Every pending attachment asks for them, so
    /// without this a failure was tried again, sign-in and all, once per attachment.
    failed: Option<(std::time::Instant, String)>,
    /// The bottles [`Session::icloud_devices`] last listed, by the index it handed out.
    bottles: Vec<EscrowData>,
    /// Chats by every name a message can address them by: guid, chat identifier and group id.
    chats: HashMap<String, CloudChat>,
    /// Attachments by their transfer guid, the name a message's body uses for them.
    attachments: HashMap<String, IndexedAttachment>,
}

#[derive(uniffi::Record, Debug, Clone)]
pub struct ICloudStatus {
    /// This device is a trusted peer in the iCloud Keychain, so the history can be read.
    pub joined: bool,
    /// This device's own code, which another app joining the keychain through it would ask for.
    pub device_code: Option<String>,
}

/// A device whose passcode can open the iCloud Keychain.
#[derive(uniffi::Record, Debug, Clone)]
pub struct ICloudDevice {
    pub id: u32,
    pub name: String,
    /// Apple's model class, e.g. `iPhone` or `MacBookPro`.
    pub model: String,
    /// How many digits the passcode has, or zero when it is not a numeric one.
    pub passcode_length: u32,
}

#[derive(uniffi::Record, Debug, Clone)]
pub struct ICloudIndexPage {
    pub token: Vec<u8>,
    pub done: bool,
    /// Records this page carried.
    pub count: u32,
}

#[derive(uniffi::Record)]
pub struct ICloudMessagePage {
    pub token: Vec<u8>,
    pub done: bool,
    /// Records this page carried, including the ones that produced no event.
    pub count: u32,
    pub events: Vec<IncomingEvent>,
}

/// Runs a rustpush call on its own task, so a record it cannot decode is an error, not a crash.
///
/// rustpush unwraps its way through record decoding, and Apple's schema is not one it has seen all
/// of. A panic inside a spawned task stops at the join handle.
async fn guarded<T: Send + 'static>(work: impl Future<Output = std::result::Result<T, PushError>> + Send + 'static) -> Result<T> {
    match tokio::spawn(work).await {
        Ok(result) => Ok(result?),
        Err(error) => Err(ImError::msg(format!("iCloud sent a record this app could not read: {error}"))),
    }
}

/// A handle in Apple's URI form. iCloud stores them bare: `+15551234567`, `someone@example.com`.
fn handle_uri(raw: &str) -> Option<String> {
    let raw = raw.trim();
    if raw.is_empty() {
        return None;
    }
    if raw.starts_with("mailto:") || raw.starts_with("tel:") {
        return Some(raw.to_string());
    }
    Some(if raw.contains('@') { format!("mailto:{raw}") } else { format!("tel:{raw}") })
}

fn to_unix_ms(apple_ns: i64) -> u64 {
    (apple_ns / 1_000_000 + APPLE_EPOCH_MS).max(0) as u64
}

/// `p:0/GUID` and `bp:GUID`, the two ways an association names its target, as (guid, part).
fn association_target(raw: &str) -> (String, u64) {
    if let Some(rest) = raw.strip_prefix("p:") {
        if let Some((part, guid)) = rest.split_once('/') {
            return (guid.to_string(), part.parse().unwrap_or(0));
        }
    }
    if let Some(rest) = raw.strip_prefix("bp:") {
        return (rest.to_string(), 0);
    }
    (raw.to_string(), 0)
}

/// The attachment guids a message body names, with the part each one sits in, and the text's part.
///
/// The body is an archived `NSAttributedString`; each attachment is a range whose attributes carry
/// `__kIMFileTransferGUIDAttributeName`. Decoded loosely and behind `catch_unwind`, because the
/// typedstream reader panics on anything it does not expect.
fn body_parts(body: &[u8]) -> (Vec<(String, u64)>, u64) {
    let decoded = std::panic::catch_unwind(AssertUnwindSafe(|| {
        let values = coder_decode_flattened(body);
        let string = NSAttributedString::decode(values.first()?);
        let mut files = Vec::new();
        let mut text_part = None;
        for (_, attributes) in &string.ranges {
            let part = attributes
                .0
                .get("__kIMMessagePartAttributeName")
                .map(|value| NSNumber::decode(value).0 as u64)
                .unwrap_or(0);
            match attributes.0.get("__kIMFileTransferGUIDAttributeName") {
                Some(value) => files.push((NSString::decode(value).0, part)),
                None => {
                    text_part.get_or_insert(part);
                }
            }
        }
        Some((files, text_part.unwrap_or(0)))
    }));
    decoded.ok().flatten().unwrap_or_default()
}

fn tapback_kind(amt: u32, emoji: Option<String>) -> Option<TapbackKind> {
    Some(match amt % 1000 {
        0 => TapbackKind::Heart,
        1 => TapbackKind::Like,
        2 => TapbackKind::Dislike,
        3 => TapbackKind::Laugh,
        4 => TapbackKind::Emphasize,
        5 => TapbackKind::Question,
        6 => TapbackKind::Emoji { emoji: emoji.filter(|e| !e.is_empty())? },
        // 7 is a sticker, which arrives as an attachment of its own and is not a glyph.
        _ => return None,
    })
}

impl CloudState {
    fn find_chat(&self, chat_id: &str) -> Option<&CloudChat> {
        if let Some(chat) = self.chats.get(chat_id) {
            return Some(chat);
        }
        // `iMessage;-;+15551234567` and `iMessage;+;chat1234` both end in the chat identifier.
        chat_id.rsplit(';').next().and_then(|id| self.chats.get(id))
    }

    fn index_chat(&mut self, chat: CloudChat) {
        for key in [&chat.guid, &chat.chat_identifier, &chat.group_id] {
            if !key.is_empty() {
                self.chats.insert(key.clone(), chat.clone());
            }
        }
    }

    fn index_attachment(&mut self, record: String, attachment: &CloudAttachment) {
        let meta = &attachment.cm.0;
        let user_info = meta.user_info.as_ref();
        let name = meta
            .transfer_name
            .clone()
            .or_else(|| user_info.and_then(|u| u.name.clone()))
            .or_else(|| meta.filename.as_ref().map(|f| f.rsplit('/').next().unwrap_or(f).to_string()))
            .filter(|n| !n.is_empty())
            .unwrap_or_else(|| "attachment".to_string());
        self.attachments.insert(
            meta.guid.clone(),
            IndexedAttachment {
                record,
                name,
                mime: meta.mime_type.clone().or_else(|| user_info.and_then(|u| u.mime_type.clone())).unwrap_or_default(),
                uti: meta.uti.clone().or_else(|| user_info.and_then(|u| u.uti_type.clone())).unwrap_or_default(),
                size: meta.total_bytes.max(0) as u64,
                sticker: meta.is_sticker || meta.hide_attachment,
            },
        );
    }

    /// Who a message was between, and which of our handles it was sent from or to.
    fn target_for(&self, message: &CloudMessage, from_me: bool) -> (ChatTarget, String) {
        let chat = self.find_chat(&message.chat_id);
        let me = chat
            .and_then(|c| handle_uri(&c.last_addressed_handle))
            .or_else(|| handle_uri(&message.destination_caller_id))
            .unwrap_or_default();

        let mut participants: Vec<String> = match chat {
            Some(chat) => chat.participants.iter().filter_map(|p| handle_uri(&p.uri)).collect(),
            // A message whose chat record is missing still names the person it was with.
            None => handle_uri(&message.sender).into_iter().collect(),
        };
        if !me.is_empty() && !participants.contains(&me) {
            participants.push(me.clone());
        }

        let sender = if from_me {
            me.clone()
        } else {
            handle_uri(&message.sender)
                .or_else(|| participants.iter().find(|p| **p != me).cloned())
                .unwrap_or_default()
        };

        let target = ChatTarget {
            participants,
            sender: me,
            group_name: chat.and_then(|c| c.display_name.clone()).filter(|n| !n.is_empty()),
            group_id: chat.map(|c| c.group_id.clone()).filter(|g| !g.is_empty()),
        };
        (target, sender)
    }

    /// The live-push equivalent of one message record, or `None` for one with nothing to show.
    fn to_event(&self, message: CloudMessage) -> Option<IncomingEvent> {
        let CloudMessageType::Message { reaction, proto, proto2, proto4, .. } = &message.message else {
            // Renames, membership changes and the like: the thread they belong to already shows
            // their outcome, and the app has no row shape for a past one.
            return None;
        };
        let from_me = message.flags.contains(MessageFlags::IS_FROM_ME);
        let (chat, sender) = self.target_for(&message, from_me);
        if chat.participants.is_empty() || sender.is_empty() {
            return None;
        }
        let timestamp = to_unix_ms(message.time);

        let amt = proto.associated_message_type.unwrap_or(0);
        if *reaction || (2000..4000).contains(&amt) {
            let (target_guid, target_part) = association_target(proto.associated_message_guid.as_deref()?);
            let emoji = proto4.as_ref().and_then(|p| p.associated_message_emoji.clone());
            return Some(IncomingEvent::Tapback {
                guid: message.guid,
                chat,
                sender,
                target_guid,
                target_part,
                kind: tapback_kind(amt, emoji)?,
                enable: amt < 3000,
                timestamp,
            });
        }

        let text: String = proto.text.clone().unwrap_or_default().replace('\u{FFFC}', "").trim().to_string();
        let (files, text_part) = proto.attributed_body.as_deref().map(body_parts).unwrap_or_default();
        let attachments: Vec<AttachmentInfo> = files
            .into_iter()
            .filter_map(|(guid, part)| {
                let indexed = self.attachments.get(&guid)?;
                if indexed.sticker {
                    return None;
                }
                Some(AttachmentInfo {
                    name: indexed.name.clone(),
                    mime: indexed.mime.clone(),
                    uti_type: indexed.uti.clone(),
                    size: indexed.size,
                    part,
                    token: format!("icloud:{}", indexed.record),
                    genmoji: None,
                })
            })
            .collect();

        // A balloon from an iMessage app keeps its state in a payload the app cannot replay out of
        // context. A link card is the exception: its text is the link, which reads fine on its own.
        let balloon = proto.balloon_bundle_id.as_deref().filter(|b| *b != "com.apple.messages.URLBalloonProvider");
        if balloon.is_some() && text.is_empty() && attachments.is_empty() {
            return None;
        }
        if text.is_empty() && attachments.is_empty() {
            return None;
        }

        // `r:0:0:GUID`: the guid is last, and everything between is the part it points at.
        let (reply_to_guid, reply_to_part) = proto2
            .as_ref()
            .and_then(|p| p.reply.as_deref())
            .and_then(|reply| reply.strip_prefix("r:"))
            .and_then(|rest| rest.rsplit_once(':'))
            .map(|(part, guid)| (Some(guid.to_string()), Some(part.to_string())))
            .unwrap_or((None, None));

        Some(IncomingEvent::Text {
            guid: message.guid,
            chat,
            sender,
            text,
            subject: proto.subject.clone().filter(|s| !s.is_empty()),
            reply_to_guid,
            reply_to_part,
            effect: proto.effect.clone().filter(|e| !e.is_empty()),
            attachments,
            text_part,
            runs: Vec::new(),
            link_preview: None,
            verification_failed: false,
            timestamp,
        })
    }
}

impl Session {
    fn cloud_path(&self, name: &str) -> PathBuf {
        PathBuf::from(&self.dir).join(name)
    }

    /// The keychain and messages clients, built the first time anything asks.
    ///
    /// Signed in through Find My's account: it is the one that already knows how to ask for a 2FA
    /// code, and its token provider is what hands out the iCloud (MobileMe) delegate. A code being
    /// wanted surfaces as [`ImError::FindMyNeedsCode`], answered with the Find My verification calls.
    async fn cloud_clients(&self, state: &mut CloudState) -> Result<CloudClients> {
        if let Some(clients) = &state.clients {
            return Ok(clients.clone());
        }
        if let Some((at, reason)) = &state.failed {
            if at.elapsed() < CLIENTS_RETRY {
                return Err(ImError::msg(reason.clone()));
            }
        }
        match self.build_cloud_clients(state).await {
            Ok(clients) => {
                state.failed = None;
                Ok(clients)
            }
            // Not a failure: nothing is retried until the code arrives (see `find_my_login`).
            Err(ImError::FindMyNeedsCode) => Err(ImError::FindMyNeedsCode),
            Err(error) => {
                state.failed = Some((std::time::Instant::now(), error.to_string()));
                Err(error)
            }
        }
    }

    async fn build_cloud_clients(&self, state: &mut CloudState) -> Result<CloudClients> {
        let account = {
            let mut find_my = self.find_my.lock().await;
            self.find_my_login(&mut find_my).await?
        };
        let tokens = self.find_my_tokens(&account);
        let (dsid, adsid) = {
            let locked = account.lock().await;
            let persisted = locked
                .persisted
                .as_ref()
                .ok_or_else(|| ImError::msg("Sign in to an Apple Account to use iCloud"))?;
            (persisted.dsid.to_string(), persisted.adsid.clone())
        };

        let cloudkit_path = self.cloud_path("cloudkit.plist");
        let cloudkit_state: CloudKitState = match plist::from_file(&cloudkit_path) {
            Ok(state) => state,
            Err(_) => {
                let state = CloudKitState::new(dsid.clone()).ok_or_else(|| ImError::msg("Could not set up CloudKit"))?;
                if let Err(error) = plist::to_file_xml(&cloudkit_path, &state) {
                    warn!("could not save the CloudKit state: {error}");
                }
                state
            }
        };
        let cloudkit = Arc::new(CloudKitClient {
            state: DebugRwLock::new(cloudkit_state),
            anisette: self.anisette.clone(),
            config: self.config.config(),
            token_provider: tokens.clone(),
        });

        let keychain_path = self.cloud_path("keychain.plist");
        let keychain_state: KeychainClientState = match plist::from_file(&keychain_path) {
            Ok(state) => state,
            Err(_) => {
                let delegate = tokens.get_mme_delegate().await?;
                let state = KeychainClientState::new(dsid, adsid, &delegate)
                    .ok_or_else(|| ImError::msg("Apple did not give this account an iCloud Keychain"))?;
                plist::to_file_xml(&keychain_path, &state).map_err(|e| ImError::msg(e.to_string()))?;
                state
            }
        };
        let save_path = keychain_path.clone();
        let keychain = Arc::new(KeychainClient {
            anisette: self.anisette.clone(),
            token_provider: tokens,
            state: DebugRwLock::new(keychain_state),
            config: self.config.config(),
            update_state: Box::new(move |update| {
                if let Err(error) = plist::to_file_xml(&save_path, update) {
                    warn!("could not save the iCloud Keychain state: {error}");
                }
            }),
            container: tokio::sync::Mutex::new(None),
            security_container: tokio::sync::Mutex::new(None),
            client: cloudkit.clone(),
        });
        let messages = Arc::new(CloudMessagesClient::new(cloudkit, keychain.clone()));

        let clients = CloudClients { keychain, messages };
        state.clients = Some(clients.clone());
        Ok(clients)
    }

    async fn clients_now(&self) -> Result<CloudClients> {
        let mut state = self.cloud.lock().await;
        self.cloud_clients(&mut state).await
    }

    fn device_code(&self) -> Option<String> {
        api::read_sealed(&self.cloud_path(DEVICE_CODE_FILE))
    }

    /// Fetch an attachment record's file, for an [`AttachmentInfo::token`] of `icloud:<record>`.
    pub(crate) async fn download_cloud_attachment(&self, record: &str, path: &std::path::Path) -> Result<()> {
        let clients = self.clients_now().await?;
        let file = std::fs::File::create(path)?;
        let record = record.to_string();
        let messages = clients.messages.clone();
        guarded(async move { messages.download_attachment(HashMap::from([(record, file)])).await }).await
    }
}

#[uniffi::export(async_runtime = "tokio")]
impl Session {
    /// Whether this device can read the account's messages in iCloud yet.
    pub async fn icloud_status(&self) -> Result<ICloudStatus> {
        let clients = self.clients_now().await?;
        Ok(ICloudStatus {
            joined: clients.keychain.is_in_clique().await,
            device_code: self.device_code(),
        })
    }

    /// The account's devices whose passcode can let this one into the iCloud Keychain.
    pub async fn icloud_devices(&self) -> Result<Vec<ICloudDevice>> {
        let clients = self.clients_now().await?;
        let keychain = clients.keychain.clone();
        let bottles = guarded(async move { keychain.get_viable_bottles().await }).await?;

        let mut state = self.cloud.lock().await;
        state.bottles.clear();
        let mut devices = Vec::new();
        for (escrow, metadata) in bottles {
            let Some(client) = metadata.client_metadata.as_dictionary() else { continue };
            devices.push(ICloudDevice {
                id: state.bottles.len() as u32,
                name: client.get("device_name").and_then(|v| v.as_string()).unwrap_or("Device").to_string(),
                model: client.get("device_model_class").and_then(|v| v.as_string()).unwrap_or("").to_string(),
                passcode_length: client
                    .get("SecureBackupNumericPassphraseLength")
                    .and_then(|v| v.as_unsigned_integer())
                    .unwrap_or(0) as u32,
            });
            state.bottles.push(escrow);
        }
        Ok(devices)
    }

    /// Join the iCloud Keychain with [device_id]'s passcode, from [`Session::icloud_devices`].
    pub async fn icloud_join(&self, device_id: u32, passcode: String) -> Result<()> {
        let clients = self.clients_now().await?;
        let bottle = self
            .cloud
            .lock()
            .await
            .bottles
            .get(device_id as usize)
            .cloned()
            .ok_or_else(|| ImError::msg("That device is no longer listed. Pick it again."))?;

        let code = format!("{:06}", rand::thread_rng().gen_range(0..1_000_000));
        let keychain = clients.keychain.clone();
        let device_code = code.clone();
        let joined = guarded(async move {
            keychain.join_clique_from_escrow(&bottle, passcode.as_bytes(), device_code.as_bytes()).await
        })
        .await;
        if let Err(error) = joined {
            let text = error.to_string();
            if text.contains("Credential is not verified") {
                return Err(ImError::msg("That passcode is not right for this device"));
            }
            return Err(error);
        }
        api::write_sealed(&self.cloud_path(DEVICE_CODE_FILE), &code)?;
        info!("joined the iCloud Keychain");
        Ok(())
    }

    /// One page of the account's chats. Indexed here, so the messages that follow can be placed.
    pub async fn icloud_sync_chats(&self, token: Option<Vec<u8>>) -> Result<ICloudIndexPage> {
        let clients = self.clients_now().await?;
        let messages = clients.messages.clone();
        let (token, records, status) = guarded(async move { messages.sync_chats(token).await }).await?;
        let mut state = self.cloud.lock().await;
        let count = records.len() as u32;
        for chat in records.into_values().flatten() {
            state.index_chat(chat);
        }
        Ok(ICloudIndexPage { token, done: status == SYNC_COMPLETE, count })
    }

    /// One page of the account's attachment records, indexed for the messages that name them.
    pub async fn icloud_sync_attachments(&self, token: Option<Vec<u8>>) -> Result<ICloudIndexPage> {
        let clients = self.clients_now().await?;
        let messages = clients.messages.clone();
        let (token, records, status) = guarded(async move { messages.sync_attachments(token).await }).await?;
        let mut state = self.cloud.lock().await;
        let count = records.len() as u32;
        for (record, attachment) in records {
            if let Some(attachment) = attachment {
                state.index_attachment(record, &attachment);
            }
        }
        Ok(ICloudIndexPage { token, done: status == SYNC_COMPLETE, count })
    }

    /// One page of messages, newest first, as the events a live push of each would have produced.
    ///
    /// Call [`Session::icloud_sync_chats`] and [`Session::icloud_sync_attachments`] through to the
    /// end first: a message is placed by its chat record and finds its files by theirs.
    pub async fn icloud_sync_messages(&self, token: Option<Vec<u8>>) -> Result<ICloudMessagePage> {
        let clients = self.clients_now().await?;
        let messages = clients.messages.clone();
        let (token, records, status) = guarded(async move { messages.sync_messages(token).await }).await?;
        let state = self.cloud.lock().await;
        let count = records.len() as u32;
        let mut events: Vec<(u64, IncomingEvent)> = records
            .into_values()
            .flatten()
            .filter(|m| m.error == 0 || m.flags.contains(MessageFlags::IS_FROM_ME))
            .map(|m| (m.time.max(0) as u64, m))
            .filter_map(|(time, m)| state.to_event(m).map(|e| (time, e)))
            .collect();
        // Oldest first within the page, so a reply finds what it quotes when both are here.
        events.sort_by_key(|(time, _)| *time);
        Ok(ICloudMessagePage {
            token,
            done: status == SYNC_COMPLETE,
            count,
            events: events.into_iter().map(|(_, e)| e).collect(),
        })
    }
}
