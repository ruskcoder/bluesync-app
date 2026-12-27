package com.ruskcoder.messages.imessage

import com.ruskcoder.messages.data.model.GroupMember

/** A group's membership after a change, in both of the forms the app keeps it in. */
internal data class RosterChange(
    /** Everyone in it as Apple handles, us included — what goes on the wire and is sent to. */
    val participants: List<String>,
    /** Those of [participants] who were not in the group before. */
    val added: List<String>,
    /** The other people in it, each identified by their handle. */
    val members: List<GroupMember>,
)

/**
 * Works out a group's new membership from the people it should now have.
 *
 * Somebody already in the group keeps the exact handle Apple lists them under, since a respelling
 * would read as one person leaving and another joining. Somebody picked from the address book
 * arrives with a contact row id, and is given their handle as their id here: that is what every
 * later lookup of a member goes by.
 */
internal fun rosterChange(
    current: List<String>,
    sender: String,
    localKeys: Set<String>,
    wanted: List<GroupMember>,
): RosterChange {
    val mine = localKeys + Handles.key(sender)
    val currentByKey = current.associateBy { Handles.key(it) }

    val members = wanted.map { member ->
        val hasHandle = member.id.startsWith("mailto:") || member.id.startsWith("tel:")
        val address = if (hasHandle) member.id else Handles.address(member.phone ?: member.id)
        member.copy(id = currentByKey[Handles.key(address)] ?: address)
    }
        .filterNot { Handles.key(it.id) in mine }
        .distinctBy { Handles.key(it.id) }

    val wantedKeys = members.map { Handles.key(it.id) }.toSet()
    val kept = current.filter { handle -> Handles.key(handle).let { it in mine || it in wantedKeys } }
    val added = members.map { it.id }.filterNot { Handles.key(it) in currentByKey }
    val us = if (sender in kept) emptyList() else listOf(sender)
    return RosterChange(participants = kept + us + added, added = added, members = members)
}
