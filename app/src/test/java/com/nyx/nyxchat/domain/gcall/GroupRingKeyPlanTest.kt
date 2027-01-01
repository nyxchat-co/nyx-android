package com.nyx.nyxchat.domain.gcall

import org.junit.Assert.assertEquals
import org.junit.Test

/** Who is owed our ring key in a group, and when a new one is made (`docs/protocols/group-calls.md`, "Ring wake"). */
class GroupRingKeyPlanTest {

    private companion object {
        const val HOUR = 5 * 60 * 60 * 1000L
        const val NOW = HOUR + 1_000
        const val A_DAY_ON = HOUR + 24 * 60 * 60 * 1000L
    }

    private data class Case(
        val name: String,
        val ownN: Long,
        val sent: Map<String, Long?>,
        val recipients: List<String>,
        val members: Int,
        val n: Long,
        val renewed: Boolean,
        val delete: List<String>,
        val queue: List<String>,
        val held: Boolean = true,
        val moved: Set<String> = emptySet(),
        val raise: Boolean = false,
    )

    @Test
    fun `the key goes to whoever has not been sent it, and is made anew when one that holds it is gone`() {
        val seven = ('a'..'g').map { it.toString() }
        val cases = listOf(
            Case("the first key here is numbered above any raised one of before", 0, emptyMap(), listOf("a", "b"), 3, A_DAY_ON + 1, true, emptyList(), listOf("a", "b"), held = false),
            Case("a key that was withdrawn is followed by a higher one", HOUR + 7, mapOf("a" to HOUR + 7), listOf("a"), 2, HOUR + 8, true, emptyList(), listOf("a"), held = false),
            Case("a newcomer is sent the same key, nobody else", 5, mapOf("a" to 5, "b" to 5), listOf("a", "b", "c"), 4, 5, false, emptyList(), listOf("c")),
            Case("a peer with a new session is sent it again", 5, mapOf("a" to 5, "b" to null), listOf("a", "b"), 3, 5, false, emptyList(), listOf("b")),
            Case("a leaver that was sent the key makes a new one for the rest", 5, mapOf("a" to 5, "b" to 5, "c" to 5), listOf("a", "b"), 3, HOUR, true, listOf("c"), listOf("a", "b")),
            Case("a new key is above the old one whatever the clock says", NOW * 2, mapOf("a" to NOW * 2, "c" to NOW * 2), listOf("a"), 2, NOW * 2 + 1, true, listOf("c"), listOf("a")),
            Case("a leaver that was never sent it only loses its row", 5, mapOf("a" to 5, "c" to null), listOf("a"), 2, 5, false, listOf("c"), emptyList()),
            Case("a member that moved to another DID is sent the same key there", 5, mapOf("a" to 5, "b" to 5), listOf("a", "c"), 3, 5, false, listOf("b"), listOf("c"), moved = setOf("b")),
            Case("a group of nine makes no key", 0, emptyMap(), seven + "h", 9, 0, false, emptyList(), emptyList(), held = false),
            Case("a leaver of a group that is still of nine waits", 5, mapOf("i" to 5), seven + "h", 9, 5, false, emptyList(), emptyList()),
            Case("back at eight the leaver makes a new key for everyone", 5, mapOf("i" to 5), seven, 8, HOUR, true, listOf("i"), seven),
            Case("a refused frame is owed again", 5, mapOf("a" to 5, "b" to 0), listOf("a", "b"), 3, 5, false, emptyList(), listOf("b")),
            Case("a raise keeps the key, goes a day past the hour and is owed to all", 5, mapOf("a" to 5, "b" to 5), listOf("a", "b"), 3, A_DAY_ON, false, emptyList(), listOf("a", "b"), raise = true),
            Case("a raise of a number past that day is one above it", A_DAY_ON, mapOf("a" to A_DAY_ON), listOf("a"), 2, A_DAY_ON + 1, false, emptyList(), listOf("a"), raise = true),
            Case("a new key made where a raise is due is a day past the hour too", 5, mapOf("a" to 5, "c" to 5), listOf("a"), 2, A_DAY_ON, true, listOf("c"), listOf("a"), raise = true),
        )
        for (case in cases) {
            val plan = GroupRingKeyPlan.of(case.held, case.ownN, case.sent, case.recipients, case.moved, case.members, NOW, case.raise) { ByteArray(32) }
            assertEquals(case.name, case, case.copy(n = plan.n, renewed = plan.renewed != null, delete = plan.delete, queue = plan.queue))
        }
    }
}
