package com.nyx.nyxchat.ui.chat

import com.nyx.nyxchat.domain.call.model.CallDirection
import com.nyx.nyxchat.domain.call.model.CallMedia
import com.nyx.nyxchat.domain.call.model.CallOutcome
import com.nyx.nyxchat.domain.model.MessageStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

/** Which rows of the chat list come in moving. */
class ChatRowArrivalTest {

    private fun row(id: String, own: Boolean = false, status: MessageStatus = MessageStatus.SENT, scheduledAt: Long? = null) = ChatRow.MessageRow(id = id, senderId = "s", content = "c", time = "t", status = status, isOwn = own, startsRun = true, scheduledAt = scheduledAt)

    private fun call(id: String, startedAt: Long) = ChatRow.CallRow(id, startedAt, CallMedia.AUDIO, CallDirection.INCOMING, CallOutcome.MISSED, null)

    private val date = ChatRow.DateRow("today", 0)

    private data class Case(val name: String, val before: List<ChatRow>, val after: List<ChatRow>, val moving: Set<String>)

    @Test
    fun `should move only what arrives at the bottom`() {
        val a = row("a")
        val b = row("b")
        val failed = row("f", own = true, status = MessageStatus.FAILED)
        val waiting = row("w", own = true, status = MessageStatus.SCHEDULED, scheduledAt = 9_000)
        val cases = listOf(
            Case("a received message", listOf(a, date), listOf(b, a, date), setOf("msg_b")),
            Case("our own message", listOf(a), listOf(row("mine", own = true, status = MessageStatus.SENDING), a), setOf("msg_mine")),
            Case("the first message of an empty chat", emptyList(), listOf(a, date), setOf("msg_a")),
            Case("several at once, with a system line", listOf(a), listOf(row("c"), ChatRow.SystemRow("s", "x"), b, a), setOf("msg_c", "system_s", "msg_b")),
            Case("a call that has just ended", listOf(a), listOf(call("new", 2_000), a), setOf("call_new")),
            Case("a call log that loads after the list", listOf(a), listOf(call("old", 500), a), emptySet()),
            Case("an older page", listOf(b), listOf(b, a, date), emptySet()),
            Case("a jump that grows the window", listOf(b, date), listOf(b, row("x"), row("y"), date), emptySet()),
            Case("a message that lands further up", listOf(b, a), listOf(b, row("late"), a), emptySet()),
            Case("a change of state", listOf(row("m", own = true, status = MessageStatus.SENDING), a), listOf(row("m", own = true), a), emptySet()),
            Case("a failed message sent again under another id", listOf(failed, a), listOf(row("g", own = true, status = MessageStatus.SENDING), a), emptySet()),
            Case("a message received while ours is sent again", listOf(failed, a), listOf(row("g", own = true), b, a), setOf("msg_b")),
            Case("a message above one that waits for its time", listOf(waiting, a), listOf(waiting, b, a), setOf("msg_b")),
        )

        cases.forEach { case ->
            val arrivals = RowArrivals(openedAt = 1_000)
            arrivals.take(case.before, animate = true)
            assertEquals(case.name, case.moving, arrivals.take(case.after, animate = true))
        }
    }

    @Test
    fun `should not move what is there when the chat opens`() {
        assertEquals(emptySet<String>(), RowArrivals(openedAt = 0).take(listOf(row("b"), row("a")), animate = true))
    }

    @Test
    fun `should never move a row it did not move on arrival`() {
        // Arrived with reduced motion, or with the newest rows off screen
        val arrivals = RowArrivals(openedAt = 0)
        arrivals.take(listOf(row("a")), animate = true)

        assertEquals(emptySet<String>(), arrivals.take(listOf(row("b"), row("a")), animate = false))
        assertNull(arrivals.progressOf("msg_b"))
        assertEquals(emptySet<String>(), arrivals.take(listOf(row("b"), row("a")), animate = true))
    }

    @Test
    fun `should not move a row that left the list and came back`() {
        val arrivals = RowArrivals(openedAt = 0)
        arrivals.take(listOf(row("b"), row("a")), animate = true)
        arrivals.take(listOf(row("a")), animate = true)

        assertEquals(emptySet<String>(), arrivals.take(listOf(row("b"), row("a")), animate = true))
    }

    @Test
    fun `should move rows that arrive together as one`() {
        val arrivals = RowArrivals(openedAt = 0)
        arrivals.take(listOf(row("a")), animate = true)
        arrivals.take(listOf(row("c"), row("b"), row("a")), animate = true)

        assertSame(arrivals.progressOf("msg_b"), arrivals.progressOf("msg_c"))
        assertNull(arrivals.progressOf("msg_a"))
    }
}
