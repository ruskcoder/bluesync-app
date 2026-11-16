package com.ruskcoder.messages.data.repository

import com.ruskcoder.messages.data.model.ChatRecord
import com.ruskcoder.messages.imessage.Handles

/**
 * The group conversation a call with [wanted] (handle keys, see [Handles.key]) is.
 *
 * The two lists rarely agree exactly: the call can list your own handle where the roster does not
 * (or the other way round), and someone may have joined or left one but not the other. So a roster
 * one handle off still counts, as long as at least two people are shared — no more, or two groups
 * that share most of their people would be mistaken for each other. An exact roster wins; ties go
 * to the most recent chat.
 *
 * Shared by everything that has to find a call's conversation — naming it while it rings, filing it
 * when it ends, opening its thread from the call screen — so the three can't disagree about which
 * conversation a call belongs to.
 */
fun groupForCall(wanted: Set<String>, chats: List<ChatRecord>): ChatRecord? =
    chats.asSequence()
        .filter { it.group }
        .map { chat -> chat to chat.members.map { m -> Handles.key(m.id) }.toSet() }
        .filter { (_, roster) ->
            val shared = (roster intersect wanted).size
            shared >= 2 && (wanted - roster).size + (roster - wanted).size <= 1
        }
        .minWithOrNull(
            compareBy<Pair<ChatRecord, Set<String>>> { (_, roster) -> (wanted - roster).size + (roster - wanted).size }
                .thenByDescending { (chat, _) -> chat.updatedAt },
        )
        ?.first

/** The conversation a call with [handles] belongs to: the one-to-one for one person, else the group. */
fun conversationForCall(handles: Collection<String>, chats: List<ChatRecord>): ChatRecord? {
    val wanted = handles.map(Handles::key).toSet()
    return when {
        wanted.isEmpty() -> null
        wanted.size == 1 -> chats.firstOrNull { !it.group && Handles.key(it.id) in wanted }
        else -> groupForCall(wanted, chats)
    }
}
