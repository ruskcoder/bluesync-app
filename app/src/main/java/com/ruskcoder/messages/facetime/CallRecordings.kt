package com.ruskcoder.messages.facetime

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.os.Build
import android.provider.MediaStore
import android.util.Log
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Where finished call recordings go: their own album, "BlueSync Calls", in the phone's gallery —
 * and how long they stay there.
 */
object CallRecordings {

    private const val TAG = "CallRecordings"
    const val ALBUM = "BlueSync Calls"
    private val RELATIVE_PATH = "Movies/$ALBUM/"

    /** The choices the auto-delete setting offers, in days; 0 is never. */
    val RETENTION_CHOICES = listOf(0, 1, 3, 7, 14, 30, 90)

    fun retentionLabel(days: Int) = when (days) {
        0 -> "Never"
        1 -> "After 1 day"
        else -> "After $days days"
    }

    /** Scoped storage is what lets this write to the gallery without a storage permission. */
    val supported: Boolean get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q

    /** Publishes [file] to the album and deletes it from the cache. True when it made it there. */
    fun save(context: Context, file: File, with: String): Boolean {
        if (!supported) return false
        val stamp = SimpleDateFormat("yyyy-MM-dd HH.mm.ss", Locale.US).format(Date(file.lastModified()))
        val who = with.replace(Regex("[\\\\/:*?\"<>|]"), "").trim().take(60).ifBlank { "call" }
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, "FaceTime $who $stamp.mp4")
            put(MediaStore.MediaColumns.MIME_TYPE, "video/mp4")
            put(MediaStore.MediaColumns.RELATIVE_PATH, RELATIVE_PATH)
            put(MediaStore.MediaColumns.DATE_TAKEN, file.lastModified())
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val resolver = context.contentResolver
        val collection = MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val target = runCatching { resolver.insert(collection, values) }.getOrNull() ?: run {
            Log.w(TAG, "Couldn't make a gallery entry for the recording")
            return false
        }
        val copied = runCatching {
            file.inputStream().use { input ->
                resolver.openOutputStream(target).use { output ->
                    checkNotNull(output) { "no stream" }
                    input.copyTo(output)
                }
            }
        }.onFailure { Log.w(TAG, "Copying the recording to the gallery failed", it) }.isSuccess
        if (!copied) {
            runCatching { resolver.delete(target, null, null) }
            return false
        }
        values.clear()
        values.put(MediaStore.MediaColumns.IS_PENDING, 0)
        runCatching { resolver.update(target, values, null, null) }
        file.delete()
        return true
    }

    /**
     * Deletes the album's recordings older than [days]; 0 keeps them forever. Only recordings this
     * app made can be removed without asking, so any others in the folder are left alone.
     */
    fun prune(context: Context, days: Int) {
        if (!supported) return
        // Whatever an interrupted call left half-written in the cache.
        File(context.cacheDir, "call-recordings").listFiles()
            ?.filter { System.currentTimeMillis() - it.lastModified() > 6 * 60 * 60 * 1000L }
            ?.forEach { it.delete() }
        if (days <= 0) return
        val cutoff = System.currentTimeMillis() / 1000 - days * 24L * 60 * 60
        val collection = MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val resolver = context.contentResolver
        val old = runCatching {
            resolver.query(
                collection,
                arrayOf(MediaStore.MediaColumns._ID),
                "${MediaStore.MediaColumns.RELATIVE_PATH} = ? AND ${MediaStore.MediaColumns.DATE_ADDED} < ?",
                arrayOf(RELATIVE_PATH, cutoff.toString()),
                null,
            )?.use { cursor ->
                buildList { while (cursor.moveToNext()) add(ContentUris.withAppendedId(collection, cursor.getLong(0))) }
            }
        }.getOrNull().orEmpty()
        var deleted = 0
        for (uri in old) {
            if (runCatching { resolver.delete(uri, null, null) }.getOrDefault(0) > 0) deleted++
        }
        if (old.isNotEmpty()) Log.i(TAG, "Auto-deleted $deleted of ${old.size} recordings older than $days days")
    }
}
