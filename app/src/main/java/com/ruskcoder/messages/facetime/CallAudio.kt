package com.ruskcoder.messages.facetime

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.AutomaticGainControl
import android.media.audiofx.NoiseSuppressor
import android.os.Build
import android.os.Process
import android.util.Log
import java.util.concurrent.ConcurrentHashMap

/**
 * The microphone and the speaker for one call.
 *
 * Capture runs on its own thread at the send codec's rate, one codec frame per read, with the
 * platform's echo canceller and noise suppressor attached to the recording session — a phone held
 * on speaker is unusable without them. Each remote audio stream (a participant's microphone, and
 * the system audio of its screen share) gets its own decoder and its own [AudioTrack]; the platform
 * mixes the tracks, which is all a group call needs.
 */
class CallAudio(
    private val context: Context,
    private val send: (payload: AudioPayload, packet: ByteArray, samples: Long) -> Unit,
) {
    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager

    @Volatile private var capturing = false
    @Volatile var muted = false

    /**
     * Sees every run of PCM the call carries — what the microphone sends (silence while muted) and
     * everything decoded for the speaker — keyed by its source, at its rate. Set while recording.
     */
    @Volatile var recordTap: ((source: Any, pcm: ShortArray, count: Int, rate: Int) -> Unit)? = null
    private var captureThread: Thread? = null
    private val effects = ArrayList<android.media.audiofx.AudioEffect>()

    private class Playback(val payload: AudioPayload, val decoder: CallAudioDecoder, val track: AudioTrack)
    private data class StreamKey(val participant: Long, val stream: AudioStream)
    private val playbacks = ConcurrentHashMap<StreamKey, Playback>()

    private var savedMode = AudioManager.MODE_NORMAL

    fun enterCallMode() {
        savedMode = audioManager.mode
        audioManager.mode = AudioManager.MODE_IN_COMMUNICATION
    }

    fun exitCallMode() {
        setSpeaker(false)
        audioManager.mode = savedMode
    }

    @SuppressLint("MissingPermission") // RECORD_AUDIO is requested before a call starts
    fun startCapture(payload: AudioPayload) {
        if (capturing) return
        val encoder = CallAudioCodecs.encoder(payload) ?: run {
            Log.w(TAG, "No encoder for $payload; sending no audio")
            return
        }
        val frame = payload.samplesPerFrame

        capturing = true
        captureThread = Thread({
            Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
            val pcm = ShortArray(frame)
            val silence = ShortArray(frame)
            // The RTP clock advances one codec frame per packet sent. Counted per packet, not per
            // capture read: the encoder can hand back two frames at once, and both need their own
            // timestamp.
            var sent = 0L
            var record: AudioRecord? = null
            var failures = 0
            var lastAttempt = 0L
            try {
                while (capturing) {
                    // The microphone can be unavailable when the call connects: the system refuses
                    // it to a call answered with no screen of ours in front, or another app is
                    // holding it. Opened once and given up on, the far end heard nothing for the
                    // rest of the call. Instead it is reopened until it works, and silence goes out
                    // meanwhile so their jitter buffer and our RTP clock keep running.
                    if (record == null) {
                        val now = android.os.SystemClock.elapsedRealtime()
                        if (now - lastAttempt >= REOPEN_INTERVAL_MS) {
                            lastAttempt = now
                            record = openRecord(payload, frame)
                            if (record != null) failures = 0
                        }
                    }
                    var read = 0
                    val live = record
                    if (live != null) {
                        while (read < frame && capturing) {
                            val n = live.read(pcm, read, frame - read)
                            if (n <= 0) break
                            read += n
                        }
                        if (read < frame) {
                            // A read that returns nothing means the recording stopped under us.
                            if (++failures >= MAX_READ_FAILURES) {
                                Log.w(TAG, "Microphone stopped delivering audio; reopening it")
                                closeRecord(live)
                                record = null
                            } else {
                                Thread.sleep(payload.frameMs.toLong())
                            }
                            continue
                        }
                        failures = 0
                    } else {
                        // No microphone yet: pace silence at the codec's frame rate.
                        Thread.sleep(payload.frameMs.toLong())
                    }
                    // Muted still sends: silence keeps the far end's jitter buffer and our RTP clock
                    // running, which is what an iPhone does too.
                    val input = if (muted || live == null) silence else pcm
                    recordTap?.let { tap -> runCatching { tap(MIC_SOURCE, input, frame, payload.sampleRate) } }
                    for (packet in encoder.encode(input)) {
                        send(payload, packet, sent)
                        sent += encoder.frameSamples.takeIf { it > 0 } ?: frame
                    }
                }
            } catch (_: InterruptedException) {
            } catch (e: Exception) {
                Log.e(TAG, "Capture loop failed", e)
            } finally {
                record?.let(::closeRecord)
                encoder.release()
            }
        }, "CallAudioCapture").apply { start() }
    }

    /** A started recording with the call's effects on it, or null when the microphone can't be had now. */
    @SuppressLint("MissingPermission")
    private fun openRecord(payload: AudioPayload, frame: Int): AudioRecord? {
        val minBuffer = AudioRecord.getMinBufferSize(payload.sampleRate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val record = try {
            AudioRecord(
                MediaRecorder.AudioSource.VOICE_COMMUNICATION,
                payload.sampleRate,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                maxOf(minBuffer, frame * 2 * 4),
            )
        } catch (e: Exception) {
            Log.w(TAG, "AudioRecord unavailable: ${e.message}")
            return null
        }
        // A constructor that does not throw can still hand back a recorder that never initialised,
        // and starting that one threw, which ended the capture thread for good.
        if (record.state != AudioRecord.STATE_INITIALIZED) {
            Log.w(TAG, "AudioRecord did not initialise; will retry")
            record.release()
            return null
        }
        attachEffects(record.audioSessionId)
        try {
            record.startRecording()
        } catch (e: Exception) {
            Log.w(TAG, "AudioRecord would not start: ${e.message}")
            closeRecord(record)
            return null
        }
        if (record.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
            Log.w(TAG, "AudioRecord is not recording; will retry")
            closeRecord(record)
            return null
        }
        Log.i(TAG, "Microphone open at ${payload.sampleRate}Hz")
        return record
    }

    private fun closeRecord(record: AudioRecord) {
        runCatching { record.stop() }
        record.release()
        synchronized(effects) {
            effects.forEach { runCatching { it.release() } }
            effects.clear()
        }
    }

    fun stopCapture() {
        capturing = false
        captureThread?.join(500)
        captureThread = null
        synchronized(effects) {
            effects.forEach { runCatching { it.release() } }
            effects.clear()
        }
    }

    /** One received packet from one of [participant]'s audio streams. Called on a protocol thread. */
    fun play(participant: Long, payload: AudioPayload, packet: ByteArray, stream: AudioStream = AudioStream.MIC) {
        val key = StreamKey(participant, stream)
        val playback = playbacks[key]?.takeIf { it.payload == payload }
            ?: createPlayback(key, payload) ?: return
        // Called from the protocol's thread through the Rust bridge: a codec or track failure must
        // not unwind into it, or one bad packet stops every stream after it.
        try {
            val pcm = playback.decoder.decode(packet) ?: return
            playback.track.write(pcm, 0, pcm.size, AudioTrack.WRITE_NON_BLOCKING)
            recordTap?.let { tap -> runCatching { tap(key, pcm, pcm.size, payload.sampleRate) } }
        } catch (e: Exception) {
            Log.w(TAG, "Playing audio from $participant failed; starting its stream over", e)
            playbacks.remove(key)?.let(::releasePlayback)
        }
    }

    fun removeParticipant(participant: Long) {
        AudioStream.entries.forEach { playbacks.remove(StreamKey(participant, it))?.let(::releasePlayback) }
    }

    /** Whether a wired or Bluetooth headset is there to carry the call instead of the phone's own speakers. */
    fun headsetConnected(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return false
        val headsets = buildSet {
            add(AudioDeviceInfo.TYPE_WIRED_HEADSET)
            add(AudioDeviceInfo.TYPE_WIRED_HEADPHONES)
            add(AudioDeviceInfo.TYPE_BLUETOOTH_SCO)
            add(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) add(AudioDeviceInfo.TYPE_USB_HEADSET)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) add(AudioDeviceInfo.TYPE_BLE_HEADSET)
        }
        return audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS).any { it.type in headsets }
    }

    fun setSpeaker(on: Boolean) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            if (on) {
                audioManager.availableCommunicationDevices
                    .firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }
                    ?.let { audioManager.setCommunicationDevice(it) }
            } else {
                audioManager.clearCommunicationDevice()
            }
        } else {
            @Suppress("DEPRECATION")
            audioManager.isSpeakerphoneOn = on
        }
    }

    fun release() {
        stopCapture()
        playbacks.values.forEach(::releasePlayback)
        playbacks.clear()
    }

    private fun createPlayback(key: StreamKey, payload: AudioPayload): Playback? {
        playbacks.remove(key)?.let(::releasePlayback)
        val decoder = CallAudioCodecs.decoder(payload) ?: run {
            Log.w(TAG, "No decoder for $payload from ${key.participant} ${key.stream}")
            return null
        }
        Log.i(TAG, "Playing ${key.stream} audio from ${key.participant} as $payload")
        return try {
            buildPlayback(key, payload, decoder)
        } catch (e: Exception) {
            Log.e(TAG, "Couldn't open a speaker track for ${key.participant}", e)
            decoder.release()
            null
        }
    }

    private fun buildPlayback(key: StreamKey, payload: AudioPayload, decoder: CallAudioDecoder): Playback {
        val screen = key.stream == AudioStream.SCREEN
        val minBuffer = AudioTrack.getMinBufferSize(payload.sampleRate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val track = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                    .setContentType(if (screen) AudioAttributes.CONTENT_TYPE_MUSIC else AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build(),
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(payload.sampleRate)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build(),
            )
            .setTransferMode(AudioTrack.MODE_STREAM)
            // System audio comes four 10ms frames to a packet, so it needs more room than the mic.
            .setBufferSizeInBytes(maxOf(minBuffer, payload.samplesPerFrame * 2 * if (screen) 16 else 6))
            .apply { if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY) }
            .build()
        track.play()
        return Playback(payload, decoder, track).also { playbacks[key] = it }
    }

    private fun releasePlayback(playback: Playback) {
        runCatching { playback.track.stop() }
        playback.track.release()
        playback.decoder.release()
    }

    private fun attachEffects(session: Int) = synchronized(effects) {
        runCatching {
            if (AcousticEchoCanceler.isAvailable()) AcousticEchoCanceler.create(session)?.also { it.enabled = true; effects += it }
            if (NoiseSuppressor.isAvailable()) NoiseSuppressor.create(session)?.also { it.enabled = true; effects += it }
            if (AutomaticGainControl.isAvailable()) AutomaticGainControl.create(session)?.also { it.enabled = true; effects += it }
        }.onFailure { Log.w(TAG, "Couldn't attach the call's audio effects", it) }
    }

    private companion object {
        const val TAG = "CallAudio"
        /** The recording's key for your own microphone. */
        const val MIC_SOURCE = "mic"
        /** How often an unavailable microphone is tried again. */
        const val REOPEN_INTERVAL_MS = 1_000L
        /** Empty reads in a row before a recording is taken to have died and is reopened. */
        const val MAX_READ_FAILURES = 25
    }
}
