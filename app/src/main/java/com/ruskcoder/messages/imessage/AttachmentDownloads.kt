package com.ruskcoder.messages.imessage

import android.content.Context
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.util.Log
import androidx.core.net.toUri
import com.ruskcoder.messages.data.model.Attachment
import com.ruskcoder.messages.data.db.MessageEntity
import com.ruskcoder.messages.util.appJson
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import uniffi.imessage_core.AttachmentInfo
import uniffi.imessage_core.downloadAttachment
import uniffi.imessage_core.downloadChatBackground
import com.ruskcoder.messages.util.ChatMedia
import com.ruskcoder.messages.util.saveAttachmentToDevice

/**
 * Fetches the bytes behind a received attachment.
 *
 * A message arrives carrying only an attachment's name, size and where to find it — Apple stores
 * the contents separately, and they have to be pulled down and decrypted before anything can be
 * shown. Files are fetched only after their durable Room row is committed. The serialized MMCS
 * token remains on that row until the download succeeds, so a process restart cannot make a
 * received file permanently unreachable.
 */
class AttachmentDownloads(
    private val context: Context,
    private val service: IMessageService,
) {
    /**
     * Rows whose bytes are being fetched right now.
     *
     * A message's own fetch and a [resume] pass both see the row as waiting — its token stays on it
     * until the download succeeds — and opening a conversation starts a pass. Without this the same
     * video was pulled twice at once, each transfer slowing the other, and the pass could pick up
     * the half-written file the first was still filling as though it were done.
     */
    private val inFlight: MutableSet<String> = ConcurrentHashMap.newKeySet()

    /** Whether a photo or video is saved to the phone once it has downloaded — see [Settings.autoSaveMedia]. */
    var autoSaveMedia: () -> Boolean = { false }

    /**
     * The attachment as it stands before anything is downloaded.
     *
     * Already the right *kind* of bubble: a photo on its way in is a photo, drawn as an empty tile
     * that fills itself in, rather than a file named after whatever the sender's phone called it.
     * That name is the one people were seeing as `____.png`, and a file bubble is also the one shape
     * a notification cannot put a picture in.
     */
    fun describeOnly(info: AttachmentInfo, caption: String?): Attachment = pending(info, caption)

    /**
     * Fetch [info] and describe it for storage, or null when its bytes did not arrive.
     *
     * Null rather than a file bubble, and the difference matters: the caller leaves the MMCS token
     * on the row for [resume] to try again, instead of writing a permanent document bubble pointing
     * at nothing. A failed download used to be indistinguishable from a document, which is how a
     * photo whose fetch lost the network became a file called `____.png` for good.
     */
    suspend fun fetch(
        messageId: String,
        info: AttachmentInfo,
        caption: String?,
        /** False for our own messages arriving from another of our devices: we already have those. */
        autoSave: Boolean = true,
    ): Attachment? {
        val safeName = safeName(info.name)
        val root = directory().canonicalFile
        val target = File(root, "$messageId-$safeName").canonicalFile
        require(target.parentFile == root) { "Attachment path escaped its storage directory" }
        if (target.exists() && target.length() > 0) return describe(info, target, caption)
        if (!inFlight.add(messageId)) return null

        return try {
            download(info.token, target)
            describe(info, target, caption).also { saved ->
                // Only on the download itself: a file already here was saved, or not, when it came.
                // A Genmoji is a glyph in the conversation, not a photo: only saved on request.
                val isGenmoji = saved is Attachment.Image && (saved.genmoji != null || info.genmoji != null)
                if (autoSave && autoSaveMedia() && !isGenmoji && (saved is Attachment.Image || saved is Attachment.Video)) {
                    withContext(Dispatchers.IO) {
                        runCatching { saveAttachmentToDevice(context, target.toUri().toString()) }
                    }
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "could not download ${info.name}", e)
            null
        } finally {
            inFlight.remove(messageId)
        }
    }

    /** A group photo from Apple, saved under [ChatMedia]. Null when it did not arrive. */
    suspend fun fetchGroupPhoto(token: String): String? {
        val target = ChatMedia.newFile(context, "group-photo")
        return try {
            downloadAttachment(service.session(), token, target.absolutePath)
            target.toUri().toString()
        } catch (e: Exception) {
            Log.w(TAG, "could not download a group photo", e)
            target.delete()
            null
        }
    }

    /**
     * A shared background from Apple, saved under [ChatMedia].
     *
     * Success with null is a background that has no picture to show, which is what an iPhone sends
     * when one is taken off; a failure is one that did not arrive.
     */
    suspend fun fetchChatBackground(token: String): Result<String?> {
        val target = ChatMedia.newFile(context, "background")
        return try {
            if (downloadChatBackground(service.session(), token, target.absolutePath)) {
                Result.success(target.toUri().toString())
            } else {
                Result.success(null)
            }
        } catch (e: Exception) {
            Log.w(TAG, "could not download a chat background", e)
            target.delete()
            Result.failure(e)
        }
    }

    /** Drops a picture [fetchGroupPhoto] or [fetchChatBackground] stored, once nothing shows it. */
    fun deleteChatMedia(uri: String?) = ChatMedia.delete(uri)

    /** Resume a download whose durable MMCS token survived a process restart. */
    suspend fun resume(row: MessageEntity): Attachment? {
        val token = row.attachmentToken ?: return null
        val stored = row.payload?.let {
            runCatching { appJson.decodeFromString(Attachment.serializer(), it) }.getOrNull()
        }
        // Whatever is still waiting for its bytes: a file, a photo or a clip promised by [pending],
        // or a sticker waiting for its picture. Anything that already has a uri is done.
        val name = when (stored) {
            is Attachment.File -> stored.name
            is Attachment.Image ->
                if (stored.uri.isNotBlank()) return null
                else if (stored.sticker) "sticker" else "image"
            is Attachment.Video -> if (stored.uri.isNotBlank()) return null else "video"
            else -> return null
        }
        val root = directory().canonicalFile
        val target = File(root, "${row.id}-${safeName(name)}").canonicalFile
        require(target.parentFile == root) { "Attachment path escaped its storage directory" }
        // Already being fetched as it landed. A second transfer of the same bytes would only halve
        // the bandwidth of the first; if that one fails, the next pass picks the row up.
        if (!inFlight.add(row.id)) return null
        return try {
            // A file left by a build that wrote downloads in place may be the front half of one that
            // was cut off. A picture or a clip can say whether it is whole; a document cannot, and
            // is trusted as before.
            val whole = target.exists() && target.length() > 0 && when (stored) {
                is Attachment.Image -> stored.sticker || imageShape(target) != null
                is Attachment.Video -> videoShape(target) != null
                else -> true
            }
            if (!whole) download(token, target)
            val uri = target.toUri().toString()
            when (stored) {
                is Attachment.Image -> {
                    val shape = imageShape(target)
                    stored.copy(
                        uri = uri,
                        width = shape?.first ?: stored.width,
                        height = shape?.second ?: stored.height,
                        genmoji = confirmedGenmoji(stored.genmoji, shape),
                    )
                }
                is Attachment.Video -> {
                    val shape = videoShape(target)
                    stored.copy(
                        uri = uri,
                        width = shape?.first ?: stored.width,
                        height = shape?.second ?: stored.height,
                        durationMs = shape?.third ?: stored.durationMs,
                    )
                }
                else -> (stored as Attachment.File).copy(uri = uri)
            }
        } catch (e: Exception) {
            Log.w(TAG, "could not resume $name", e)
            null
        } finally {
            inFlight.remove(row.id)
        }
    }

    /**
     * Pull [token]'s bytes into [target], which exists afterwards only if they all arrived.
     *
     * The transfer writes to a file beside it and is renamed into place at the end. Written in
     * place, a fetch cut off by a dropped connection or a killed process left the front half of
     * the file under its final name, and everything after that took a file that is there for one
     * that is finished: a clip that could never play, kept for good.
     */
    private suspend fun download(token: String, target: File) {
        val partial = File(target.parentFile, "${target.name}.part")
        try {
            downloadAttachment(service.session(), token, partial.absolutePath)
            if (partial.length() == 0L) throw IllegalStateException("download came back empty")
            if (!partial.renameTo(target)) throw IllegalStateException("could not move download into place")
        } finally {
            partial.delete()
        }
    }

    /**
     * What an attachment looks like before — or without — its bytes.
     *
     * The shape is taken from how the sender labelled it, since that is all there is to go on yet;
     * see [mediaKindOf] for why that is read from three places rather than one. An attachment
     * nothing identifies stays a file, which is the only honest thing to call unknown bytes.
     */
    private fun pending(info: AttachmentInfo, caption: String?): Attachment = when (info.mediaKind) {
        MediaKind.IMAGE -> Attachment.Image(
            uri = "",
            width = 0,
            height = 0,
            caption = caption,
            genmoji = info.genmoji,
        )
        MediaKind.VIDEO -> Attachment.Video(uri = "", width = 0, height = 0, caption = caption)
        MediaKind.FILE, MediaKind.UNKNOWN -> Attachment.File(
            uri = "",
            name = info.name,
            size = info.size.toLong(),
            mimeType = info.mime,
        )
    }

    /**
     * Build the stored form of an attachment whose bytes are here on disk.
     *
     * Images and videos become media bubbles: their dimensions can be read off the file, and the
     * thread needs those to lay the bubble out. Where the labels say nothing the bytes are asked
     * instead — a decoder that can read the header has answered the question more reliably than any
     * attribute could. A picture whose header this phone cannot read is still kept as a picture
     * rather than demoted to a document, for the same reason a sticker that fails to decode stays a
     * sticker: the bubble should be what was sent.
     */
    private fun describe(info: AttachmentInfo, localPath: File?, caption: String?): Attachment {
        if (localPath == null) return pending(info, caption)
        val uri = localPath.toUri().toString()
        val kind = info.mediaKind

        if (kind == MediaKind.IMAGE || kind == MediaKind.UNKNOWN) {
            val shape = imageShape(localPath)
            if (shape != null || kind == MediaKind.IMAGE) {
                return Attachment.Image(
                    uri = uri,
                    width = shape?.first ?: 0,
                    height = shape?.second ?: 0,
                    caption = caption,
                    genmoji = confirmedGenmoji(info.genmoji, shape),
                )
            }
        }

        if (kind == MediaKind.VIDEO || kind == MediaKind.UNKNOWN) {
            val shape = videoShape(localPath)
            if (shape != null || kind == MediaKind.VIDEO) {
                return Attachment.Video(
                    uri = uri,
                    width = shape?.first ?: 0,
                    height = shape?.second ?: 0,
                    durationMs = shape?.third,
                    caption = caption,
                )
            }
        }

        return Attachment.File(
            uri = uri,
            name = info.name,
            size = info.size.toLong(),
            mimeType = info.mime,
        )
    }

    /**
     * Keep a Genmoji verdict only if the bytes agree with it.
     *
     * A glyph with no description was recognised from a bare PNG reporting 0x0, which is a guess; a
     * real photo can report that too. Glyphs are square, so a picture clearly wider or taller than
     * that is a picture, not a Genmoji. A described glyph (an explicit wire marker) is trusted.
     */
    private fun confirmedGenmoji(genmoji: String?, shape: Pair<Int, Int>?): String? {
        if (genmoji == null || genmoji.isNotBlank() || shape == null) return genmoji
        val (w, h) = shape
        if (w <= 0 || h <= 0) return genmoji
        val ratio = w.toFloat() / h
        return if (ratio in 0.9f..1.1f) genmoji else null
    }

    /** A picture's pixel size, or null if the file cannot be read as one. */
    private fun imageShape(file: File): Pair<Int, Int>? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        runCatching { BitmapFactory.decodeFile(file.absolutePath, bounds) }
        return if (bounds.outWidth > 0 && bounds.outHeight > 0) {
            bounds.outWidth to bounds.outHeight
        } else {
            null
        }
    }

    /**
     * A clip's displayed size and length, or null if the file cannot be read as video.
     *
     * The rotation tag matters: a clip shot in portrait is stored as a landscape frame plus a
     * quarter turn, so taking the raw width and height would lay every phone video out on its side.
     */
    private fun videoShape(file: File): Triple<Int, Int, Long>? = runCatching {
        MediaMetadataRetriever().use { retriever ->
            retriever.setDataSource(file.absolutePath)
            fun tag(key: Int) = retriever.extractMetadata(key)?.toLongOrNull()
            val rawWidth = tag(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toInt() ?: return null
            val rawHeight = tag(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toInt() ?: return null
            if (rawWidth <= 0 || rawHeight <= 0) return null
            val rotation = tag(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toInt() ?: 0
            val turned = rotation == 90 || rotation == 270
            Triple(
                if (turned) rawHeight else rawWidth,
                if (turned) rawWidth else rawHeight,
                tag(MediaMetadataRetriever.METADATA_KEY_DURATION) ?: 0L,
            )
        }
    }.getOrNull()

    private fun directory(): File =
        File(context.filesDir, "imessage/attachments").apply { mkdirs() }

    /** Remote names are labels, never paths. This also handles Windows separators in payloads. */
    private fun safeName(name: String): String {
        val leaf = name.substringAfterLast('/').substringAfterLast('\\')
        val cleaned = leaf
            .replace(Regex("[^A-Za-z0-9._-]"), "_")
            .trim('.', ' ')
            .takeLast(MAX_NAME)
        return cleaned.takeIf { it.isNotBlank() && it != "." && it != ".." } ?: "attachment"
    }

    private companion object {
        const val TAG = "AttachmentDownloads"

        /** Keeps a pathological filename from producing a path the filesystem rejects. */
        const val MAX_NAME = 80
    }
}
