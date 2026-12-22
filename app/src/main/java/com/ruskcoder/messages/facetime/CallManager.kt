package com.ruskcoder.messages.facetime

import android.content.Context
import android.content.Intent
import android.os.SystemClock
import android.util.Log
import android.view.Surface
import com.ruskcoder.messages.data.db.AppDatabase
import com.ruskcoder.messages.data.db.toChatRecord
import com.ruskcoder.messages.data.model.GroupMember
import com.ruskcoder.messages.data.repository.ContactsRepository
import com.ruskcoder.messages.data.repository.groupForCall
import com.ruskcoder.messages.imessage.Handles
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** Identifies one remote video stream: a participant's camera or their screen. */
data class StreamKey(val participant: Long, val source: VideoSource)

/**
 * Who a call is with, as the chat list shows them. [members] is a group's roster, for the two-face
 * avatar the chat list draws when the group has no photo of its own; empty for a one-to-one.
 */
data class CallIdentity(
    val name: String,
    val photoUri: String? = null,
    val color: String? = null,
    val members: List<GroupMember> = emptyList(),
)

/** What the in-call UI draws for one remote video stream. */
data class RemoteVideo(val key: StreamKey, val width: Int, val height: Int, val rotation: Int)

data class CallUiState(
    val id: Long,
    val phase: CallPhase,
    val handles: List<String>,
    val displayName: String,
    /** The other person's address-book photo; null for a group or someone not in contacts. */
    val photoUri: String? = null,
    /** The conversation's avatar colour, so the call wears the face the chat list does. */
    val avatarColor: String? = null,
    /** A group conversation's roster, drawn as its two faces when it has no photo. */
    val members: List<GroupMember> = emptyList(),
    /** Whether the call was offered or placed as a video call; decides the ringing UI. */
    val videoCall: Boolean,
    val muted: Boolean = false,
    val cameraOn: Boolean = false,
    val frontCamera: Boolean = true,
    /** On the loudspeaker; every call starts there. False is the earpiece, or a headset when one is connected. */
    val speaker: Boolean = true,
    val screenSharing: Boolean = false,
    val connectedAt: Long? = null,
    val participants: List<CallParticipant> = emptyList(),
    val remoteVideo: List<RemoteVideo> = emptyList(),
    val endedReason: String? = null,
    /** Rang in rather than placed from here — what the call log's arrow says. */
    val incoming: Boolean = false,
    /** You ended it, by declining or hanging up, rather than the far end or the network. */
    val endedByMe: Boolean = false,
) {
    /** A call with a group conversation, however many of it have joined. */
    val isGroup: Boolean get() = handles.size > 1 || members.isNotEmpty() || participants.size > 1
}

/**
 * The one FaceTime call the app can be in, and everything wired to it.
 *
 * Owns the media pipeline for the call's lifetime: the camera and screen encoders feeding the
 * transport, the transport feeding the decoders and the speaker. The UI only reads [state] and
 * calls the actions here; the system call surfaces ([FaceTimeConnectionService], [CallService])
 * do the same.
 */
object CallManager {

    private const val TAG = "CallManager"
    private const val CONFIG_RETRY_MS = 1_000L

    /** End reasons the core gives for a call that rang and ended unconnected (kotlin_api/facetime.rs). */
    private const val REASON_DECLINED = "Declined"
    private const val REASON_ELSEWHERE = "Answered on another device"
    private val RANG_REASONS = setOf(REASON_DECLINED, "No answer", REASON_ELSEWHERE)
    private const val CAMERA_MIN_BITRATE = 150_000
    private const val CAMERA_MAX_BITRATE = 2_500_000
    private const val SCREEN_MIN_BITRATE = 300_000
    private const val SCREEN_MAX_BITRATE = 2_000_000

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private lateinit var appContext: Context

    /** Set once the Rust FaceTime surface is wired in; until then calls cannot be placed. */
    @Volatile var backend: FaceTimeBackend? = null

    private val _state = MutableStateFlow<CallUiState?>(null)
    val state: StateFlow<CallUiState?> = _state.asStateFlow()

    private var call: ActiveCall? = null

    /**
     * The call's camera, created with the call rather than with its transport: an outgoing call
     * waits seconds for the far end's devices to be looked up, and the preview should not.
     */
    private var camera: CameraCapture? = null

    /** The surface the UI last gave for your own picture, kept for whoever opens the camera next. */
    private var localPreview: Surface? = null

    fun init(context: Context) {
        if (::appContext.isInitialized) return
        appContext = context.applicationContext
        // Ringing out sounds like it, from the first moment until the far end picks up or it ends.
        scope.launch {
            state.map { it?.phase == CallPhase.RINGING_OUT }.distinctUntilChanged().collect { ringing ->
                if (ringing) Ringback.start() else Ringback.stop()
            }
        }
        // Ringing in sounds the phone's ringtone until it is answered, declined or given up on.
        scope.launch {
            state.map { it?.phase == CallPhase.RINGING_IN }.distinctUntilChanged().collect { ringing ->
                if (ringing) Ringer.start(appContext) else Ringer.stop()
            }
        }
        // Every call is one kind of call: video while anybody's picture is up, audio while nobody's
        // is. Video always plays on the loudspeaker, so the moment a picture comes on the sound moves
        // there; when the last one goes off it goes back to wherever it was before (the earpiece for
        // a call that was audio until then, the loudspeaker for one placed or answered as video).
        scope.launch {
            state.map { it != null && it.phase == CallPhase.CONNECTED && videoActive(it) }
                .distinctUntilChanged()
                .collect { video ->
                    val s = state.value ?: return@collect
                    val headset = call?.audio?.headsetConnected() == true
                    if (video) {
                        speakerBeforeVideo = s.speaker
                        if (!s.speaker && !headset) setSpeaker(true)
                    } else {
                        val before = speakerBeforeVideo ?: return@collect
                        speakerBeforeVideo = null
                        if (s.phase == CallPhase.CONNECTED && before != s.speaker && !headset) setSpeaker(before)
                    }
                }
        }
        // Recordings past the age the setting allows leave the album: at launch, and whenever the
        // setting is changed.
        scope.launch(Dispatchers.IO) {
            (appContext as com.ruskcoder.messages.MessagesApp).container.settingsRepository.settings
                .map { it.callRecordingRetentionDays }
                .distinctUntilChanged()
                .collect { days ->
                    runCatching { CallRecordings.prune(appContext, days) }
                        .onFailure { Log.w(TAG, "Pruning call recordings failed", it) }
                }
        }
    }

    /** The loudspeaker choice from before a picture came on, put back once nobody's is up. */
    @Volatile private var speakerBeforeVideo: Boolean? = null

    private fun settings() = (appContext as com.ruskcoder.messages.MessagesApp).container.settingsRepository.settings.value

    // ---- entry points -------------------------------------------------------------------------

    /** The protocol side announces a ringing incoming call. */
    @Synchronized
    fun onIncomingCall(transport: CallTransport, identity: CallIdentity, video: Boolean) {
        if (call != null) {
            // Busy: one call at a time, the way a phone line behaves.
            transport.decline()
            return
        }
        val cam = CameraCapture(appContext)
        camera = cam
        val active = ActiveCall(transport, wantVideo = false, camera = cam).apply { preview = localPreview }
        call = active
        _state.value = CallUiState(
            id = SystemClock.elapsedRealtime(),
            phase = CallPhase.RINGING_IN,
            handles = transport.remoteHandles,
            displayName = identity.name,
            photoUri = identity.photoUri,
            avatarColor = identity.color,
            members = identity.members,
            videoCall = video,
            // A video call rings with the camera previewing, so you see yourself before answering.
            cameraOn = video,
            incoming = true,
        )
        transport.setSink(active)
        CallTelecom.reportIncoming(appContext, identity.name, transport.remoteHandles.firstOrNull(), video)
        CallService.start(appContext)
    }

    /** A group call with these people is live without us, so the chat offers to join it. */
    suspend fun ongoingIn(handles: List<String>): Boolean =
        handles.size > 1 && runCatching { backend?.hasOngoing(handles) }.getOrNull() == true

    /** Start an outgoing call. Fails into an ended state when FaceTime isn't available. */
    fun placeCall(handles: List<String>, displayName: String, video: Boolean) {
        if (call != null) return
        _state.value = CallUiState(
            id = SystemClock.elapsedRealtime(),
            phase = CallPhase.RINGING_OUT,
            handles = handles,
            displayName = displayName,
            videoCall = video,
            cameraOn = video,
        )
        val cam = CameraCapture(appContext)
        camera = cam
        if (video) localPreview?.let { cam.start(true, null, it) }
        CallService.start(appContext)
        openCallScreen()
        scope.launch {
            val identity = runCatching { identityFor(handles) }.getOrNull() ?: return@launch
            _state.update { it?.copy(photoUri = identity.photoUri, avatarColor = identity.color, members = identity.members) }
        }
        val backend = backend ?: run {
            finish("FaceTime isn't available on this device yet")
            return
        }
        scope.launch {
            val transport = runCatching { backend.placeCall(handles, video) }.getOrElse {
                Log.e(TAG, "placeCall failed", it)
                finish(it.message ?: "Call failed")
                return@launch
            }
            if (camera !== cam) {
                // Ended while the call was still being set up.
                transport.hangUp()
                return@launch
            }
            val active = ActiveCall(transport, wantVideo = video, camera = cam).apply { preview = localPreview }
            call = active
            transport.setSink(active)
            CallTelecom.reportOutgoing(appContext, displayName, handles.firstOrNull(), video)
            if (video) active.startCamera()
        }
    }

    // ---- actions ------------------------------------------------------------------------------

    fun accept(video: Boolean) {
        val active = call ?: return
        // Answered from two places at once (the call screen and Telecom, a headset, the notification):
        // only the first counts. A second went on to join the call again and restart the camera.
        if (state.value?.phase != CallPhase.RINGING_IN) return
        active.wantVideo = video
        active.transport.accept(video)
        // Mute chosen on the ringing screen only reaches the far end once there is a call to send it on.
        if (state.value?.muted == true) active.transport.setMuted(true)
        _state.update { it?.copy(phase = CallPhase.CONNECTING, cameraOn = video) }
        activate()
        if (video) active.startCamera() else active.stopCamera()
    }

    /**
     * Answered from outside the app (a headset button, a car, a watch): the call screen is how it is
     * hung up, muted and seen, so it comes up with it.
     */
    fun acceptFromSystem(video: Boolean) {
        if (state.value?.phase != CallPhase.RINGING_IN) return
        accept(video)
        runCatching { openCallScreen() }.onFailure { Log.w(TAG, "Couldn't bring the call screen up", it) }
    }

    fun decline() {
        // Declining is for a call still ringing; anything later is hanging up, which also leaves.
        val phase = state.value?.phase
        if (phase != null && phase != CallPhase.RINGING_IN) {
            hangUp()
            return
        }
        call?.transport?.decline()
        _state.update { it?.copy(endedByMe = true) }
        finish(null)
    }

    /** Ring more people into the current call. */
    fun addToCall(handles: List<String>) {
        if (handles.isEmpty()) return
        val active = call ?: return
        active.transport.addMembers(handles.map(Handles::normalize))
    }

    /**
     * The conversation a call with [handles] belongs to, by its name in the chat list: the group
     * whose members are exactly these people, or the one-to-one filed under the single handle.
     * Null when there is no such conversation here.
     */
    suspend fun nameFor(handles: List<String>): String? = identityFor(handles)?.name

    /** [nameFor], with the face the chat list draws for that conversation. */
    suspend fun identityFor(handles: List<String>): CallIdentity? {
        val wanted = handles.map(Handles::key).toSet()
        if (wanted.isEmpty()) return null
        val chats = AppDatabase.get(appContext).chatDao().loadAll().map { it.toChatRecord() }
        if (wanted.size == 1) {
            val match = chats.firstOrNull { !it.group && Handles.key(it.id) in wanted }
            if (match != null && match.name.isNotBlank()) {
                return CallIdentity(match.name, match.photoUri?.takeIf { it.isNotBlank() }, match.color)
            }
        } else {
            groupForCall(wanted, chats)?.takeIf { it.name.isNotBlank() }?.let { match ->
                return CallIdentity(
                    match.name,
                    match.groupPhotoUri?.takeIf { it.isNotBlank() },
                    match.color,
                    match.members,
                )
            }
        }
        // No conversation with them here (or one still filed under their number): the address book
        // names a one-to-one caller just the same.
        val repo = ContactsRepository(appContext)
        val book = runCatching { repo.loadContacts() }.getOrDefault(emptyList())
        if (wanted.size == 1) {
            val contact = repo.contactForHandle(handles.first(), book) ?: return null
            return CallIdentity(contact.name, contact.photoUri?.takeIf { it.isNotBlank() }, contact.color)
        }
        // A group with no conversation of its own here: name it by its people, each from the address
        // book or else by their handle.
        val names = handles.distinctBy(Handles::key).map { h ->
            repo.contactForHandle(h, book)?.name ?: Handles.display(h)
        }
        return CallIdentity(names.joinToString(", "))
    }

    fun hangUp() {
        call?.transport?.hangUp()
        _state.update { it?.copy(endedByMe = true) }
        finish(null)
    }

    fun setMuted(muted: Boolean) {
        val active = call ?: return
        active.audio.muted = muted
        if (state.value?.phase != CallPhase.RINGING_IN) active.transport.setMuted(muted)
        _state.update { it?.copy(muted = muted) }
    }

    fun setCameraOn(on: Boolean) {
        val active = call ?: return
        active.wantVideo = on
        val ringing = state.value?.phase == CallPhase.RINGING_IN
        _state.update { it?.copy(cameraOn = on) }
        if (on) active.startCamera() else active.stopCamera()
        if (!ringing) active.transport.setVideoEnabled(on)
    }

    fun flipCamera() {
        val front = !(state.value?.frontCamera ?: true)
        _state.update { it?.copy(frontCamera = front) }
        if (state.value?.cameraOn != true) return
        val active = call
        if (active != null) {
            active.startCamera()
        } else {
            localPreview?.let { camera?.start(front, null, it) }
        }
    }

    /**
     * Whether anybody's picture is up: your camera, or anyone else's camera or shared screen. This,
     * not how the call was placed, is what makes it a video call right now.
     */
    internal fun videoActive(s: CallUiState) = s.cameraOn || s.remoteVideo.isNotEmpty()

    /** Whether the call may be on the earpiece: nobody's picture is up. */
    private fun earpieceAllowed(s: CallUiState) = !videoActive(s)

    fun setSpeaker(on: Boolean) {
        val active = call ?: return
        val s = state.value ?: return
        // Off the loudspeaker means the earpiece unless a headset is there to take it.
        if (!on && !earpieceAllowed(s) && !active.audio.headsetConnected()) return
        if (!CallTelecom.routeToSpeaker(on)) active.audio.setSpeaker(on)
        _state.update { it?.copy(speaker = on) }
    }

    /**
     * How many more times the route asked for is pressed on Telecom. Going active, Telecom puts a
     * self-managed call on its own default route (the earpiece) without asking, after whatever the
     * call had already chosen; until a report agrees with the choice, the choice is asked for again.
     */
    @Volatile private var routeRetries = 0

    /** Tells Telecom the call is live, then holds it to the route the call chose. */
    private fun activate() {
        CallTelecom.markActive()
        val speaker = (state.value?.speaker ?: return) && call?.audio?.headsetConnected() != true
        routeRetries = 3
        CallTelecom.routeToSpeaker(speaker)
    }

    /** Telecom moved the audio: a headset connected, the user picked a route in the system UI, or its own default. */
    internal fun onAudioRouteChanged(speaker: Boolean) {
        val wanted = state.value?.speaker ?: return
        if (speaker != wanted && routeRetries > 0) {
            routeRetries--
            CallTelecom.routeToSpeaker(wanted)
            return
        }
        routeRetries = 0
        _state.update { it?.copy(speaker = speaker) }
    }

    /** Called with the MediaProjection consent result once [CallService] holds the projection type. */
    fun startScreenShare(resultCode: Int, data: Intent) {
        val active = call ?: return
        if (active.startScreen(resultCode, data)) {
            active.transport.setScreenEnabled(true)
            _state.update { it?.copy(screenSharing = true) }
        }
    }

    fun stopScreenShare() {
        val active = call ?: return
        active.stopScreen()
        active.transport.setScreenEnabled(false)
        _state.update { it?.copy(screenSharing = false) }
        CallService.demoteFromScreenShare(appContext)
    }

    // ---- surfaces from the UI -----------------------------------------------------------------

    fun attachLocalPreview(surface: Surface?) {
        localPreview = surface
        val active = call
        if (active == null) {
            // Still placing the call: the camera previews on its own until there is an encoder.
            val cam = camera ?: return
            val s = state.value
            if (surface != null && s?.cameraOn == true) cam.start(s.frontCamera, null, surface) else cam.stop()
            return
        }
        active.preview = surface
        val s = state.value
        if (s?.phase == CallPhase.RINGING_IN) {
            // The ringing preview runs on this surface alone, so it lives and dies with it.
            if (surface != null && s.cameraOn) active.startCamera() else active.stopCamera()
        } else {
            active.camera.setPreview(surface)
        }
    }

    fun attachRemoteSurface(key: StreamKey, surface: Surface?) {
        call?.attachRemote(key, surface)
    }

    fun localCaptureSize() = camera?.captureSize(state.value?.frontCamera ?: true)

    // ---- internals ----------------------------------------------------------------------------

    private fun finish(reason: String?) {
        CameraDump.reset()
        _state.value?.let { recordInChat(it, reason, call?.transport) }
        val active = call
        call = null
        val recorder = active?.release()
        if (active == null) camera?.release()
        if (recorder != null) saveRecording(recorder, _state.value?.displayName.orEmpty())
        camera = null
        localPreview = null
        _state.update { it?.copy(phase = CallPhase.ENDED, endedReason = reason) }
        CallTelecom.markEnded(reason != null)
        CallService.stop(appContext)
        // Leave the ended state up long enough to read, then clear it — this call's, and only if it
        // is still the one showing. Checking `call == null` instead cleared a call placed in the
        // meantime, which has no `call` until it finishes setting up: its screen closed and its
        // notification went with it while it went on ringing out of sight.
        val ended = _state.value?.id
        scope.launch {
            kotlinx.coroutines.delay(if (reason != null) 2_500 else 800)
            _state.update { if (it != null && it.id == ended && it.phase == CallPhase.ENDED) null else it }
        }
    }

    /** Closes [recorder]'s file and files it in the gallery album, off the caller's thread. */
    private fun saveRecording(recorder: CallRecorder, with: String) {
        scope.launch(Dispatchers.IO) {
            val file = runCatching { recorder.finish() }.onFailure { Log.w(TAG, "Finishing the recording failed", it) }.getOrNull()
                ?: return@launch
            val saved = CallRecordings.save(appContext, file, with)
            kotlinx.coroutines.withContext(Dispatchers.Main) {
                android.widget.Toast.makeText(
                    appContext,
                    if (saved) "Call recording saved to ${CallRecordings.ALBUM}" else "Couldn't save the call recording",
                    android.widget.Toast.LENGTH_SHORT,
                ).show()
            }
            runCatching { CallRecordings.prune(appContext, settings().callRecordingRetentionDays) }
        }
    }

    /** The call [CallUiState.id] last filed, so a call that ends twice — we hang up, the far end confirms — is logged once. */
    @Volatile private var recordedId: Long? = null

    /**
     * Leave the call in its conversation, worded the way a phone's recents word it.
     *
     * A call that never got as far as ringing anyone (FaceTime unavailable, the lookup failed) is
     * not a call anybody would expect to find there, and is left out. One that rang and ended
     * without connecting (they declined, nobody answered, it was picked up on another device) is
     * kept, the way a phone's recents keep it; those used to be dropped with the failures.
     */
    private fun recordInChat(s: CallUiState, reason: String?, transport: CallTransport?) {
        if (s.phase == CallPhase.ENDED || recordedId == s.id) return
        recordedId = s.id
        val connectedAt = s.connectedAt
        val elsewhere = reason == REASON_ELSEWHERE
        if (connectedAt == null && reason != null && reason !in RANG_REASONS) return
        val kind = if (s.videoCall) "FaceTime Video" else "FaceTime Audio"
        val seconds = connectedAt?.let { (SystemClock.elapsedRealtime() - it) / 1000 } ?: 0
        val missed = s.incoming && connectedAt == null && !s.endedByMe && !elsewhere
        val title = if (missed) "Missed $kind" else kind
        val detail = when {
            connectedAt != null -> callLength(seconds)
            elsewhere -> "Answered on another device"
            missed -> ""
            s.incoming -> "Declined"
            reason == REASON_DECLINED -> "Declined"
            s.endedByMe -> "Cancelled"
            else -> "No answer"
        }
        val container = (appContext as com.ruskcoder.messages.MessagesApp).container
        val at = System.currentTimeMillis()
        scope.launch {
            // Who the conversation says the call was with, now that it is over. A group call rings
            // in with whoever the first messages named, often only the caller; filed with that
            // list, a missed group call landed in the caller's one-to-one instead of the group.
            val live = transport?.let { runCatching { it.currentHandles() }.getOrNull() }.orEmpty()
            val handles = (s.handles + live).distinctBy(Handles::key)
            runCatching {
                container.chatRepository.recordCall(
                    handles = handles,
                    name = s.displayName,
                    mine = !s.incoming,
                    video = s.videoCall,
                    seconds = seconds,
                    title = title,
                    detail = detail,
                    missed = missed,
                    at = at,
                )
            }.onFailure { Log.w(TAG, "Couldn't file the call in its conversation", it) }
        }
    }

    /** "7 secs", "1 min", "12 mins", "1 hr 5 mins" — the length a call bubble gives. */
    private fun callLength(seconds: Long): String = when {
        seconds < 60 -> if (seconds == 1L) "1 sec" else "$seconds secs"
        seconds < 3600 -> (seconds / 60).let { if (it == 1L) "1 min" else "$it mins" }
        else -> {
            val hours = seconds / 3600
            val minutes = (seconds % 3600) / 60
            "$hours hr" + if (minutes > 0) " $minutes ${if (minutes == 1L) "min" else "mins"}" else ""
        }
    }

    private fun openCallScreen() {
        appContext.startActivity(CallActivity.intent(appContext).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    private class RemoteStream(
        var codec: VideoCodec? = null,
        var parameterSets: ByteArray? = null,
        var width: Int = 0,
        var height: Int = 0,
        var surface: Surface? = null,
        var decoder: VideoDecoder? = null,
        /** The newest key frame seen, so a decoder created after it went past can still start. */
        var lastKeyFrame: Pair<ByteArray, Long>? = null,
        /** The sender said this stream is off (screen share ended, camera turned off). */
        var off: Boolean = false,
        /** When we last asked for a key frame because samples came without a configuration. */
        var configAskedAt: Long = 0,
        /**
         * A fresh decoder has no reference picture: delta frames fed to it come out as green smear.
         * Until a key frame arrives they are dropped, and one is asked for, while the placeholder shows.
         */
        var awaitingKey: Boolean = true,
        /**
         * Waiting since a frame was lost, rather than for a first key frame: a recovery frame
         * built on a long-term reference will do as well as an IDR.
         */
        var awaitingRecovery: Boolean = false,
        /**
         * The sender said it stopped this stream. Its picture stays down until a key frame
         * arrives — a configuration alone, arriving late, would put the old frame back up.
         */
        var stalled: Boolean = false,
    )

    private class ActiveCall(
        val transport: CallTransport,
        @Volatile var wantVideo: Boolean,
        val camera: CameraCapture,
    ) : CallMediaSink {
        val audio = CallAudio(appContext) { payload, packet, samples -> transport.sendAudio(payload, packet, samples) }
        private val screen = ScreenCapture(appContext) { stopScreenShare() }

        var preview: Surface? = null
        private var cameraEncoder: VideoEncoder? = null
        private var cameraCrop: CropRenderer? = null
        private var screenEncoder: VideoEncoder? = null
        private val remote = HashMap<StreamKey, RemoteStream>()
        private val rotations = java.util.concurrent.ConcurrentHashMap<Long, Int>()
        /** Who is muted, kept apart from the participant list: the list is rebuilt on every join or leave. */
        private val muted = java.util.concurrent.ConcurrentHashMap<Long, Boolean>()
        private var mediaStarted = false
        /** Recording the call, when the setting is on; started with the media, handed back by [release]. */
        @Volatile private var recorder: CallRecorder? = null

        fun startCamera() {
            val front = _state.value?.frontCamera ?: true
            releaseCameraEncoder()
            if (_state.value?.phase == CallPhase.RINGING_IN) {
                // Still ringing: the local preview only. Nothing is encoded until it is answered.
                preview?.let { camera.start(front, null, it) }
                return
            }
            val size = camera.encodeSize(front)
            val encoder = VideoEncoder(
                codec = VideoEncoder.preferredCodec(),
                width = size.width,
                height = size.height,
                frameRate = CameraCapture.FRAME_RATE,
                // What the session last asked for, or a conservative start until it says.
                initialBitrate = cameraBitrate(sessionTarget ?: 600_000),
                rotation = { camera.rotationDegrees() },
            ) { frame ->
                CameraDump.write(appContext, frame)
                transport.sendVideo(VideoSource.CAMERA, frame)
            }
            cameraEncoder = encoder
            // The camera draws at its own size; the crop takes it to the encoder's taller shape.
            val crop = CropRenderer(encoder.inputSurface, camera.captureSize(front), size)
            cameraCrop = crop
            camera.start(front, crop.inputSurface, preview)
        }

        fun stopCamera() {
            camera.stop()
            releaseCameraEncoder()
        }

        private fun releaseCameraEncoder() {
            cameraCrop?.release()
            cameraCrop = null
            cameraEncoder?.release()
            cameraEncoder = null
        }

        fun startScreen(resultCode: Int, data: Intent): Boolean {
            val size = screen.captureSize()
            screenEncoder?.release()
            val encoder = VideoEncoder(
                codec = VideoEncoder.preferredCodec(),
                width = size.width,
                height = size.height,
                frameRate = ScreenCapture.FRAME_RATE,
                initialBitrate = screenBitrate(sessionTarget ?: 600_000),
                rotation = { 0 },
                screenContent = true,
            ) { frame -> transport.sendVideo(VideoSource.SCREEN, frame) }
            screenEncoder = encoder
            // While recording, the share runs through the recorder, which passes every frame on
            // and records it too: the recording shows what you showed them.
            val target = recorder?.openScreenTee(encoder.inputSurface, size) ?: encoder.inputSurface
            if (!screen.start(resultCode, data, target, size)) {
                if (target !== encoder.inputSurface) recorder?.closeScreenTee()
                encoder.release()
                screenEncoder = null
                return false
            }
            applyBitrates()
            return true
        }

        fun stopScreen() {
            screen.stop()
            if (screenEncoder != null) recorder?.closeScreenTee()
            screenEncoder?.release()
            screenEncoder = null
            applyBitrates()
        }

        @Synchronized
        fun attachRemote(key: StreamKey, surface: Surface?) {
            val stream = remote.getOrPut(key) { RemoteStream() }
            if (stream.surface == surface) return
            stream.decoder?.release()
            stream.decoder = null
            stream.surface = surface
            if (surface != null) configureDecoder(key, stream)
        }

        private fun configureDecoder(key: StreamKey, stream: RemoteStream) {
            val surface = stream.surface ?: return
            val codec = stream.codec ?: return
            val sets = stream.parameterSets ?: return
            val decoder = stream.decoder ?: VideoDecoder(surface) {
                transport.requestRemoteKeyFrame(key.participant, key.source)
            }.also { stream.decoder = it }
            decoder.configure(codec, sets, stream.width, stream.height)
            val last = stream.lastKeyFrame
            if (last != null) decoder.decode(last.first, last.second, true)
            stream.awaitingKey = last == null
        }

        private fun startMedia() {
            if (mediaStarted) return
            mediaStarted = true
            Log.i(TAG, "media starting: audio ${transport.sendAudioPayload}, camera ${if (wantVideo) "on" else "off"}")
            audio.enterCallMode()
            // A call that starts with a picture up starts on the loudspeaker; one that starts as
            // audio starts on the earpiece, the way a phone call does. A headset takes either.
            val s = _state.value
            val speaker = !audio.headsetConnected() && (wantVideo || (s != null && videoActive(s)))
            if (!CallTelecom.routeToSpeaker(speaker)) audio.setSpeaker(speaker)
            _state.update { it?.copy(speaker = speaker) }
            audio.startCapture(transport.sendAudioPayload)
            if (wantVideo && cameraEncoder == null) startCamera()
            startRecording()
        }

        private fun startRecording() {
            if (!CallRecordings.supported || !settings().recordCalls) return
            val started = runCatching { CallRecorder(appContext) }
                .onFailure { Log.w(TAG, "Couldn't start recording the call", it) }
                .getOrNull() ?: return
            recorder = started
            audio.recordTap = started::pushAudio
        }

        /** Tears the call's media down; hands back its recording, still to be finished, if there was one. */
        fun release(): CallRecorder? {
            stopScreen()
            stopCamera()
            camera.release()
            audio.recordTap = null
            audio.release()
            if (mediaStarted) audio.exitCallMode()
            synchronized(this) {
                remote.values.forEach { it.decoder?.release() }
                remote.clear()
            }
            transport.setSink(null)
            return recorder.also { recorder = null }
        }

        // ---- CallMediaSink ----

        override fun onStateChanged(state: CallPhase) {
            when (state) {
                CallPhase.CONNECTED -> {
                    startMedia()
                    activate()
                    _state.update { it?.copy(phase = CallPhase.CONNECTED, connectedAt = it.connectedAt ?: SystemClock.elapsedRealtime()) }
                }
                CallPhase.ENDED -> finish(null)
                else -> _state.update { it?.copy(phase = state) }
            }
        }

        override fun onParticipantsChanged(participants: List<CallParticipant>) {
            val present = participants.map { it.id }.toSet()
            // Streams of someone not listed lose their picture but keep their configuration: the
            // list can arrive after their first frames (the IDS join trails the AV session), and
            // a stream forgotten then would stay dark until the far end restarted its camera.
            val shown = synchronized(this) {
                remote.forEach { (key, stream) ->
                    if (key.participant !in present) {
                        stream.decoder?.release()
                        stream.decoder = null
                    }
                }
                remote.filter { (key, stream) -> key.participant in present && stream.codec != null && !stream.off }
                    .map { (key, stream) -> RemoteVideo(key, stream.width, stream.height, rotationOf(key)) }
            }
            // Rotations are kept for the same reason: the core reports one only when it changes, so
            // one dropped here (it lands before the IDS join) never comes back, and the camera is
            // shown sideways and cropped for the rest of the call.
            _state.value?.participants?.map { it.id }?.filter { it !in present }?.forEach(audio::removeParticipant)
            // A call that rings in carries only whoever rang; the rest of a group show up as they
            // join. Fold them into the call's people, so it is filed and named as the group it is.
            val before = _state.value?.handles.orEmpty()
            val known = before.map(Handles::key).toSet()
            val joined = participants.map { it.handle }.filter { Handles.key(it) !in known }.distinctBy(Handles::key)
            if (joined.isNotEmpty()) {
                val all = before + joined
                _state.update { it?.copy(handles = all) }
                scope.launch {
                    val identity = runCatching { identityFor(all) }.getOrNull() ?: return@launch
                    _state.update {
                        it?.copy(displayName = identity.name, photoUri = identity.photoUri, avatarColor = identity.color, members = identity.members)
                    }
                }
            }
            _state.update { s ->
                s?.copy(
                    participants = participants.map { it.withMuted(muted[it.id] == true) },
                    remoteVideo = s.remoteVideo.filter { it.key.participant in present } +
                        shown.filter { new -> s.remoteVideo.none { it.key == new.key } },
                )
            }
        }

        override fun onRemoteVideoState(participant: Long, camera: Boolean, screen: Boolean) {
            for ((source, on) in listOf(VideoSource.CAMERA to camera, VideoSource.SCREEN to screen)) {
                val key = StreamKey(participant, source)
                val show = synchronized(this) {
                    val stream = remote[key] ?: return@synchronized null
                    if (stream.off == !on) return@synchronized null
                    stream.off = !on
                    if (!on) {
                        // What comes after a pause builds on a new key frame, not the old one —
                        // and until it arrives the surface would only show the frame it stopped on.
                        stream.lastKeyFrame = null
                        stream.awaitingKey = true
                        stream.stalled = true
                    }
                    // A stalled stream comes back with its next key frame, not with the word.
                    on && stream.codec != null && !stream.stalled
                } ?: continue
                Log.i(TAG, "remote $source of $participant is ${if (on) "on" else "off"}")
                if (show) {
                    synchronized(this) { remote[key] }?.let { publishRemote(key, it.width, it.height) }
                } else {
                    _state.update { s -> s?.copy(remoteVideo = s.remoteVideo.filter { it.key != key }) }
                }
            }
        }

        override fun onRemoteAudioState(participant: Long, muted: Boolean) {
            if (this.muted.put(participant, muted) == muted) return
            Log.i(TAG, "remote microphone of $participant is ${if (muted) "muted" else "on"}")
            _state.update { s ->
                s?.copy(participants = s.participants.map { if (it.id == participant) it.withMuted(muted) else it })
            }
        }

        override fun onVideoConfig(participant: Long, source: VideoSource, codec: VideoCodec, parameterSets: ByteArray, width: Int, height: Int) {
            val key = StreamKey(participant, source)
            synchronized(this) {
                val stream = remote.getOrPut(key) { RemoteStream() }
                stream.codec = codec
                stream.parameterSets = parameterSets
                stream.width = width
                stream.height = height
                // A fresh configuration means the stream is starting, whatever its group state said.
                stream.off = false
                configureDecoder(key, stream)
                // A stalled stream waits for a frame to draw: a configuration on its own, arriving
                // late, would put the old picture back up with nothing following it.
                !stream.stalled
            }.let { show -> if (show) publishRemote(key, width, height) }
        }

        override fun onVideoSample(participant: Long, source: VideoSource, data: ByteArray, ptsUs: Long, lost: Boolean, recovers: Boolean) {
            val key = StreamKey(participant, source)
            var reshow: RemoteStream? = null
            val (decoder, keyFrame) = synchronized(this) {
                val stream = remote.getOrPut(key) { RemoteStream() }
                if (stream.codec == null) {
                    // Frames without a configuration can never be shown. The sender repeats its
                    // parameter sets with each key frame, so ask for one now and then.
                    val now = SystemClock.elapsedRealtime()
                    if (now - stream.configAskedAt >= CONFIG_RETRY_MS) {
                        stream.configAskedAt = now
                        Log.i(TAG, "$source of $participant has no configuration; asking for a key frame")
                        transport.requestRemoteKeyFrame(participant, source)
                    }
                    return
                }
                val keyFrame = isKeyFrame(data, stream.codec)
                if (lost && !keyFrame && !stream.awaitingKey) {
                    // A frame this one builds on never arrived. Decoding on regardless is what
                    // turned the picture to blocks for seconds at a time. Ask the sender for its
                    // recovery frame straight away, as an iPhone does, and hold until it comes.
                    stream.awaitingKey = true
                    stream.awaitingRecovery = true
                    stream.configAskedAt = SystemClock.elapsedRealtime()
                    Log.i(TAG, "$source of $participant lost a frame; asking for a recovery frame")
                    transport.requestRemoteKeyFrame(participant, source, recovery = true)
                    return
                }
                if (recovers && stream.awaitingRecovery) {
                    Log.i(TAG, "$source of $participant recovered on a long-term reference")
                    stream.awaitingKey = false
                    stream.awaitingRecovery = false
                }
                if (keyFrame) {
                    stream.lastKeyFrame = data to ptsUs
                    stream.awaitingKey = false
                    stream.awaitingRecovery = false
                    if (stream.stalled) {
                        // Frames again, so it is on, whether or not that has been said yet.
                        stream.stalled = false
                        stream.off = false
                        reshow = stream
                    }
                } else if (stream.awaitingKey) {
                    val now = SystemClock.elapsedRealtime()
                    if (now - stream.configAskedAt >= CONFIG_RETRY_MS) {
                        stream.configAskedAt = now
                        // Still nothing to decode from: escalate to an IDR the sender cannot throttle.
                        Log.i(TAG, "$source of $participant: holding delta frames until a key frame")
                        transport.requestRemoteKeyFrame(participant, source, recovery = false)
                    }
                    return
                }
                (stream.decoder ?: return) to keyFrame
            }
            decoder.decode(data, ptsUs, keyFrame)
            reshow?.let {
                Log.i(TAG, "remote $source of $participant is sending again")
                publishRemote(key, it.width, it.height)
            }
        }

        override fun onVideoRotation(participant: Long, degrees: Int) {
            rotations[participant] = degrees
            _state.update { s ->
                s?.copy(remoteVideo = s.remoteVideo.map {
                    if (it.key.participant == participant && it.key.source == VideoSource.CAMERA) it.copy(rotation = degrees) else it
                })
            }
        }

        override fun onAudioFrame(participant: Long, payload: AudioPayload, frame: ByteArray) {
            audio.play(participant, payload, frame)
        }

        override fun onScreenAudioFrame(participant: Long, payload: AudioPayload, frame: ByteArray) {
            audio.play(participant, payload, frame, AudioStream.SCREEN)
        }

        override fun onKeyFrameRequested(source: VideoSource) {
            when (source) {
                VideoSource.CAMERA -> cameraEncoder?.requestKeyFrame()
                VideoSource.SCREEN -> screenEncoder?.requestKeyFrame()
            }
        }

        @Volatile private var sessionTarget: Int? = null

        /** The session has one rate for the whole uplink, whichever source it is reported for. */
        override fun onTargetBitrate(source: VideoSource, bitsPerSecond: Int) {
            sessionTarget = bitsPerSecond
            applyBitrates()
        }

        private fun applyBitrates() {
            val target = sessionTarget ?: return
            cameraEncoder?.setBitrate(cameraBitrate(target))
            screenEncoder?.setBitrate(screenBitrate(target))
        }

        /**
         * The shared screen is what the other side is looking at, so it gets most of the budget. The
         * limits are for a session target that strays: the rungs run from 10kbps, which is no picture
         * at all, to 9.9Mbps, which a phone's uplink can't carry and a face doesn't need.
         */
        private fun cameraBitrate(target: Int) =
            encoderBitrate(if (screenEncoder != null) target / 4 else target)
                .coerceIn(CAMERA_MIN_BITRATE, CAMERA_MAX_BITRATE)

        /** The session's target covers everything on the wire; leave room for audio and packet overhead. */
        private fun encoderBitrate(target: Int) = (target * 0.85).toInt()

        /**
         * Follows the session, within what a screen needs: below the floor text turns to mush and a
         * key frame alone would overrun it, above the cap the extra bits buy nothing visible.
         */
        private fun screenBitrate(target: Int) =
            encoderBitrate(target).coerceIn(SCREEN_MIN_BITRATE, SCREEN_MAX_BITRATE)

        override fun onEnded(reason: String?) = finish(reason)

        private fun rotationOf(key: StreamKey) =
            if (key.source == VideoSource.CAMERA) rotations[key.participant] ?: 0 else 0

        private fun publishRemote(key: StreamKey, width: Int, height: Int) {
            val entry = RemoteVideo(key, width, height, rotationOf(key))
            _state.update { s -> s?.copy(remoteVideo = s.remoteVideo.filter { it.key != key } + entry) }
        }

        private fun isKeyFrame(data: ByteArray, codec: VideoCodec?): Boolean {
            // Walk the NAL units; an IDR/IRAP anywhere in the access unit makes it a key frame.
            var i = 0
            while (i + 3 < data.size) {
                if (data[i] == 0.toByte() && data[i + 1] == 0.toByte() && data[i + 2] == 1.toByte()) {
                    val header = data[i + 3].toInt()
                    val hevcType = (header shr 1) and 0x3F
                    val avcType = header and 0x1F
                    if (codec == VideoCodec.H264 && avcType == 5) return true
                    if (codec != VideoCodec.H264 && hevcType in 16..21) return true
                    i += 3
                } else {
                    i++
                }
            }
            return false
        }
    }
}
