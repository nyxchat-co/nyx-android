package com.nyx.nyxchat.domain.gcall

import com.nyx.nyxchat.domain.call.GenericRing
import com.nyx.nyxchat.domain.gcall.GroupRingMerge.Outcome
import com.nyx.nyxchat.domain.gcall.GroupRingMerge.StartStep
import org.junit.Assert.assertEquals
import org.junit.Test

/** The merge table of `docs/protocols/group-calls.md`, "Ring wake". */
class GroupRingMergeTest {
    private fun call(status: GroupCallStatus = GroupCallStatus.LIVE, own: Boolean = false, group: String = "g") = GroupCall("c", group, "starter", GroupCallMedia.AUDIO, status, null, 0, 0, null, ownStart = own, joinedAtMs = null)

    @Test
    fun `a start is announced with no generic ring about, waits for its own ring beside one or after one, and is left alone once that came`() {
        GenericRing.entries.forEach {
            assertEquals(it.name, if (it == GenericRing.NONE) StartStep.ANNOUNCE else StartStep.WAIT, GroupRingMerge.onStart(taken = false, it))
            assertEquals(it.name, StartStep.LEAVE, GroupRingMerge.onStart(taken = true, it))
        }
    }

    @Test
    fun `a start whose ring did not come rings only for an answer or when it is no call of that generic ring`() {
        class Row(val generic: GenericRing, val step: StartStep, val ofLaterCall: StartStep = step, val neverWakes: StartStep = StartStep.NOTICE)
        listOf(
            Row(GenericRing.NONE, StartStep.ANNOUNCE, neverWakes = StartStep.ANNOUNCE),
            Row(GenericRing.WAITING, StartStep.NOTICE),
            Row(GenericRing.UNLOCKING, StartStep.NOTICE),
            Row(GenericRing.ANSWERED, StartStep.RING_AFTER_ANSWER, ofLaterCall = StartStep.NOTICE),
            Row(GenericRing.ASKED, StartStep.RING_AFTER_ANSWER, ofLaterCall = StartStep.NOTICE),
            Row(GenericRing.TAKEN, StartStep.NOTICE),
            Row(GenericRing.CONSENTED, StartStep.RING_AFTER_ANSWER, ofLaterCall = StartStep.ANNOUNCE),
            Row(GenericRing.MISSED, StartStep.NOTICE, ofLaterCall = StartStep.ANNOUNCE),
            Row(GenericRing.OVER, StartStep.NOTICE, ofLaterCall = StartStep.ANNOUNCE),
        ).also { rows -> assertEquals(GenericRing.entries.toSet(), rows.map { it.generic }.toSet()) }.forEach { row ->
            assertEquals(row.generic.name, row.step, GroupRingMerge.afterWait(row.generic, ofLaterCall = false, wakes = true))
            assertEquals("${row.generic}, a later call", row.ofLaterCall, GroupRingMerge.afterWait(row.generic, ofLaterCall = true, wakes = true))
            assertEquals("${row.generic}, muted, hidden or large", row.neverWakes, GroupRingMerge.afterWait(row.generic, ofLaterCall = false, wakes = false))
        }
    }

    private class Row(
        val case: String,
        val outcome: Outcome,
        val call: GroupCall?,
        val generic: GenericRing = GenericRing.WAITING,
        val ringer: String = "starter",
        val settled: Boolean = false,
        val rang: Boolean = false,
        val busy: Boolean = false,
        val finishing: Boolean = false,
        val ending: Boolean = false,
        val askedMs: Long = 0,
        val ageMs: Long = 45_000,
        val waitOver: Boolean = false,
    )

    @Test
    fun `a claimed generic ring is joined or rung for a fresh call of the ringing member, and ends otherwise`() {
        listOf(
            Row("not answered", Outcome.RING, call()),
            Row("answered", Outcome.JOIN, call(), GenericRing.ANSWERED),
            Row("answered, and the PIN took long", Outcome.JOIN, call(), GenericRing.ANSWERED, ageMs = 60_000),
            Row("the PIN is still asked for", Outcome.WAIT, call(), GenericRing.UNLOCKING),
            Row("the address is still asked about", Outcome.WAIT, call(), GenericRing.ASKED, askedMs = 44_999, ageMs = 60_000, waitOver = true),
            Row("nobody answers about the address", Outcome.OVER, call(), GenericRing.ASKED, askedMs = 45_000),
            Row("the address is still asked about, beside another call", Outcome.NOTICE, call(), GenericRing.ASKED, busy = true),
            Row("start not read", Outcome.WAIT, null),
            Row("start not read, wait over", Outcome.OVER, null, waitOver = true),
            Row("start not read, the PIN is still asked for", Outcome.WAIT, null, GenericRing.UNLOCKING, waitOver = true),
            Row("ended", Outcome.OVER, call(GroupCallStatus.ENDED)),
            Row("rung by a member who did not start it", Outcome.OVER, call(), ringer = "another"),
            Row("a call of another group", Outcome.OVER, call(group = "other")),
            Row("started on another device of ours", Outcome.SILENT, call(own = true)),
            Row("joined or declined here", Outcome.SILENT, call(), GenericRing.ANSWERED, settled = true),
            Row("declined", Outcome.SILENT, null, GenericRing.OVER),
            Row("rings here from its start", Outcome.SILENT, call(), rang = true),
            Row("rings here from its start, and the generic ring was answered", Outcome.JOIN, call(), GenericRing.ANSWERED, rang = true),
            Row("ran out", Outcome.MISSED, call(), GenericRing.MISSED),
            Row("ran out beside its own ring", Outcome.SILENT, call(), GenericRing.MISSED, rang = true),
            Row("an offer took the ring", Outcome.NOTICE, null, GenericRing.TAKEN),
            Row("answered, and the ring is gone", Outcome.PEEK, call(), GenericRing.CONSENTED, ageMs = 90_000),
            Row("answered, the ring is gone, start not read", Outcome.WAIT, null, GenericRing.CONSENTED),
            Row("another call is on", Outcome.NOTICE, call(), GenericRing.ANSWERED, busy = true),
            Row("another call is almost over", Outcome.WAIT, call(), GenericRing.ANSWERED, finishing = true),
            Row("another call is almost over, wait over", Outcome.NOTICE, call(), GenericRing.ANSWERED, finishing = true, waitOver = true),
            Row("said to be over, its room not asked yet", Outcome.WAIT, call(), GenericRing.ANSWERED, ending = true),
            Row("said to be over, its room not asked yet, wait over", Outcome.JOIN, call(), GenericRing.ANSWERED, ending = true, waitOver = true),
            Row("too old", Outcome.NOTICE, call(), ageMs = 45_001),
        ).forEach { row ->
            val facts = with(row) { GroupRingMerge.Facts(generic, call, "g", call?.starterDid, ringer, settled, rang, busy, finishing, ending, askedMs, ageMs, waitOver) }

            assertEquals(row.case, row.outcome, GroupRingMerge.outcome(facts))
        }
    }

    @Test
    fun `an answer whose ring is gone joins only a room seen with someone in it, from the open app`() {
        assertEquals(Outcome.JOIN, GroupRingMerge.onPeek(1, inForeground = true))
        assertEquals(Outcome.RING, GroupRingMerge.onPeek(1, inForeground = false))
        assertEquals(Outcome.RING, GroupRingMerge.onPeek(null, inForeground = true))
        assertEquals(Outcome.NOTICE, GroupRingMerge.onPeek(0, inForeground = true))
    }
}
