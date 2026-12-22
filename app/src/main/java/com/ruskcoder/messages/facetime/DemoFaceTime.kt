package com.ruskcoder.messages.facetime

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** How long a demo call rings before the other side "answers". */
private const val DEMO_RING_MS = 3_000L

/** The one participant a demo call has. */
private const val DEMO_PARTICIPANT = 1L

/**
 * FaceTime for demo mode: no Apple session, and nobody on the other end.
 *
 * Everything on this phone's side of a call is the real thing — [CallManager] starts the call
 * service, the camera, the microphone, the encoders and screen sharing exactly as it would on a
 * live call. Only the far end is made up: the call rings, is answered, and the person on it keeps
 * their camera off. What this side sends goes nowhere.
 *
 * Installed by [com.ruskcoder.messages.MessagesApp] while demo mode is on, so the call buttons in
 * the demo conversations work without an Apple Account.
 */
class DemoFaceTimeBackend : FaceTimeBackend {
    override suspend fun placeCall(handles: List<String>, video: Boolean): CallTransport = DemoCallTransport(handles)

    override suspend fun hasOngoing(handles: List<String>): Boolean = false
}

private class DemoCallTransport(override val remoteHandles: List<String>) : CallTransport {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @Volatile private var sink: CallMediaSink? = null
    @Volatile private var ended = false

    override fun setSink(sink: CallMediaSink?) {
        this.sink = sink
        if (sink == null) return
        scope.launch {
            delay(DEMO_RING_MS)
            if (ended) return@launch
            val people = remoteHandles.mapIndexed { i, handle ->
                CallParticipant(
                    id = DEMO_PARTICIPANT + i,
                    handle = handle,
                    videoOn = false,
                    screenSharing = false,
                    muted = false,
                )
            }
            sink.onParticipantsChanged(people)
            sink.onStateChanged(CallPhase.CONNECTED)
        }
    }

    override fun accept(video: Boolean) = Unit

    // Ended from this side: [CallManager] finishes the call itself, so there is nothing to report.
    override fun decline() { ended = true }

    override fun hangUp() { ended = true }

    override fun addMembers(handles: List<String>) = Unit
    override fun setMuted(muted: Boolean) = Unit
    override fun setVideoEnabled(enabled: Boolean) = Unit
    override fun setScreenEnabled(enabled: Boolean) = Unit
    override fun sendVideo(source: VideoSource, frame: EncodedVideoFrame) = Unit
    override fun sendAudio(payload: AudioPayload, frame: ByteArray, samples: Long) = Unit
    override fun requestRemoteKeyFrame(participant: Long, source: VideoSource, recovery: Boolean) = Unit

    override val sendAudioPayload: AudioPayload = AudioPayload.AAC_ELD
}
