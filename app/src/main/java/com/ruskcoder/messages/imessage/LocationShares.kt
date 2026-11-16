package com.ruskcoder.messages.imessage

import com.ruskcoder.messages.data.model.Contact
import com.ruskcoder.messages.data.repository.ContactsRepository
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import uniffi.imessage_core.FindMyFriend

/**
 * What the location bubbles need to know about the people sharing with this account.
 *
 * A thread can hold any number of these, and each one asking Apple for itself would be a request per
 * bubble per scroll. They share one answer instead, kept for a minute. A failure is kept just as
 * long, because it usually means Find My is not signed in, and only its own page can ask for a code.
 */
class LocationShares(
    private val service: IMessageService,
    private val contacts: ContactsRepository,
) {
    private val lock = Mutex()
    private var friends: List<FindMyFriend> = emptyList()
    private var addressBook: List<Contact>? = null
    private var fetchedAt = 0L

    /** The person's live share, or null if Find My has none for them or cannot say. */
    suspend fun friend(handle: String): FindMyFriend? = lock.withLock {
        val now = System.currentTimeMillis()
        if (now - fetchedAt >= MAX_AGE_MS) {
            fetchedAt = now
            runCatching { service.session().findMyRefresh(null) }
                .onSuccess { friends = it.friends }
        }
        val key = Handles.key(handle)
        friends.firstOrNull { friend -> friend.handles.any { Handles.key(it) == key } }
    }

    /** Whether this person has offered to share and is waiting to be accepted. */
    suspend fun hasInvite(handle: String): Boolean = invitedHandle(handle) != null

    /** Accept their offer, and make the next [friend] ask Apple again rather than answer from memory. */
    suspend fun accept(handle: String) {
        val invited = invitedHandle(handle) ?: return
        service.session().findMyAccept(invited)
        lock.withLock { fetchedAt = 0L }
    }

    /** The offer's own spelling of the handle, which may not be how the message spelled it. */
    private suspend fun invitedHandle(handle: String): String? {
        val key = Handles.key(handle)
        return runCatching { service.session().findMyInvites() }.getOrDefault(emptyList())
            .firstOrNull { Handles.key(it) == key }
    }

    /** Their name from the address book, or the handle itself with its scheme taken off. */
    suspend fun name(handle: String): String = lock.withLock {
        val book = addressBook
            ?: runCatching { contacts.loadContacts() }.getOrDefault(emptyList()).also { addressBook = it }
        contacts.contactForHandle(handle, book)?.name ?: handle.substringAfter(':')
    }

    private companion object {
        const val MAX_AGE_MS = 60_000L
    }
}
