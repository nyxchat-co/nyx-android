package com.nyx.nyxchat.ui.gcall

import com.nyx.nyxchat.domain.gcall.GroupCall
import com.nyx.nyxchat.domain.gcall.GroupCallMedia
import com.nyx.nyxchat.domain.gcall.GroupCallPeek
import com.nyx.nyxchat.domain.gcall.GroupCallStatus
import com.nyx.nyxchat.domain.gcall.STRIP_UNANSWERED_MS
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

/** Whether the chat shows "Group call in progress", and when: the room says, not the start. */
class GroupCallStripTest {
    private val started = 1_000_000L
    private val call = GroupCall("c", "g", "did:peer:2.s", GroupCallMedia.AUDIO, GroupCallStatus.LIVE, ByteArray(32), started, started, null, ownStart = false, joinedAtMs = null)

    /** [answers] are the peeks in turn, the last one repeated; [ageMs] is the start's age when the chat opens; [shown] is each strip change as (ms since open, shown). */
    private class Row(val case: String, val answers: List<GroupCallPeek>, val shown: List<Pair<Long, Boolean>>, val ageMs: Long = 0, val inIt: Boolean = false)

    @Test
    fun `the strip shows a call someone is in, and hides one empty once or unknown for two minutes`() {
        val unknown = GroupCallPeek(null)
        listOf(
            Row("people in the room", listOf(GroupCallPeek(2)), listOf(0L to true, 4_000L to true)),
            Row("one empty answer hides, past the first 15 s", listOf(GroupCallPeek(0)), listOf(0L to false), ageMs = 30_000),
            Row("an empty answer in the first 15 s keeps the strip", listOf(GroupCallPeek(0)), listOf(0L to true, 4_000L to true)),
            Row("the room empties", listOf(GroupCallPeek(1), GroupCallPeek(0)), listOf(0L to true, 4_000L to false), ageMs = 30_000),
            Row(
                "unknown waits out Retry-After, and hides two minutes after the last count",
                listOf(GroupCallPeek(1), GroupCallPeek(null, retryAfterMs = 60_000)),
                listOf(0L to true, 4_000L to true, 64_000L to true, 120_000L to false),
            ),
            Row("unknown from the start, fresh", listOf(unknown), listOf(0L to true, 2_000L to false), ageMs = 118_000),
            Row("unknown from the start, old", listOf(unknown), listOf(0L to false), ageMs = STRIP_UNANSWERED_MS),
            Row("our own call", listOf(GroupCallPeek(0)), listOf(0L to true, 4_000L to true), inIt = true),
        ).forEach { row ->
            runTest {
                var asked = 0
                val strip = stripOf(
                    flowOf(call),
                    peek = { row.answers[minOf(asked++, row.answers.lastIndex)] },
                    isIn = { row.inIt },
                    now = { started + row.ageMs + testScheduler.currentTime },
                    period = { STRIP_PEEK_MIN_MS },
                ).map { testScheduler.currentTime to (it != null) }.take(row.shown.size).toList()

                assertEquals(row.case, row.shown, strip)
            }
        }
    }

    @Test
    fun `a call we were in or left with others in it stays two minutes past us, though no peek answers`() {
        val unknown = GroupCallPeek(null)

        // inItFor: we are in the call for that long after the chat opens; leftAgoMs: we left it that long before the chat opened
        class Left(val case: String, val answers: List<GroupCallPeek>, val shown: List<Pair<Long, Boolean>>, val ageMs: Long, val inItFor: Long = 0, val leftAgoMs: Long? = null)
        listOf(
            Left("each pass in the call counts as someone there", listOf(unknown), listOf(0L to true, 270_000L to false), ageMs = 600_000, inItFor = 150_000),
            Left("left with others a minute ago: shown for one more", listOf(unknown), listOf(0L to true, 60_000L to false), ageMs = 600_000, leftAgoMs = 60_000),
            Left("left with others 20 s ago: one empty answer hides at once", listOf(GroupCallPeek(0)), listOf(0L to false), ageMs = 600_000, leftAgoMs = 20_000),
            Left("left with others 20 s ago: people in the room keep it", listOf(GroupCallPeek(2)), listOf(0L to true), ageMs = 600_000, leftAgoMs = 20_000),
            Left("left long ago: an old unanswered call hides at once", listOf(unknown), listOf(0L to false), ageMs = 600_000, leftAgoMs = 200_000),
        ).forEach { row ->
            runTest {
                var asked = 0
                val opened = started + row.ageMs
                val strip = stripOf(
                    flowOf(call),
                    peek = { row.answers[minOf(asked++, row.answers.lastIndex)] },
                    isIn = { testScheduler.currentTime < row.inItFor },
                    now = { opened + testScheduler.currentTime },
                    leftLiveAt = { id -> row.leftAgoMs?.takeIf { id == call.callId }?.let { opened - it } },
                    period = { STRIP_PEEK_MIN_MS },
                    afterLeaving = { 4_000L },
                ).map { it != null }.distinctUntilChanged().map { testScheduler.currentTime to it }.take(row.shown.size).toList()

                assertEquals(row.case, row.shown, strip)
            }
        }
    }

    @Test
    fun `we leave a call with others in it, and the room is peeked 4 s later and found empty`() = runTest {
        val opened = started + 600_000
        val peeked = mutableListOf<Long>()
        val shown = stripOf(
            flowOf(call),
            peek = { GroupCallPeek(0).also { peeked += testScheduler.currentTime } },
            isIn = { testScheduler.currentTime < 10_000 },
            now = { opened + testScheduler.currentTime },
            leftLiveAt = { if (testScheduler.currentTime >= 10_000) opened + 10_000 else null },
            period = { STRIP_PEEK_MIN_MS },
            afterLeaving = { 4_000L },
        ).map { it != null }.distinctUntilChanged().map { testScheduler.currentTime to it }.toList()

        assertEquals(listOf(14_000L), peeked)
        assertEquals(listOf(0L to true, 14_000L to false), shown)
    }

    @Test
    fun `an end frame hides the strip during the left-live window`() = runTest {
        val live = MutableStateFlow<GroupCall?>(call)
        val opened = started + 600_000
        val shown = mutableListOf<Boolean>()
        val job = launch {
            stripOf(
                live,
                peek = { GroupCallPeek(null) },
                isIn = { false },
                now = { opened + testScheduler.currentTime },
                leftLiveAt = { opened - 10_000 },
                period = { STRIP_PEEK_MIN_MS },
            ).collect { shown += it != null }
        }
        testScheduler.runCurrent()
        assertEquals(listOf(true), shown)

        live.value = null
        testScheduler.runCurrent()
        job.cancel()

        assertEquals(listOf(true, false), shown)
    }

    @Test
    fun `a call the strip hides is handed on and its room given back, so the group follows its next call`() = runTest {
        val log = mutableListOf<String>()

        stripOf(
            flowOf(call),
            peek = { GroupCallPeek(null) },
            isIn = { false },
            now = { started + STRIP_UNANSWERED_MS },
            startPeeking = { log += "hold ${it.callId}" },
            stopPeeking = { log += "release ${it.callId}" },
            hidden = { log += "hidden ${it.callId}" },
        ).toList()

        assertEquals(listOf("hold c", "release c", "hidden c"), log)
    }

    @Test
    fun `the strip follows the call this device is in, else the lowest open call no strip hid`() {
        fun row(id: String, status: GroupCallStatus = GroupCallStatus.LIVE) = GroupCall(id, "g", "did:peer:2.s", GroupCallMedia.AUDIO, status, ByteArray(32), started, started, null, ownStart = false, joinedAtMs = null)
        val all = listOf(row("d"), row("b"), row("a", GroupCallStatus.ENDED), row("c"))
        listOf(
            Triple(emptySet<String>(), null, "b"),
            Triple(setOf("b"), null, "c"),
            Triple(setOf("b", "c", "d"), null, null),
            Triple(emptySet(), "d", "d"),
            Triple(setOf("d"), "d", "d"),
        ).forEach { (hidden, engaged, followed) ->
            assertEquals("hidden $hidden, in $engaged", followed, followedCall(all, hidden, engaged)?.callId)
        }
    }
}
