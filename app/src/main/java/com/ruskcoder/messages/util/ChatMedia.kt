package com.ruskcoder.messages.util

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.core.net.toUri
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Where a conversation's own pictures live: the group photo and the shared background, as Apple
 * sent them, and the photo picked for a group on this device.
 *
 * Copied in rather than pointed at. A picked photo's content uri stops resolving once the picker's
 * grant lapses, and a picture from Apple has nowhere else to be.
 */
object ChatMedia {
    private const val DirectoryName = "chat_media"

    /** The side of the square an iPhone sends a group photo at. */
    private const val GroupPhotoSide = 570

    private fun directory(context: Context): File =
        File(context.filesDir, DirectoryName).apply { mkdirs() }

    /** A fresh file to write one picture into. Never reused, so an image cache cannot serve a stale one. */
    fun newFile(context: Context, kind: String): File =
        File(directory(context), "$kind-${System.currentTimeMillis()}-${(0..9999).random()}")

    /**
     * The picture at [source], centre-cropped to a square and saved as a PNG, the shape Apple
     * wants a group photo in. Null when it could not be read.
     */
    suspend fun squarePhoto(context: Context, source: Uri): File? = withContext(Dispatchers.IO) {
        val decoded = runCatching {
            context.contentResolver.openInputStream(source)?.use { BitmapFactory.decodeStream(it) }
        }.getOrNull() ?: return@withContext null
        val side = minOf(decoded.width, decoded.height)
        val square = Bitmap.createBitmap(decoded, (decoded.width - side) / 2, (decoded.height - side) / 2, side, side)
        val scaled = if (side > GroupPhotoSide) Bitmap.createScaledBitmap(square, GroupPhotoSide, GroupPhotoSide, true) else square
        val target = newFile(context, "group-photo")
        runCatching {
            target.outputStream().use { scaled.compress(Bitmap.CompressFormat.PNG, 100, it) }
            target
        }.getOrNull()
    }

    /** Deletes a picture this object stored, and leaves alone any uri it did not hand out. */
    fun delete(uri: String?) {
        if (uri == null || !uri.startsWith("file:")) return
        val file = File(uri.toUri().path ?: return)
        if (file.parentFile?.name == DirectoryName) file.delete()
    }
}
