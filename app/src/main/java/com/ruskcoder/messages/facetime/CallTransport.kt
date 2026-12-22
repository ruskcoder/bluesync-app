package com.ruskcoder.messages.facetime

/**
 * The seam between the Android call stack and the FaceTime protocol.
 *
 * Everything on this side of it is platform work: capturing the camera and the screen, encoding and
 * decoding, the microphone and the speaker, the system call UI. Everything on the other side is
 * rustpush's `facetime` and `avconference` modules, which own signaling, the QuickRelay link, SRTP,
 * FEC and rate control. Media crosses as *encoded* frames in both directions — the Rust side
 * packetizes and depacketizes, it never touches pixels or PCM.
 *
 * Video is Annex-B throughout (start-code delimited NAL units), which is what `MediaCodec` emits
 * and accepts and what `avconference`'s `VideoSender` consumes. Parameter sets travel as their own
 * frame so a decoder can be (re)configured before the first picture arrives.
 */
interface CallTransport {

    /** Who the call is with, as the protocol names them (a handle such as `tel:` or `mailto:`). */
    val remoteHandles: List<String>

    /**
     * [remoteHandles] as the conversation stands now: a group's members arrive over several
     * messages, so the list a call rang in with can be short of the whole group.
     */
    suspend fun currentHandles(): List<String> = remoteHandles

    fun setSink(sink: CallMediaSink?)

    /** Answer a ringing incoming call. */
    fun accept(video: Boolean)

    /** Turn down a ringing incoming call without answering it. */
    fun decline()

    /** Leave the call, outgoing ringing included. */
    fun hangUp()

    /** Ring more people into the call; they appear as participants once they answer. */
    fun addMembers(handles: List<String>)

    fun setMuted(muted: Boolean)

    /** Start or stop publishing the camera stream. */
    fun setVideoEnabled(enabled: Boolean)

    /** Start or stop publishing a screen-share stream, which is separate from the camera. */
    fun setScreenEnabled(enabled: Boolean)

    /** One encoded video access unit, or a parameter-set frame when [EncodedVideoFrame.config]. */
    fun sendVideo(source: VideoSource, frame: EncodedVideoFrame)

    /**
     * One encoded audio frame. [samples] counts PCM samples at the payload's [AudioPayload.sampleRate]
     * since capture started; converting that to the stream's RTP clock is the protocol side's job.
     */
    fun sendAudio(payload: AudioPayload, frame: ByteArray, samples: Long)

    /**
     * Ask one remote stream for a frame to decode from: an IDR, after a decoder was (re)created
     * mid-stream; or with [recovery], after a lost frame, the sender's own recovery frame built
     * on a long-term reference, which is how an iPhone asks.
     */
    fun requestRemoteKeyFrame(participant: Long, source: VideoSource, recovery: Boolean = false)

    /** The audio payload this transport sends with, chosen by the protocol side. */
    val sendAudioPayload: AudioPayload
}

/** What the protocol side reports back. Called from protocol threads; implementations must not block. */
interface CallMediaSink {
    fun onStateChanged(state: CallPhase)
    fun onParticipantsChanged(participants: List<CallParticipant>)

    /** New decoder configuration for one remote stream: VPS/SPS/PPS (or SPS/PPS) as Annex-B. */
    fun onVideoConfig(participant: Long, source: VideoSource, codec: VideoCodec, parameterSets: ByteArray, width: Int, height: Int)

    /** One complete Annex-B access unit for a remote stream. */
    /**
     * One complete Annex-B access unit for a remote stream. [lost]: a frame it builds on never
     * arrived (by the sender's own frame numbering), so it must not be decoded. [recovers]: built
     * only on a long-term reference that did arrive, so decoding can resume on it.
     */
    fun onVideoSample(participant: Long, source: VideoSource, data: ByteArray, ptsUs: Long, lost: Boolean = false, recovers: Boolean = false)

    /** The sender's camera orientation, clockwise degrees (0, 90, 180, 270). */
    fun onVideoRotation(participant: Long, degrees: Int)

    /**
     * Which of a participant's video streams are on. A stream that stops sends no last frame, so
     * this is what takes a finished screen share or a turned-off camera off the screen.
     */
    fun onRemoteVideoState(participant: Long, camera: Boolean, screen: Boolean)

    /** A participant muted or unmuted their microphone. Ignored unless the sink overrides this. */
    fun onRemoteAudioState(participant: Long, muted: Boolean) {}

    fun onAudioFrame(participant: Long, payload: AudioPayload, frame: ByteArray)

    /**
     * One frame of the system audio a participant shares along with its screen. A separate stream
     * from its microphone, with its own codec state, so it must not share the microphone's decoder:
     * play it with `CallAudio.play(participant, payload, frame, AudioStream.SCREEN)`. Ignored unless
     * the sink overrides this.
     */
    fun onScreenAudioFrame(participant: Long, payload: AudioPayload, frame: ByteArray) {}

    /** The remote side lost a picture and needs an IDR to recover. */
    fun onKeyFrameRequested(source: VideoSource)

    /** Rate control moved the target for one of our streams. */
    fun onTargetBitrate(source: VideoSource, bitsPerSecond: Int)

    fun onEnded(reason: String?)
}

/** Places outgoing calls and announces incoming ones; implemented over the Rust session. */
interface FaceTimeBackend {
    suspend fun placeCall(handles: List<String>, video: Boolean): CallTransport

    /** A group call with exactly [handles] is going on without us, one [placeCall] would join. */
    suspend fun hasOngoing(handles: List<String>): Boolean
}

enum class CallPhase { RINGING_IN, RINGING_OUT, CONNECTING, CONNECTED, ENDED }

enum class VideoSource { CAMERA, SCREEN }

/** A participant's audio streams: its microphone, and the system audio of a screen share. */
enum class AudioStream { MIC, SCREEN }

enum class VideoCodec(val mime: String) {
    HEVC("video/hevc"),
    H264("video/avc"),
}

/**
 * Audio payloads FaceTime negotiates, by RTP payload type. EVS is what Apple sends by default; the
 * AAC variants are AAC-ELD at 24kHz in 20ms packets and 48kHz in 10ms packets.
 *
 * [sampleRate] is the PCM rate the codec runs at, not the RTP clock: the microphone stream's RTP
 * clock is 24kHz whatever the codec (`StreamId::clock_rate` in avconference). EVS is decoded at
 * 48kHz, which holds whatever bandwidth Apple codes at (the decoder resamples to its output rate).
 */
enum class AudioPayload(val rtpType: Int, val sampleRate: Int, val frameMs: Int) {
    EVS(108, 48_000, 20),
    AAC_ELD(104, 24_000, 20),
    AAC_ELD_48(101, 48_000, 10);

    val samplesPerFrame: Int get() = sampleRate * frameMs / 1000

    companion object {
        fun fromRtp(type: Int): AudioPayload? = entries.firstOrNull { it.rtpType == type }
    }
}

class CallParticipant(
    val id: Long,
    val handle: String,
    val videoOn: Boolean,
    val screenSharing: Boolean,
    val muted: Boolean,
) {
    fun withMuted(muted: Boolean) =
        if (muted == this.muted) this else CallParticipant(id, handle, videoOn, screenSharing, muted)
}

class EncodedVideoFrame(
    val data: ByteArray,
    val ptsUs: Long,
    val keyFrame: Boolean,
    val config: Boolean,
    val width: Int,
    val height: Int,
    /** Clockwise degrees the receiver should rotate the picture by to display it upright. */
    val rotation: Int,
)
