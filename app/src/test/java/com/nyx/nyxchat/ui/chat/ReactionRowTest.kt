package com.nyx.nyxchat.ui.chat

import org.junit.Assert.assertEquals
import org.junit.Test

/** Which chips a bubble's reaction row draws, and what goes into "+N". */
class ReactionRowTest {

    private val emoji = listOf("👍", "❤️", "😂", "🙏", "🔥", "😮")

    private fun chips(vararg counts: Int, own: Int? = null) = counts.mapIndexed { index, count -> ReactionChipUi(emoji[index], count, own = index == own) }

    private data class Case(val name: String, val chips: List<ReactionChipUi>, val room: Float, val shown: List<String>, val hidden: Int)

    @Test
    fun `should pick the chips of a row by the rule`() {
        val wide = 320f
        val cases = listOf(
            Case("one chip", chips(1), wide, listOf("👍"), 0),
            Case("three chips fit", chips(3, 2, 1), wide, listOf("👍", "❤️", "😂"), 0),
            Case("four chips hide one", chips(4, 3, 2, 1), wide, listOf("👍", "❤️", "😂"), 1),
            Case("six chips hide three", chips(6, 5, 4, 3, 2, 1), wide, listOf("👍", "❤️", "😂"), 3),
            Case("own outside the top takes the third place", chips(4, 3, 2, 1, own = 3), wide, listOf("👍", "❤️", "🙏"), 1),
            Case("own inside the top stays", chips(4, 3, 2, 1, own = 1), wide, listOf("👍", "❤️", "😂"), 1),
            Case("a narrow room moves chips into the +N", chips(1, 1, 1, 1), 100f, listOf("👍", "❤️"), 2),
            Case("a narrower room leaves one chip", chips(1, 1, 1, 1), 60f, listOf("👍"), 3),
            Case("own survives the narrowest room", chips(1, 1, 1, 1, own = 3), 10f, listOf("🙏"), 3),
        )

        cases.forEach { case ->
            val row = reactionRowOf(case.chips, case.room)
            assertEquals(case.name, case.shown, row.shown.map { it.emoji })
            assertEquals(case.name, case.hidden, row.hidden)
        }
    }

    @Test
    fun `should order the strip by count and then by the first use`() {
        val reactions = listOf(
            com.nyx.nyxchat.domain.model.MessageReaction("m", "a", "🙏", 5),
            com.nyx.nyxchat.domain.model.MessageReaction("m", "b", "❤️", 2),
            com.nyx.nyxchat.domain.model.MessageReaction("m", "c", "👍", 9),
            com.nyx.nyxchat.domain.model.MessageReaction("m", "d", "👍", 10),
        )

        val chips = reactionStripsOf(reactions, ownDid = null).getValue("m").chips

        assertEquals(listOf("👍", "❤️", "🙏"), chips.map { it.emoji })
    }

    @Test
    fun `should widen the estimate by the digits of the count`() {
        assertEquals(27f, reactionChipWidth(ReactionChipUi("👍", 1, own = false)), 0f)
        assertEquals(38f, reactionChipWidth(ReactionChipUi("👍", 4, own = false)), 0f)
        assertEquals(45f, reactionChipWidth(ReactionChipUi("👍", 12, own = false)), 0f)
        assertEquals(26f, reactionOverflowWidth(3), 0f)
    }
}
