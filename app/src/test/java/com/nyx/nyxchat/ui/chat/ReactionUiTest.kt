package com.nyx.nyxchat.ui.chat

import com.nyx.nyxchat.domain.model.MessageReaction
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The strip under a bubble and the list the who-reacted sheet shows. */
class ReactionUiTest {

    private val up = "👍"
    private val heart = "❤️"
    private val pray = "🙏"

    private fun reaction(message: String, who: String, emoji: String, at: Long) = MessageReaction(message, who, emoji, at)

    @Test
    fun `should count the people behind each emoji, the most held first`() {
        val strips = reactionStripsOf(
            listOf(
                reaction("m", "a", heart, 1),
                reaction("m", "b", up, 2),
                reaction("m", "c", up, 3),
            ),
            ownDid = null,
        )

        assertEquals(listOf(up to 2, heart to 1), strips.getValue("m").chips.map { it.emoji to it.count })
    }

    @Test
    fun `should order equal counts by the first use`() {
        val strips = reactionStripsOf(listOf(reaction("m", "a", pray, 5), reaction("m", "b", heart, 2), reaction("m", "c", up, 9)), ownDid = null)

        assertEquals(listOf(heart, pray, up), strips.getValue("m").chips.map { it.emoji })
    }

    @Test
    fun `should mark the chip we hold and name it as our emoji`() {
        val strips = reactionStripsOf(listOf(reaction("m", "a", up, 1), reaction("m", "me", heart, 2)), ownDid = "me")

        val strip = strips.getValue("m")
        assertEquals(heart, strip.ownEmoji)
        assertTrue(strip.chips.single { it.emoji == heart }.own)
        assertFalse(strip.chips.single { it.emoji == up }.own)
    }

    @Test
    fun `should mark nothing as ours while our own DID is unknown`() {
        val strip = reactionStripsOf(listOf(reaction("m", "me", up, 1)), ownDid = null).getValue("m")

        assertNull(strip.ownEmoji)
    }

    @Test
    fun `should keep each message's reactions apart and give a message with none no strip`() {
        val strips = reactionStripsOf(listOf(reaction("m1", "a", up, 1), reaction("m2", "a", heart, 1)), ownDid = null)

        assertEquals(setOf("m1", "m2"), strips.keys)
        assertEquals(up, strips.getValue("m1").chips.single().emoji)
        assertTrue(reactionStripsOf(emptyList(), "me").isEmpty())
    }

    @Test
    fun `should list who reacted to one message in the order they did`() {
        val all = listOf(reaction("m", "b", heart, 5), reaction("other", "x", up, 1), reaction("m", "a", up, 2))

        assertEquals(listOf("a", "b"), reactorsOf(all, "m").map { it.reactorDid })
    }
}
