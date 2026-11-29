package com.ruskcoder.messages.data.backup

import android.content.Context
import android.net.Uri
import android.util.Log
import androidx.core.net.toUri
import com.ruskcoder.messages.data.db.ChatEntity
import com.ruskcoder.messages.data.db.MessageEntity
import com.ruskcoder.messages.data.model.Attachment
import com.ruskcoder.messages.data.model.GroupMember
import com.ruskcoder.messages.data.repository.ChatRepository
import com.ruskcoder.messages.imessage.AttachmentDownloads
import com.ruskcoder.messages.imessage.Handles
import com.ruskcoder.messages.util.appJson
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.builtins.ListSerializer
import java.io.File
import java.io.OutputStream
import java.io.Writer
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Writes conversations out as readable transcripts.
 *
 * Reads the store, not Apple: everything the app holds is there — what arrived live and what
 * [com.ruskcoder.messages.imessage.ICloudSync] read back out of iCloud alike. With media, the
 * export is a zip of one folder per conversation, its transcript beside the files it names; a
 * picture iCloud described but nobody has opened yet is fetched first, so it is in the zip rather
 * than named as missing. One conversation without media is a single text file.
 */
class TranscriptExporter(
    private val context: Context,
    private val chats: ChatRepository,
    private val downloads: AttachmentDownloads,
    private val scope: CoroutineScope,
) {
    data class Progress(
        val running: Boolean = false,
        val chatsDone: Int = 0,
        val chatsTotal: Int = 0,
        /** Set once a run finishes, with how many messages it wrote. */
        val finishedMessages: Int? = null,
        val error: String? = null,
    )

    private val _progress = MutableStateFlow(Progress())
    val progress: StateFlow<Progress> = _progress.asStateFlow()

    private var job: Job? = null

    /** Export [chatIds], or every conversation when null, to [target]. */
    fun start(target: Uri, chatIds: List<String>?, includeMedia: Boolean) {
        if (job?.isActive == true) return
        job = scope.launch(Dispatchers.IO) {
            _progress.value = Progress(running = true)
            runCatching {
                val all = chats.exportChats()
                val selected = chatIds?.let { ids -> all.filter { it.id in ids } } ?: all
                _progress.update { it.copy(chatsTotal = selected.size) }
                val stream = context.contentResolver.openOutputStream(target, "wt")
                    ?: error("Could not open the file to write")
                stream.use { write(it, selected, includeMedia, zip = includeMedia || chatIds == null || selected.size > 1) }
            }.onSuccess { written ->
                _progress.update { it.copy(running = false, finishedMessages = written) }
            }.onFailure { e ->
                Log.w(TAG, "transcript export failed", e)
                _progress.update { it.copy(running = false, error = e.message ?: e.toString()) }
            }
        }
    }

    fun dismiss() {
        if (job?.isActive != true) _progress.value = Progress()
    }

    private suspend fun write(out: OutputStream, selected: List<ChatEntity>, includeMedia: Boolean, zip: Boolean): Int {
        var written = 0
        if (!zip) {
            val chat = selected.firstOrNull() ?: return 0
            val writer = out.bufferedWriter()
            written += writeChat(writer, chat, chats.exportMessages(chat.id), media = null)
            writer.flush()
            _progress.update { it.copy(chatsDone = 1) }
            return written
        }
        val zipOut = ZipOutputStream(out.buffered())
        val usedFolders = mutableSetOf<String>()
        selected.forEachIndexed { index, chat ->
            val folder = uniqueName(safeName(displayName(chat)), usedFolders)
            val rows = chats.exportMessages(chat.id).let { if (includeMedia) withMedia(it) else it }
            val media = if (includeMedia) mutableMapOf<String, String>() else null
            if (media != null) {
                val usedFiles = mutableSetOf<String>()
                rows.forEach { row ->
                    val source = localFile(row) ?: return@forEach
                    val name = uniqueName(safeName(source.name.substringAfter('-')), usedFiles)
                    zipOut.putNextEntry(ZipEntry("$folder/media/$name"))
                    source.inputStream().use { it.copyTo(zipOut) }
                    zipOut.closeEntry()
                    media[row.id] = "media/$name"
                }
            }
            zipOut.putNextEntry(ZipEntry("$folder/transcript.txt"))
            val writer = zipOut.bufferedWriter()
            written += writeChat(writer, chat, rows, media)
            writer.flush()
            zipOut.closeEntry()
            _progress.update { it.copy(chatsDone = index + 1) }
        }
        zipOut.finish()
        zipOut.flush()
        return written
    }

    /** Fetch whatever a conversation's rows describe but this phone does not have yet. */
    private suspend fun withMedia(rows: List<MessageEntity>): List<MessageEntity> = rows.map { row ->
        if (row.attachmentToken == null || localFile(row) != null) return@map row
        val fetched = runCatching { downloads.resume(row) }.getOrNull() ?: return@map row
        runCatching { chats.setAttachmentPayload(row.id, fetched) }
        row.copy(payload = appJson.encodeToString(Attachment.serializer(), fetched), attachmentToken = null)
    }

    private fun writeChat(out: Writer, chat: ChatEntity, rows: List<MessageEntity>, media: Map<String, String>?): Int {
        val members = chat.members?.let {
            runCatching { appJson.decodeFromString(ListSerializer(GroupMember.serializer()), it) }.getOrNull()
        }.orEmpty()
        out.write("${displayName(chat)}\n")
        out.write("${rows.size} messages\n\n")
        var written = 0
        rows.forEach { row ->
            val line = describe(row, media) ?: return@forEach
            val who = when {
                row.mine -> "Me"
                else -> senderName(row, chat, members)
            }
            out.write("[${dateFormat.format(Date(row.createdAt))}] $who: $line\n")
            written++
        }
        return written
    }

    private fun describe(row: MessageEntity, media: Map<String, String>?): String? {
        val parts = mutableListOf<String>()
        row.replyToText?.takeIf { it.isNotBlank() }?.let { parts += "(replying to \"${it.take(60)}\")" }
        row.subject?.takeIf { it.isNotBlank() }?.let { parts += "[$it]" }
        when (row.kind) {
            "text" -> if (row.body.isNotBlank()) parts += row.body
            "audio" -> parts += media?.get(row.id)?.let { "[Voice message: $it]" } ?: "[Voice message]"
            "attachment" -> {
                val label = when (val attachment = attachmentOf(row)) {
                    is Attachment.Image -> if (attachment.sticker) "Sticker" else "Photo"
                    is Attachment.Video -> "Video"
                    is Attachment.File -> attachment.name.ifBlank { "File" }
                    null -> row.body.ifBlank { "Attachment" }
                    else -> row.body.ifBlank { "Attachment" }
                }
                parts += media?.get(row.id)?.let { "[$label: $it]" } ?: "[$label]"
                (attachmentOf(row) as? Attachment.Image)?.caption?.takeIf { it.isNotBlank() }?.let { parts += it }
            }
            else -> if (row.body.isNotBlank()) parts += row.body
        }
        if (row.edited) parts += "(edited)"
        return parts.joinToString(" ").takeIf { it.isNotBlank() }
    }

    private fun attachmentOf(row: MessageEntity): Attachment? = row.payload?.let {
        runCatching { appJson.decodeFromString(Attachment.serializer(), it) }.getOrNull()
    }

    /** The file on this phone a row's attachment or voice clip lives in, if it is here. */
    private fun localFile(row: MessageEntity): File? {
        val uri = when (row.kind) {
            "audio" -> row.audioUri
            "attachment" -> when (val attachment = attachmentOf(row)) {
                is Attachment.Image -> attachment.uri
                is Attachment.Video -> attachment.uri
                is Attachment.File -> attachment.uri
                else -> null
            }
            else -> null
        }?.takeIf { it.isNotBlank() } ?: return null
        val path = if (uri.startsWith("/")) uri else uri.toUri().path ?: return null
        return File(path).takeIf { it.isFile && it.length() > 0 }
    }

    private fun senderName(row: MessageEntity, chat: ChatEntity, members: List<GroupMember>): String {
        val handle = row.senderId ?: row.handle
        if (!chat.isGroup || handle == null) return displayName(chat)
        val key = Handles.key(handle)
        return members.firstOrNull { it.id == handle || runCatching { Handles.key(it.id) == key }.getOrDefault(false) }?.name
            ?: Handles.display(handle)
    }

    private fun displayName(chat: ChatEntity): String = chat.localName ?: chat.name.ifBlank { chat.id }

    private fun safeName(name: String): String =
        name.replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), "_").trim().take(80).ifBlank { "chat" }

    private fun uniqueName(name: String, used: MutableSet<String>): String {
        if (used.add(name)) return name
        val stem = name.substringBeforeLast('.')
        val ext = name.substringAfterLast('.', "").let { if (it.isEmpty() || it == name) "" else ".$it" }
        var n = 2
        while (!used.add("$stem ($n)$ext")) n++
        return "$stem ($n)$ext"
    }

    private val dateFormat = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault())

    private companion object {
        const val TAG = "TranscriptExporter"
    }
}
