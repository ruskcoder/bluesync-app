package com.ruskcoder.messages.facetime

import android.media.AudioManager
import android.media.ToneGenerator
import android.util.Log

/**
 * The ringing you hear while the far end is being rung: the network's own call-progress tone for
 * this region, on the call's voice stream, so it comes out of wherever the call will (the earpiece,
 * or the loudspeaker for a video call) and at the in-call volume.
 */
internal object Ringback {

    private const val TAG = "Ringback"
    private const val VOLUME = 80

    private var tone: ToneGenerator? = null

    @Synchronized
    fun start() {
        if (tone != null) return
        tone = runCatching { ToneGenerator(AudioManager.STREAM_VOICE_CALL, VOLUME) }
            .onFailure { Log.w(TAG, "No tone generator for the ringback", it) }
            .getOrNull()
            ?.also { it.startTone(ToneGenerator.TONE_SUP_RINGTONE) }
    }

    @Synchronized
    fun stop() {
        tone?.let {
            it.stopTone()
            it.release()
        }
        tone = null
    }
}
