package com.ruskcoder.messages.imessage

import com.ruskcoder.messages.data.model.GroupMember
import org.junit.Assert.assertEquals
import org.junit.Test

class RosterChangeTest {

    private val me = "mailto:me@example.com"
    private val sam = "tel:+15551234567"
    private val alex = "mailto:alex@example.com"
    private val current = listOf(sam, me, alex)

    private fun member(id: String, phone: String? = null) = GroupMember(id, id, "", "", phone)

    @Test
    fun `a picked contact joins under their handle, not their contact id`() {
        val change = rosterChange(current, me, setOf(me), listOf(member(sam), member(alex), member("42", "kim@example.com")))
        assertEquals(current + "mailto:kim@example.com", change.participants)
        assertEquals(listOf("mailto:kim@example.com"), change.added)
        assertEquals(listOf(sam, alex, "mailto:kim@example.com"), change.members.map { it.id })
    }

    @Test
    fun `picking somebody already there changes nothing`() {
        val change = rosterChange(current, me, setOf(me), listOf(member(sam), member(alex), member("7", "(555) 123-4567")))
        assertEquals(current, change.participants)
        assertEquals(emptyList<String>(), change.added)
    }

    @Test
    fun `removing somebody leaves everyone else as Apple spells them`() {
        val change = rosterChange(current, me, setOf(me), listOf(member("tel:5551234567")))
        assertEquals(listOf(sam, me), change.participants)
        assertEquals(listOf(sam), change.members.map { it.id })
    }
}
