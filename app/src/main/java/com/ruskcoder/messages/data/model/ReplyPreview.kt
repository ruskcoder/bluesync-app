package com.ruskcoder.messages.data.model

import kotlinx.serialization.Serializable

@Serializable
data class ReplyPreview(
    val id: String,
    val name: String,
    val text: String,
    /** Whether the quoted message was one of yours; decides which side iMessage hangs it on. */
    val mine: Boolean? = null,
    /**
     * The picture the quoted message is, for a small preview in the quote: a photo's own file, or
     * a video's, which is drawn from its first frame. Null when the quote is words.
     */
    val thumbnail: String? = null,
    /** Whether [thumbnail] is a video, so the preview can carry a play mark. */
    val video: Boolean = false,
)

/** A photo or a video's file, for a quote of this message to show; null for anything else. */
fun Message.quoteThumbnail(): Pair<String, Boolean>? = when (val attachment = (this as? Message.AttachmentMessage)?.attachment) {
    is Attachment.Image -> attachment.uri.takeIf { it.isNotBlank() }?.let { it to false }
    is Attachment.Video -> attachment.uri.takeIf { it.isNotBlank() }?.let { it to true }
    else -> null
}

/** A quote of [message] as [name] wrote it, with its picture when it is one. */
fun replyPreviewOf(message: Message, name: String, text: String = message.preview()): ReplyPreview {
    val thumb = message.quoteThumbnail()
    return ReplyPreview(message.id, name, text, message.mine, thumbnail = thumb?.first, video = thumb?.second == true)
}
