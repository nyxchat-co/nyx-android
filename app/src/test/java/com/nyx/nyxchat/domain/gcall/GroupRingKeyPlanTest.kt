package com.nyx.nyxchat.domain.gcall

import org.junit.Assert.assertEquals
import org.junit.Test

/** Who is owed our ring key in a group, and when a new one is made (`docs/protocols/group-calls.md`, "Ring wake"). */
class GroupRingKeyPlanTest {

    private companion object {
        const val NOW = 1_000L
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
    )

    @Test
    fun `the key goes to whoever has not been sent it, and is made anew when one that holds it is gone`() {
        val seven = ('a'..'g').map { it.toString() }
        val cases = listOf(
            Case("the first reconcile makes a key for every recipient", 0, emptyMap(), listOf("a", "b"), 3, NOW, true, emptyList(), listOf("a", "b"), held = false),
            Case("a key that was withdrawn is followed by a higher one", 5_000, mapOf("a" to 5_000), listOf("a"), 2, 5_001, true, emptyList(), listOf("a"), held = false),
            Case("a newcomer is sent the same key, nobody else", 5, mapOf("a" to 5, "b" to 5), listOf("a", "b", "c"), 4, 5, false, emptyList(), listOf("c")),
            Case("a peer with a new session is sent it again", 5, mapOf("a" to 5, "b" to null), listOf("a", "b"), 3, 5, false, emptyList(), listOf("b")),
            Case("a leaver that was sent the key makes a new one for the rest", 5, mapOf("a" to 5, "b" to 5, "c" to 5), listOf("a", "b"), 3, NOW, true, listOf("c"), listOf("a", "b")),
            Case("a new key is above the old one whatever the clock says", 5_000, mapOf("a" to 5_000, "c" to 5_000), listOf("a"), 2, 5_001, true, listOf("c"), listOf("a")),
            Case("a leaver that was never sent it only loses its row", 5, mapOf("a" to 5, "c" to null), listOf("a"), 2, 5, false, listOf("c"), emptyList()),
            Case("a group of nine is sent nothing", 5, emptyMap(), seven + "h", 9, 5, false, emptyList(), emptyList()),
            Case("back at eight everyone is sent it", 5, emptyMap(), seven, 8, 5, false, emptyList(), seven),
        )
        for (case in cases) {
            val plan = GroupRingKeyPlan.of(case.held, case.ownN, case.sent, case.recipients, case.members, NOW) { ByteArray(32) }
            assertEquals(case.name, case, case.copy(n = plan.n, renewed = plan.renewed != null, delete = plan.delete, queue = plan.queue))
        }
    }
}
