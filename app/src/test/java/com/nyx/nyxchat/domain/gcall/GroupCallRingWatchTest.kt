package com.nyx.nyxchat.domain.gcall

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** What stops the ring of a group call: the room found empty, never a push. */
class GroupCallRingWatchTest {
    private val started = 1_000_000L
    private val call = GroupCall("c", "g", "did:peer:2.s", GroupCallMedia.AUDIO, GroupCallStatus.LIVE, ByteArray(32), started, started, null, ownStart = false, joinedAtMs = null)

    /** [answers] are the peeks in turn, the last one repeated; [period] is every wait the watch draws. */
    private class Row(val case: String, val answers: List<GroupCallPeek>, val stops: Boolean, val peekedAt: List<Long>, val period: Long = RING_PEEK_MIN_MS)

    @Test
    fun `a ring stops on an empty answer, goes on for a count or an unknown answer, and waits as long as the server asked`() {
        val notFound = GroupCallPeek(null, notFound = true)
        listOf(
            Row("empty at once", listOf(GroupCallPeek(0)), stops = true, peekedAt = listOf(4_000)),
            Row("someone in the room until the cap", listOf(GroupCallPeek(2)), stops = false, peekedAt = (1..11).map { it * 4_000L }),
            Row("the room empties", listOf(GroupCallPeek(2), GroupCallPeek(1), GroupCallPeek(0)), stops = true, peekedAt = listOf(4_000, 8_000, 12_000)),
            Row("bare 404 twice", listOf(GroupCallPeek(null)), stops = false, peekedAt = (1..11).map { it * 4_000L }),
            Row("unknown, then empty", listOf(GroupCallPeek(null), GroupCallPeek(0)), stops = true, peekedAt = listOf(4_000, 8_000)),
            Row("not_found, then not_found 2 s later", listOf(notFound), stops = true, peekedAt = listOf(4_000, 6_000)),
            Row("not_found, then n = 1", listOf(notFound, GroupCallPeek(1), GroupCallPeek(0)), stops = true, peekedAt = listOf(4_000, 6_000, 10_000)),
            Row("not_found, then timeout", listOf(notFound, GroupCallPeek(null), GroupCallPeek(0)), stops = true, peekedAt = listOf(4_000, 6_000, 10_000)),
            Row("not_found twice, not in a row", listOf(notFound, GroupCallPeek(2), notFound, GroupCallPeek(0)), stops = true, peekedAt = listOf(4_000, 6_000, 10_000, 12_000)),
            Row("Retry-After longer than the wait", listOf(GroupCallPeek(null, retryAfterMs = 20_000), GroupCallPeek(0)), stops = true, peekedAt = listOf(4_000, 24_000)),
            Row("Retry-After shorter than the wait", listOf(GroupCallPeek(null, retryAfterMs = 1_000), GroupCallPeek(0)), stops = true, peekedAt = listOf(6_000, 12_000), period = RING_PEEK_MAX_MS),
        ).forEach { row ->
            runTest {
                val at = mutableListOf<Long>()
                var asked = 0

                val stopped = watchRing(
                    call,
                    peek = {
                        at += testScheduler.currentTime
                        row.answers[minOf(asked++, row.answers.lastIndex)]
                    },
                    now = { started + testScheduler.currentTime },
                    ringing = { true },
                    period = { row.period },
                )

                assertEquals(row.case, row.stops, stopped)
                assertEquals(row.case, row.peekedAt, at)
            }
        }
    }

    @Test
    fun `the first peek and every later one come four to six seconds after the last, never sooner`() = runTest {
        val at = mutableListOf<Long>()

        watchRing(
            call,
            peek = {
                at += testScheduler.currentTime
                GroupCallPeek(1)
            },
            now = { started + testScheduler.currentTime },
            ringing = { true },
        )

        assertTrue(at.isNotEmpty())
        (listOf(0L) + at).zipWithNext { a, b -> b - a }.forEach { gap ->
            assertTrue("gap $gap", gap in RING_PEEK_MIN_MS..RING_PEEK_MAX_MS)
        }
        assertTrue("the cap ends the watch", at.last() < GroupCallRules.RING_MAX_AGE_MS)
    }

    @Test
    fun `a ring that was answered is not peeked for again`() = runTest {
        var asked = 0
        var ringing = true

        val stopped = watchRing(
            call,
            peek = {
                asked++
                ringing = false
                GroupCallPeek(3)
            },
            now = { started + testScheduler.currentTime },
            ringing = { ringing },
        )

        assertFalse(stopped)
        assertEquals(1, asked)
    }

    @Test
    fun `no peek goes out while a group call is on, and the ring is still watched once it is left`() = runTest {
        val at = mutableListOf<Long>()

        val stopped = watchRing(
            call,
            peek = {
                at += testScheduler.currentTime
                GroupCallPeek(0)
            },
            now = { started + testScheduler.currentTime },
            ringing = { testScheduler.currentTime > 9_000 },
            period = { 4_000 },
        )

        assertTrue(stopped)
        assertEquals(listOf(12_000L), at)
    }
}
