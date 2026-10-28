package com.ruskcoder.messages.facetime

import android.content.Context
import android.util.Log
import java.io.File
import java.io.FileOutputStream

/**
 * Diagnostic: the first few seconds of the camera encoder's output, as a raw Annex-B file in the
 * app's external files directory, where `adb pull` can reach it on a release build. Overwritten
 * by each call.
 */
internal object CameraDump {
    private const val MAX_FRAMES = 120
    private var out: FileOutputStream? = null
    private var frames = 0

    @Synchronized
    fun write(context: Context, frame: EncodedVideoFrame) {
        if (frames >= MAX_FRAMES) return
        runCatching {
            val stream = out ?: run {
                val dir = context.getExternalFilesDir("ftdump") ?: return
                FileOutputStream(File(dir, "camera.h265"), false).also { out = it }
            }
            stream.write(frame.data)
            frames++
            if (frames == MAX_FRAMES) {
                stream.close()
                Log.i("CameraDump", "wrote $MAX_FRAMES frames (${frame.width}x${frame.height})")
            }
        }.onFailure { Log.w("CameraDump", "dump failed", it) }
    }

    /** Called when a call ends, so the next one records afresh. */
    @Synchronized
    fun reset() {
        runCatching { out?.close() }
        out = null
        frames = 0
    }
}
