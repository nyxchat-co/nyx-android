package com.nyx.nyxchat.data.gcall

import com.nyx.nyxchat.utils.Base64Url
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import org.junit.Assert.assertEquals
import org.junit.Test

/** Which members a group call we started rings (`docs/protocols/group-calls.md`, "Ring wake"). */
@OptIn(ExperimentalCoroutinesApi::class)
class GroupRingSenderTest {

    private companion object {
        const val GROUP = "group-1"
        const val CALL = "6f1c2b3a-0d4e-4f5a-8b6c-7d8e9f0a1b2c"
        const val OURS = "did:peer:2.EzOurGroupDid"
        const val OUR_LAPTOP = "did:peer:2.EzOurLaptop"
        const val NOW = 1_800_000_000_000L
        val KEY = ByteArray(32) { 7 }
    }

    /** Who was rung, with the ring's ttl_s, for starts of [ageMs] to each of [recipients]. */
    private fun rung(members: Int, recipients: List<String>, ageMs: Long = 0, live: Boolean = true, ourDid: String = OURS, keyed: Set<String>? = null): List<Pair<String, Long>> {
        val rung = mutableListOf<Pair<String, Long>>()
        val sender = GroupRingSender(
            memberCount = { members },
            rootOf = { if (it == OUR_LAPTOP) OURS else it },
            isLive = { live },
            laterLive = { _, _, _ -> false },
            ringKeyOf = { group, did -> KEY.takeIf { group == GROUP && (keyed == null || did in keyed) } },
            ring = { ring, ttlS ->
                assertEquals("rung from the DID the start went from", ourDid, ring.ourRoot)
                assertEquals("the token of the DID's own ring key", Base64Url.encode(GroupRingToken.of(KEY, ring.to)), Base64Url.encode(ring.token))
                rung += ring.to to ttlS
                true
            },
            cancel = { _, _ -> },
            scope = TestScope(UnconfinedTestDispatcher()),
            clock = { NOW },
            spreadMs = { 0 },
        )
        recipients.forEach { sender.started(GROUP, CALL, ourDid, it, NOW - ageMs) }
        return rung
    }

    @Test
    fun `each member's start rings that member once for what is left of 45 s, never our own device, a group over 8, an ended call or an unkeyed DID`() {
        val members = (1..7).map { "did:peer:2.EzMember$it" }
        data class Case(val name: String, val members: Int, val recipients: List<String>, val ageMs: Long, val rung: List<Pair<String, Long>>, val live: Boolean = true, val ourDid: String = OURS, val keyed: Set<String>? = null)
        val cases = listOf(
            Case("a group of 8 rings every member for 45 s", 8, members, 0, members.map { it to 45L }),
            Case("our own linked device is never rung", 3, listOf(members[0], OUR_LAPTOP), 0, listOf(members[0] to 45L)),
            Case("a start from our laptop's view: roots are compared", 3, listOf(OURS), 0, emptyList(), ourDid = OUR_LAPTOP),
            Case("a group of 9 rings nobody", 9, members, 0, emptyList()),
            Case("a start 30.5 s old rings for the 14 s left", 2, members.take(1), 30_500, listOf(members[0] to 14L)),
            Case("a start with less than a second left rings nobody", 2, members.take(1), 44_001, emptyList()),
            Case("an older start rings nobody", 2, members.take(1), 45_001, emptyList()),
            Case("a call that ended here rings nobody", 2, members.take(1), 0, emptyList(), live = false),
            Case("a member that handed us no ring key is not rung", 3, members.take(2), 0, listOf(members[1] to 45L), keyed = setOf(members[1])),
        )
        for (case in cases) assertEquals(case.name, case.rung, rung(case.members, case.recipients, case.ageMs, case.live, case.ourDid, case.keyed))
    }

    /** What leaves for two members, with the second of the call each left in, when the call ends at [endsAt] ms. */
    private fun sentWhenItEndsAt(endsAt: Long, ringTakes: Long = 0, laterAt: Long? = null): List<String> {
        val scope = TestScope()
        val out = mutableListOf<String>()
        fun left(what: String, to: String) {
            out += "$what $to ${scope.testScheduler.currentTime / 1_000}"
        }
        val waits = ArrayDeque(listOf(1_000L, 3_000L, 0L, 2_000L))
        val sender = GroupRingSender(
            memberCount = { 3 },
            rootOf = { it },
            isLive = { true },
            laterLive = { group, call, since -> laterAt != null && group == GROUP && call == CALL && NOW + laterAt >= since },
            ringKeyOf = { _, _ -> KEY },
            ring = { ring, ttlS ->
                delay(ringTakes)
                left("ring for $ttlS s", ring.to)
                true
            },
            cancel = { ring, wanted -> if (wanted()) left("cancel", ring.to) },
            scope = scope,
            clock = { NOW + scope.testScheduler.currentTime },
            spreadMs = { waits.removeFirst() },
        )
        listOf("a", "b").forEach { sender.started(GROUP, CALL, OURS, it, NOW) }
        scope.advanceTimeBy(endsAt)
        sender.ended(CALL)
        scope.advanceTimeBy(60_000)
        return out
    }

    @Test
    fun `rings leave apart, stop leaving when the call ends, and those that left are cancelled while they last`() {
        val both = listOf("ring for 44 s a 1", "ring for 42 s b 3")
        assertEquals("ended before the first left", emptyList<String>(), sentWhenItEndsAt(500))
        assertEquals("ended between the two", listOf("ring for 44 s a 1", "cancel a 2"), sentWhenItEndsAt(2_500))
        assertEquals("ended after both", both + listOf("cancel a 10", "cancel b 12"), sentWhenItEndsAt(10_000))
        assertEquals("ended, and a later call of the group is live", both, sentWhenItEndsAt(10_000, laterAt = 5_000))
        assertEquals("ended, and only an older call of the group is live", both + listOf("cancel a 10", "cancel b 12"), sentWhenItEndsAt(10_000, laterAt = -1))
        assertEquals("ended when no ring lasts any more", both, sentWhenItEndsAt(45_001))
        assertEquals("ended while the first was on its way", listOf("ring for 44 s a 3", "cancel a 3"), sentWhenItEndsAt(1_500, ringTakes = 2_000))
    }

    @Test
    fun `the wait for the cancels lasts until the one of a ring still on its way is done`() {
        val scope = TestScope()
        val cancelled = mutableListOf<Long>()
        val sender = GroupRingSender(
            memberCount = { 2 },
            rootOf = { it },
            isLive = { true },
            laterLive = { _, _, _ -> false },
            ringKeyOf = { _, _ -> KEY },
            ring = { _, _ ->
                delay(2_000)
                true
            },
            cancel = { _, _ ->
                delay(1_000)
                cancelled += scope.testScheduler.currentTime
            },
            scope = scope,
            clock = { NOW + scope.testScheduler.currentTime },
            spreadMs = { 0 },
        )
        sender.started(GROUP, CALL, OURS, "a", NOW)
        scope.advanceTimeBy(500)
        sender.ended(CALL)

        var waitedUntil = 0L
        scope.launch {
            sender.awaitCancels(CALL)
            waitedUntil = scope.testScheduler.currentTime
        }
        scope.advanceTimeBy(10_000)

        assertEquals(listOf(3_000L), cancelled)
        assertEquals(3_000L, waitedUntil)
    }
}
