package com.ruskcoder.messages.facetime

import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import uniffi.imessage_core.CallEvents
import uniffi.imessage_core.CallMember
import uniffi.imessage_core.CallState
import uniffi.imessage_core.FaceTime
import uniffi.imessage_core.FaceTimeCall
import uniffi.imessage_core.FaceTimeListener

/** Places calls through the Rust FaceTime client. */
class RustFaceTimeBackend(private val facetime: FaceTime) : FaceTimeBackend {
    override suspend fun placeCall(handles: List<String>, video: Boolean): CallTransport =
        RustCallTransport(facetime.placeCall(handles, video))

    override suspend fun hasOngoing(handles: List<String>): Boolean = facetime.hasOngoing(handles)
}

/** Hands calls that ring this device to [CallManager], named the way the chat list names them. */
class RustFaceTimeListener : FaceTimeListener {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onIncomingCall(call: FaceTimeCall, caller: String, video: Boolean) {
        val transport = RustCallTransport(call)
        scope.launch {
            val identity = runCatching { CallManager.identityFor(transport.remoteHandles) }
                .onFailure { Log.w("RustFaceTimeListener", "Could not name incoming call", it) }
                .getOrNull()
            CallManager.onIncomingCall(transport, identity ?: CallIdentity(displayHandle(caller)), video)
        }
    }
}

private fun displayHandle(handle: String): String =
    handle.removePrefix("tel:").removePrefix("mailto:")

/**
 * One call, over a [FaceTimeCall].
 *
 * Signaling calls suspend and are fired onto [scope]; media calls are synchronous, made from the
 * encoder and capture threads, and dropped on the Rust side until the AV session has said what to
 * send on. Video must be HEVC: avconference's sender packetizes nothing else.
 */
class RustCallTransport(private val call: FaceTimeCall) : CallTransport {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** The size each source's sender was last prepared for. */
    private val prepared = HashMap<VideoSource, Pair<Int, Int>>()
    @Volatile private var warnedH264 = false

    override val remoteHandles: List<String> = call.remoteHandles()

    override suspend fun currentHandles(): List<String> = call.currentHandles()

    // EVS only with an encoder for it: the bundled EVS is decode-only, and iPhones play AAC-ELD.
    override val sendAudioPayload: AudioPayload =
        if (CallAudioCodecs.evs?.canEncode == true) AudioPayload.EVS else AudioPayload.AAC_ELD

    init {
        call.setAudioPayload(sendAudioPayload.rtpType.toUByte())
    }

    override fun setSink(sink: CallMediaSink?) {
        call.setEvents(sink?.let(::SinkEvents))
    }

    override fun accept(video: Boolean) = signal("accept") { call.accept(video) }

    override fun decline() = signal("decline") { call.decline() }

    override fun hangUp() = signal("hang up") { call.hangUp() }

    override fun addMembers(handles: List<String>) = signal("add members") { call.addMembers(handles) }

    override fun setMuted(muted: Boolean) = call.setMuted(muted)

    override fun setVideoEnabled(enabled: Boolean) {
        if (!enabled) synchronized(prepared) { prepared.remove(VideoSource.CAMERA) }
        signal("video") { call.setVideoEnabled(enabled) }
    }

    override fun setScreenEnabled(enabled: Boolean) {
        if (!enabled) synchronized(prepared) { prepared.remove(VideoSource.SCREEN) }
        signal("screen") { call.setScreenEnabled(enabled) }
    }

    override fun sendVideo(source: VideoSource, frame: EncodedVideoFrame) {
        if (!isHevc(frame)) {
            if (!warnedH264) Log.w(TAG, "FaceTime video needs HEVC; this encoder produced something else")
            warnedH264 = true
            return
        }
        val screen = source == VideoSource.SCREEN
        val size = frame.width to frame.height
        val changed = synchronized(prepared) { prepared.put(source, size) != size }
        if (changed) {
            scope.launch { call.prepareVideo(screen, frame.width.toUInt(), frame.height.toUInt()) }
        }
        call.sendVideo(
            screen,
            frame.data,
            frame.config,
            frame.width.toUInt(),
            frame.height.toUInt(),
            frame.rotation,
            frame.ptsUs,
        )
    }

    override fun sendAudio(payload: AudioPayload, frame: ByteArray, samples: Long) {
        call.sendAudio(payload.rtpType.toUByte(), frame, samples, payload.sampleRate.toUInt())
    }

    override fun requestRemoteKeyFrame(participant: Long, source: VideoSource, recovery: Boolean) {
        scope.launch { call.requestKeyFrame(participant.toULong(), source == VideoSource.SCREEN, recovery) }
    }

    private fun signal(what: String, block: suspend () -> Unit) {
        scope.launch {
            runCatching { block() }.onFailure { Log.e(TAG, "FaceTime $what failed", it) }
        }
    }

    /** An HEVC NAL header has a zero forbidden bit and a type below 64; H.264 never starts with VPS. */
    private fun isHevc(frame: EncodedVideoFrame): Boolean {
        val header = AnnexB.firstNalHeader(frame.data)?.toInt() ?: return true
        if (!frame.config) return true
        // A config frame leads with a VPS (type 32) in HEVC and an SPS (type 7) in H.264.
        return ((header shr 1) and 0x3F) == 32
    }

    private class SinkEvents(private val sink: CallMediaSink) : CallEvents {
        override fun onState(state: CallState) {
            sink.onStateChanged(
                when (state) {
                    CallState.RINGING_IN -> CallPhase.RINGING_IN
                    CallState.RINGING_OUT -> CallPhase.RINGING_OUT
                    CallState.CONNECTING -> CallPhase.CONNECTING
                    CallState.CONNECTED -> CallPhase.CONNECTED
                    CallState.ENDED -> CallPhase.ENDED
                },
            )
        }

        override fun onParticipants(participants: List<CallMember>) {
            sink.onParticipantsChanged(
                participants.map {
                    CallParticipant(
                        id = it.id.toLong(),
                        handle = it.handle,
                        videoOn = true,
                        screenSharing = false,
                        muted = false,
                    )
                },
            )
        }

        override fun onVideoConfig(participant: ULong, screen: Boolean, hevc: Boolean, parameterSets: ByteArray, width: Int, height: Int) {
            sink.onVideoConfig(
                participant.toLong(),
                if (screen) VideoSource.SCREEN else VideoSource.CAMERA,
                if (hevc) VideoCodec.HEVC else VideoCodec.H264,
                parameterSets,
                width,
                height,
            )
        }

        override fun onVideoSample(participant: ULong, screen: Boolean, data: ByteArray, ptsUs: Long, lost: Boolean, recovers: Boolean) {
            sink.onVideoSample(participant.toLong(), if (screen) VideoSource.SCREEN else VideoSource.CAMERA, data, ptsUs, lost, recovers)
        }

        override fun onVideoRotation(participant: ULong, degrees: Int) {
            sink.onVideoRotation(participant.toLong(), degrees)
        }

        override fun onRemoteVideoState(participant: ULong, camera: Boolean, screen: Boolean) {
            sink.onRemoteVideoState(participant.toLong(), camera, screen)
        }

        override fun onRemoteAudioState(participant: ULong, muted: Boolean) {
            sink.onRemoteAudioState(participant.toLong(), muted)
        }

        private var screenAudioFrames = 0L

        override fun onAudioFrame(participant: ULong, screen: Boolean, payloadType: UByte, frame: ByteArray) {
            val payload = AudioPayload.fromRtp(payloadType.toInt())
            if (screen) {
                val n = screenAudioFrames++
                if (n < 5 || n % 1000 == 0L) {
                    Log.i(TAG, "Screen audio frame #$n from $participant: payload $payloadType ($payload), ${frame.size} bytes")
                }
            }
            payload ?: return
            if (screen) {
                sink.onScreenAudioFrame(participant.toLong(), payload, frame)
            } else {
                sink.onAudioFrame(participant.toLong(), payload, frame)
            }
        }

        override fun onKeyFrameRequested(screen: Boolean) {
            sink.onKeyFrameRequested(if (screen) VideoSource.SCREEN else VideoSource.CAMERA)
        }

        override fun onTargetBitrate(screen: Boolean, bitsPerSecond: UInt) {
            sink.onTargetBitrate(if (screen) VideoSource.SCREEN else VideoSource.CAMERA, bitsPerSecond.toInt())
        }

        override fun onEnded(reason: String?) = sink.onEnded(reason)
    }

    private companion object {
        const val TAG = "RustCallTransport"
    }
}
