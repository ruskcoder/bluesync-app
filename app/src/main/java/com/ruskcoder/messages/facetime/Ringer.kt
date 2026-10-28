package com.ruskcoder.messages.facetime

import android.app.NotificationManager
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.Ringtone
import android.media.RingtoneManager
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.util.Log

/**
 * The phone's own ringtone, and the ring vibration, while an incoming call waits to be answered.
 *
 * The incoming notification's channel sound is not enough: while Telecom holds the self-managed
 * call in its ringing state the system plays nothing for it, so the app rings itself, the way the
 * phone app does. The ringer mode is honoured (silent rings not at all, vibrate only buzzes), and so
 * is Do Not Disturb.
 */
internal object Ringer {

    private const val TAG = "Ringer"
    private val PATTERN = longArrayOf(0, 1_000, 1_000)

    private var ringtone: Ringtone? = null
    private var vibrator: Vibrator? = null

    @Synchronized
    fun start(context: Context) {
        if (ringtone != null || vibrator != null) return
        val audio = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        if (!interruptionsAllowed(context)) return
        val mode = audio.ringerMode
        if (mode == AudioManager.RINGER_MODE_SILENT) return

        if (mode == AudioManager.RINGER_MODE_NORMAL && audio.getStreamVolume(AudioManager.STREAM_RING) > 0) {
            ringtone = runCatching {
                RingtoneManager.getRingtone(context, RingtoneManager.getActualDefaultRingtoneUri(context, RingtoneManager.TYPE_RINGTONE)
                    ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE))
            }.onFailure { Log.w(TAG, "No ringtone to play", it) }.getOrNull()?.apply {
                audioAttributes = AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_NOTIFICATION_RINGTONE)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build()
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) isLooping = true
                play()
            }
        }

        vibrator = vibratorOf(context)?.takeIf { it.hasVibrator() }?.apply {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                vibrate(
                    VibrationEffect.createWaveform(PATTERN, 0),
                    AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_NOTIFICATION_RINGTONE).build(),
                )
            } else {
                @Suppress("DEPRECATION")
                vibrate(PATTERN, 0)
            }
        }
    }

    @Synchronized
    fun stop() {
        ringtone?.stop()
        ringtone = null
        vibrator?.cancel()
        vibrator = null
    }

    private fun interruptionsAllowed(context: Context): Boolean {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return true
        return manager.currentInterruptionFilter == NotificationManager.INTERRUPTION_FILTER_ALL ||
            manager.currentInterruptionFilter == NotificationManager.INTERRUPTION_FILTER_UNKNOWN
    }

    private fun vibratorOf(context: Context): Vibrator? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            context.getSystemService(VibratorManager::class.java)?.defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
        }
}
