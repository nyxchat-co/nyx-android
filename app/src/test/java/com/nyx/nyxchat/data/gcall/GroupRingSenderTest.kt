package com.nyx.nyxchat.data.gcall

import com.nyx.nyxchat.utils.Base64Url
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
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
            ringKeyOf = { group, did -> KEY.takeIf { group == GROUP && (keyed == null || did in keyed) } },
            ring = { _, _, from, to, token, ttlS ->
                assertEquals("rung from the DID the start went from", ourDid, from)
                assertEquals("the token of the DID's own ring key", Base64Url.encode(GroupRingToken.of(KEY, to)), Base64Url.encode(token))
                rung += to to ttlS
                true
            },
            scope = TestScope(UnconfinedTestDispatcher()),
            clock = { NOW },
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

    @Test
    fun `the ring token of a member matches the vector iOS checks`() {
        val token = GroupRingToken.of(ByteArray(32) { it.toByte() }, "did:peer:2.EzMemberGroupDid")
        val verifier = java.security.MessageDigest.getInstance("SHA-256").digest("navia/call-verifier/1".toByteArray() + token)

        assertEquals("1xM_C_XqsiFMQC7YqobxFeIkcZb03Fg2e-a9n9Aa94I", Base64Url.encode(token))
        assertEquals("5zAzu7QKmPge68bE91nXW0zmdCPNBJt3Ezpa164gEgw", Base64Url.encode(verifier))
    }
}
