package com.ruskcoder.messages.transcribe

import android.net.Uri
import java.io.File

/** One word of a transcript, and when in the clip it is said. */
data class TimedWord(val startMs: Long, val endMs: Long, val text: String)

/**
 * When each word of a voice message is said, kept beside the clip itself.
 *
 * A file next to the audio rather than a column on the message: the times are derived from the clip
 * the way its waveform is, they are only ever read while that clip is playing, and they go wherever
 * the clip goes — including away, when it is deleted.
 *
 * The format is what the native side writes: one word per line, `startMs<TAB>endMs<TAB>word`.
 */
object WordTimings {

    /** The file the times for [audio] live in, or null when [audio] is not a file on this device. */
    fun fileFor(audio: String): File? {
        val path = if (audio.startsWith("file:")) Uri.parse(audio).path else audio
        if (path.isNullOrBlank() || !path.startsWith("/")) return null
        return File("$path.words")
    }

    fun parse(raw: String): List<TimedWord> = raw.lineSequence().mapNotNull { line ->
        val parts = line.split('\t', limit = 3)
        if (parts.size < 3) return@mapNotNull null
        val start = parts[0].toLongOrNull() ?: return@mapNotNull null
        val end = parts[1].toLongOrNull() ?: return@mapNotNull null
        val text = parts[2].trim().takeIf { it.isNotEmpty() } ?: return@mapNotNull null
        TimedWord(start, end.coerceAtLeast(start), text)
    }.toList()

    fun load(audio: String): List<TimedWord>? {
        val file = fileFor(audio)?.takeIf { it.isFile } ?: return null
        return runCatching { parse(file.readText()) }.getOrNull()?.takeIf { it.isNotEmpty() }
    }

    fun save(audio: String, raw: String) {
        val file = fileFor(audio) ?: return
        runCatching { file.writeText(raw) }
    }
}
