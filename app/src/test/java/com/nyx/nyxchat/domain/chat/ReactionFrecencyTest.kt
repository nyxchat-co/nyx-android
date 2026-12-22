package com.nyx.nyxchat.domain.chat

import org.junit.Assert.assertEquals
import org.junit.Test

class ReactionFrecencyTest {

    private val day = 24L * 60 * 60 * 1000
    private val now = 100 * day
    private val defaults = ReactionRules.QUICK_EMOJI

    private fun use(emoji: String, score: Double, daysAgo: Long) = EmojiUse(emoji, score, now - daysAgo * day)

    @Test
    fun `bar slots rank by decayed use and fill from the defaults without duplicates`() {
        val cases = listOf(
            "no history" to (emptyList<EmojiUse>() to defaults),
            "one use goes first, defaults follow without it" to
                (listOf(use("🔥", 1.0, 0)) to listOf("🔥", "👍", "❤️", "😂", "😮", "😢")),
            "a default in the history is not repeated" to
                (listOf(use("🙏", 3.0, 0)) to listOf("🙏", "👍", "❤️", "😂", "😮", "😢")),
            "an old heavy use loses to a fresh lighter one" to
                (listOf(use("🔥", 8.0, 56), use("🎉", 3.0, 0)) to listOf("🎉", "🔥", "👍", "❤️", "😂", "😮")),
            "equal scores: the more recent first" to
                (listOf(use("🔥", 2.0, 5), use("🎉", 2.0, 1)) to listOf("🎉", "🔥", "👍", "❤️", "😂", "😮")),
            "more than six: the six best" to
                (
                    listOf("a1", "a2", "a3", "a4", "a5", "a6", "a7").mapIndexed { i, e -> use(e, (10 - i).toDouble(), 0) } to
                        listOf("a1", "a2", "a3", "a4", "a5", "a6")
                    ),
        )
        for ((name, case) in cases) {
            assertEquals(name, case.second, ReactionFrecency.slots(case.first, now, defaults))
        }
    }

    @Test
    fun `recording adds one to the decayed count, and the list stays within the cap`() {
        val once = ReactionFrecency.record(emptyList(), "🔥", now - 14 * day)
        val twice = ReactionFrecency.record(once, "🔥", now)
        assertEquals(1.5, twice.single().score, 1e-9)

        var uses = emptyList<EmojiUse>()
        for (i in 0 until 60) uses = ReactionFrecency.record(uses, "e$i", now + i)
        assertEquals(ReactionFrecency.MAX_ENTRIES, uses.size)
        assertEquals(false, uses.any { it.emoji == "e0" })
    }
}
