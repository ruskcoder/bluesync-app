package com.ruskcoder.messages.facetime

import android.util.Log

/**
 * The EVS decoder in `libevs_jni.so`: the 3GPP reference decoder, which only builds once
 * `scripts/fetch-evs.sh` has fetched its sources. Without it [factory] is null, and EVS (what an
 * iPhone sends in a FaceTime Audio call) stays undecodable, as before.
 *
 * Decode only. We keep sending AAC-ELD, which iPhones play fine.
 */
internal object EvsNative {

    private val available = runCatching { System.loadLibrary("evs_jni") }
        .onFailure { Log.i(TAG, "No EVS decoder in this build (scripts/fetch-evs.sh)") }
        .isSuccess

    /** A decoder handle for 20ms frames out at [sampleRate]; 0 if it could not be made. */
    external fun open(sampleRate: Int): Long

    /** One EVS frame (compact or header-full) in; one frame of PCM out, or null if it was not EVS. */
    external fun decode(handle: Long, frame: ByteArray): ShortArray?

    external fun close(handle: Long)

    /** EVS for [CallAudioCodecs], or null when the library was built without it. */
    val factory: CallAudioCodecs.EvsFactory? = if (!available) null else object : CallAudioCodecs.EvsFactory {
        override val canEncode = false
        override fun encoder(sampleRate: Int): CallAudioEncoder? = null
        override fun decoder(sampleRate: Int): CallAudioDecoder = EvsDecoder(sampleRate)
    }

    private const val TAG = "EvsNative"
}

private class EvsDecoder(private val sampleRate: Int) : CallAudioDecoder {
    private var handle = EvsNative.open(sampleRate).also {
        check(it != 0L) { "EVS decoder would not open at $sampleRate Hz" }
    }
    private var frames = 0L

    override fun decode(packet: ByteArray): ShortArray? {
        if (handle == 0L) return null
        val pcm = EvsNative.decode(handle, packet)
        // The first few, then the odd one: shows the frame sizes (so bit rates) an iPhone uses.
        if (frames < 5 || frames % 1000 == 0L) {
            Log.i(TAG, "EVS frame #$frames: ${packet.size} bytes -> ${pcm?.size ?: "nothing"} samples at $sampleRate Hz")
        }
        frames++
        return pcm
    }

    override fun release() {
        if (handle != 0L) {
            EvsNative.close(handle)
            handle = 0L
        }
    }

    private companion object {
        const val TAG = "EvsDecoder"
    }
}
