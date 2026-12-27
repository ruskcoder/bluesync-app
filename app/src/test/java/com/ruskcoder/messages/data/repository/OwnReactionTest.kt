package com.ruskcoder.messages.data.repository

import com.ruskcoder.messages.data.model.LOCAL_SENDER
import com.ruskcoder.messages.data.model.reactionFromEmoji
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class OwnReactionTest {

    private val me = "mailto:me@example.com"
    private val sam = "tel:+15551234567"
    private val like = reactionFromEmoji("👍")
    private val heart = reactionFromEmoji("❤️")

    @Test
    fun `tapping the same glyph twice adds it and takes it off again`() {
        val on = OwnReaction.toggled(me, emptyList(), "👍")
        assertEquals(mapOf(sam to heart, me to like), on.applyTo(mapOf(sam to heart)))

        val off = OwnReaction.toggled(me, listOf("👍"), "👍")
        assertNull(off.reaction)
        assertEquals(mapOf(sam to heart), off.applyTo(mapOf(sam to heart, me to like)))
    }

    @Test
    fun `a different glyph replaces ours, wherever it was filed`() {
        val next = OwnReaction.toggled(me, listOf("👍"), "❤️")
        assertEquals(mapOf(me to heart), next.applyTo(mapOf(me to like)))
        assertEquals(mapOf(me to heart), next.applyTo(mapOf(LOCAL_SENDER to like)))
    }

    @Test
    fun `a tapback replaced by a newer one is not let go of when the older is stored`() {
        val reactions = OwnReactions()
        val first = OwnReaction(me, like)
        val second = OwnReaction(me, null)
        reactions.show("m", first)
        reactions.show("m", second)
        reactions.markStored("m", first)
        reactions.forget("m", first)
        assertEquals(second, reactions["m"])
    }
}
