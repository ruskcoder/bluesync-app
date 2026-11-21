package com.ruskcoder.messages.facetime

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.util.Log
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** PCM in, encoded packets out. One instance per stream; not thread-safe. */
interface CallAudioEncoder {
    /** [pcm] is exactly one frame of 16-bit mono samples. May return zero or several packets. */
    fun encode(pcm: ShortArray): List<ByteArray>

    /**
     * PCM samples each output packet covers, which is what its RTP timestamp has to advance by. Not
     * necessarily the input frame size: Android's AAC-ELD encoder emits 512-sample frames whatever it
     * is fed, and stamping those as 480 ran the audio clock 6% slow.
     */
    val frameSamples: Int get() = 0
    fun release()
}

/** Encoded packets in, PCM out. One instance per remote stream; not thread-safe. */
interface CallAudioDecoder {
    fun decode(packet: ByteArray): ShortArray?
    fun release()
}

/**
 * Codec instances by payload.
 *
 * EVS has no platform codec on Android. It comes from the 3GPP reference decoder (TS 26.443) in
 * [EvsNative], when the build has it (`scripts/fetch-evs.sh`); without it a call negotiated onto
 * EVS has no audio on this side. AAC-ELD is in every Android build through the platform's AAC codec.
 */
object CallAudioCodecs {
    /** The native EVS codec when one is linked in; null means EVS is unavailable. */
    @Volatile var evs: EvsFactory? = EvsNative.factory

    interface EvsFactory {
        /** Whether [encoder] gives one: sending EVS is only chosen when it does. */
        val canEncode: Boolean
        fun encoder(sampleRate: Int): CallAudioEncoder?
        fun decoder(sampleRate: Int): CallAudioDecoder
    }

    fun encoder(payload: AudioPayload): CallAudioEncoder? = when (payload) {
        AudioPayload.EVS -> evs?.encoder(payload.sampleRate)
        AudioPayload.AAC_ELD, AudioPayload.AAC_ELD_48 -> runCatching { AacEldEncoder(payload) }
            .onFailure { Log.e(TAG, "AAC-ELD encoder unavailable", it) }.getOrNull()
    }

    fun decoder(payload: AudioPayload): CallAudioDecoder? = when (payload) {
        AudioPayload.EVS -> runCatching { evs?.decoder(payload.sampleRate) }
            .onFailure { Log.e(TAG, "EVS decoder unavailable", it) }.getOrNull()
        AudioPayload.AAC_ELD, AudioPayload.AAC_ELD_48 -> runCatching { AacEldDecoder(payload) }
            .onFailure { Log.e(TAG, "AAC-ELD decoder unavailable", it) }.getOrNull()
    }

    private const val TAG = "CallAudioCodecs"
}

private const val AAC_MIME = MediaFormat.MIMETYPE_AUDIO_AAC
private const val CODEC_TIMEOUT_US = 5_000L
private const val ELD_FRAME_SAMPLES = 480

/**
 * The AudioSpecificConfig for mono AAC-ELD with 480-sample frames and no SBR — the decoder will not
 * configure for ELD without it, and the RTP stream never carries one.
 *
 * Bits: audioObjectType 39 (escaped: 31 then 6 bits of 7), samplingFrequencyIndex, channel
 * configuration 1, then ELDSpecificConfig with frameLengthFlag=1 (480), all three resilience flags
 * 0, ldSbrPresentFlag 0, and ELDEXT_TERM. Apple's exact ELD flags are an assumption until a capture
 * confirms them.
 */
/** The frame length an ELD AudioSpecificConfig declares (its frameLengthFlag), or null if it is not ELD. */
internal fun eldFrameLength(asc: ByteArray): Int? {
    var bit = 0
    fun read(count: Int): Int {
        var value = 0
        repeat(count) {
            val byte = asc.getOrNull(bit / 8)?.toInt() ?: return -1
            value = (value shl 1) or ((byte shr (7 - bit % 8)) and 1)
            bit++
        }
        return value
    }
    var objectType = read(5)
    if (objectType == 31) objectType = 32 + read(6)
    if (objectType != 39) return null
    if (read(4) == 15) read(24) // explicit sampling frequency
    read(4) // channel configuration
    return when (read(1)) {
        1 -> 480
        0 -> 512
        else -> null
    }
}

internal fun aacEldAudioSpecificConfig(sampleRate: Int): ByteArray {
    val frequencyIndex = when (sampleRate) {
        48_000 -> 3
        44_100 -> 4
        32_000 -> 5
        24_000 -> 6
        22_050 -> 7
        16_000 -> 8
        else -> error("No AAC frequency index for $sampleRate")
    }
    val bits = BitWriter()
    bits.write(31, 5)
    bits.write(39 - 32, 6)
    bits.write(frequencyIndex, 4)
    bits.write(1, 4)        // mono
    bits.write(1, 1)        // frameLengthFlag: 480 samples
    bits.write(0, 3)        // section/scalefactor/spectral data resilience
    bits.write(0, 1)        // ldSbrPresentFlag
    bits.write(0, 4)        // ELDEXT_TERM
    return bits.toByteArray()
}

private class BitWriter {
    private val bytes = ArrayList<Byte>()
    private var current = 0
    private var used = 0

    fun write(value: Int, count: Int) {
        for (i in count - 1 downTo 0) {
            current = (current shl 1) or ((value shr i) and 1)
            used++
            if (used == 8) {
                bytes.add(current.toByte())
                current = 0
                used = 0
            }
        }
    }

    fun toByteArray(): ByteArray {
        if (used > 0) bytes.add((current shl (8 - used)).toByte())
        return bytes.toByteArray()
    }
}

private class AacEldEncoder(payload: AudioPayload) : CallAudioEncoder {
    /** Read from the encoder's AudioSpecificConfig once it emits one; ELD frames are 480 or 512. */
    override var frameSamples = 512
        private set

    private val codec = MediaCodec.createEncoderByType(AAC_MIME)
    private val info = MediaCodec.BufferInfo()
    private var ptsUs = 0L
    private val frameUs = ELD_FRAME_SAMPLES * 1_000_000L / payload.sampleRate

    init {
        val format = MediaFormat.createAudioFormat(AAC_MIME, payload.sampleRate, 1).apply {
            setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectELD)
            setInteger(MediaFormat.KEY_BIT_RATE, if (payload.sampleRate >= 48_000) 64_000 else 32_000)
            setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, ELD_FRAME_SAMPLES * 2)
        }
        codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        codec.start()
    }

    override fun encode(pcm: ShortArray): List<ByteArray> {
        val input = codec.dequeueInputBuffer(CODEC_TIMEOUT_US)
        if (input >= 0) {
            val buffer = codec.getInputBuffer(input)!!
            buffer.clear()
            buffer.order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().put(pcm)
            codec.queueInputBuffer(input, 0, pcm.size * 2, ptsUs, 0)
            ptsUs += frameUs
        }
        val out = ArrayList<ByteArray>(1)
        while (true) {
            val index = codec.dequeueOutputBuffer(info, 0)
            if (index < 0) break
            val buffer = codec.getOutputBuffer(index)
            if (buffer != null && info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) {
                buffer.position(info.offset)
                buffer.limit(info.offset + info.size)
                val asc = ByteArray(info.size).also { buffer.get(it) }
                eldFrameLength(asc)?.let { frameSamples = it }
                Log.i("CallAudioCodecs", "AAC-ELD encoder config ${asc.joinToString("") { "%02x".format(it) }}: $frameSamples-sample frames")
            } else if (buffer != null && info.size > 0) {
                buffer.position(info.offset)
                buffer.limit(info.offset + info.size)
                out += ByteArray(info.size).also { buffer.get(it) }
            }
            codec.releaseOutputBuffer(index, false)
        }
        return out
    }

    override fun release() {
        runCatching { codec.stop() }
        runCatching { codec.release() }
    }
}

private class AacEldDecoder(payload: AudioPayload) : CallAudioDecoder {
    private val codec = MediaCodec.createDecoderByType(AAC_MIME)
    private val info = MediaCodec.BufferInfo()
    private var ptsUs = 0L
    /** What the decoder actually puts out; the track is mono, so anything wider is downmixed. */
    private var channels = 1

    init {
        val format = MediaFormat.createAudioFormat(AAC_MIME, payload.sampleRate, 1).apply {
            setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectELD)
            setInteger(MediaFormat.KEY_IS_ADTS, 0)
            setByteBuffer("csd-0", ByteBuffer.wrap(aacEldAudioSpecificConfig(payload.sampleRate)))
        }
        codec.configure(format, null, null, 0)
        codec.start()
    }

    override fun decode(packet: ByteArray): ShortArray? {
        val input = codec.dequeueInputBuffer(CODEC_TIMEOUT_US)
        if (input < 0) return null
        val buffer = codec.getInputBuffer(input)!!
        buffer.clear()
        buffer.put(packet)
        codec.queueInputBuffer(input, 0, packet.size, ptsUs, 0)
        ptsUs += 10_000

        var pcm: ShortArray? = null
        while (true) {
            val index = codec.dequeueOutputBuffer(info, if (pcm == null) CODEC_TIMEOUT_US else 0)
            if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                val format = codec.outputFormat
                channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceAtLeast(1)
                Log.i("CallAudioCodecs", "AAC-ELD decoder output $format")
                continue
            }
            if (index < 0) break
            val out = codec.getOutputBuffer(index)
            if (out != null && info.size > 0) {
                out.position(info.offset)
                out.limit(info.offset + info.size)
                val samples = ShortArray(info.size / 2)
                out.order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(samples)
                val mono = if (channels == 1) samples else downmix(samples, channels)
                pcm = pcm?.plus(mono) ?: mono
            }
            codec.releaseOutputBuffer(index, false)
        }
        return pcm
    }

    /** Average interleaved channels down to one. */
    private fun downmix(samples: ShortArray, channels: Int): ShortArray =
        ShortArray(samples.size / channels) { frame ->
            var sum = 0
            for (c in 0 until channels) sum += samples[frame * channels + c]
            (sum / channels).toShort()
        }

    override fun release() {
        runCatching { codec.stop() }
        runCatching { codec.release() }
    }
}
