package com.ruskcoder.messages.data.repository

import com.ruskcoder.messages.data.db.MessageEntity
import com.ruskcoder.messages.data.db.decodeReactions
import com.ruskcoder.messages.data.db.toJsonOrNull
import com.ruskcoder.messages.data.model.LOCAL_SENDER
import com.ruskcoder.messages.data.model.Reactions
import com.ruskcoder.messages.data.model.StoredReaction
import com.ruskcoder.messages.data.model.display
import com.ruskcoder.messages.data.model.reactionFromEmoji
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update

/** Our own tapback on a message as it should now stand; a null [reaction] is one taken off. */
data class OwnReaction(
    val sender: String,
    val reaction: StoredReaction?,
    /** Whether the database has it, so the stored row can take over from this. */
    val stored: Boolean = false,
) {
    /** The message's reactions with ours made to match. Everyone else's are left as they are. */
    fun applyTo(existing: Reactions): Reactions {
        // Both names a reaction of ours can be under: one placed before the conversation was
        // matched up with Apple is under [LOCAL_SENDER].
        val others = existing - setOf(LOCAL_SENDER, sender).let { if (reaction == null) it else it - sender }
        return if (reaction == null) others else others + (sender to reaction)
    }

    companion object {
        /** What tapping [emoji] comes to, given the glyphs of ours already there. */
        fun toggled(sender: String, current: Collection<String>, emoji: String): OwnReaction {
            val picked = reactionFromEmoji(emoji)
            return OwnReaction(sender, picked.takeIf { it.display() !in current })
        }
    }
}

/**
 * Tapbacks of ours that are drawn before they are stored.
 *
 * Writing one waits its turn behind whatever else is being filed, and the conversation is then
 * queried and mapped again, so a bubble drawn only from the database answers a tap late. These are
 * laid over the stored rows until the rows say the same thing.
 */
internal class OwnReactions {
    private val _pending = MutableStateFlow<Map<String, OwnReaction>>(emptyMap())
    val pending: StateFlow<Map<String, OwnReaction>> = _pending

    operator fun get(messageId: String): OwnReaction? = _pending.value[messageId]

    fun show(messageId: String, reaction: OwnReaction) = _pending.update { it + (messageId to reaction) }

    /** Marks [reaction] as written, unless another tap has replaced it since. */
    fun markStored(messageId: String, reaction: OwnReaction) = _pending.update {
        if (it[messageId] === reaction) it + (messageId to reaction.copy(stored = true)) else it
    }

    fun forget(messageId: String, reaction: OwnReaction) = _pending.update {
        if (it[messageId] === reaction) it - messageId else it
    }

    /** [rows] with [pending] laid over them, letting go of any the rows have caught up with. */
    fun over(rows: List<MessageEntity>, pending: Map<String, OwnReaction>): List<MessageEntity> {
        if (pending.isEmpty()) return rows
        return rows.map { row ->
            val ours = pending[row.id] ?: return@map row
            val before = decodeReactions(row.reactions)
            val after = ours.applyTo(before)
            if (after != before) return@map row.copy(reactions = after.toJsonOrNull())
            if (ours.stored) forget(row.id, ours)
            row
        }
    }
}
