package com.nyx.nyxchat.domain.message.schedule

import com.nyx.nyxchat.domain.auth.AuthenticationStateManager
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever

/**
 * What follows the session: nothing is read before a PIN has opened it, then what came due
 * is sent and the alarm tracks the earliest time, through every change to the rows, which includes
 * a delete of the chat.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ScheduledSendCoordinatorTest {

    private val authenticated = MutableStateFlow(false)
    private val locked = MutableStateFlow(true)
    private val auth: AuthenticationStateManager = mock()
    private val scheduled = FakeScheduledMessages()
    private val alarm = RecordingScheduledAlarm()
    private var repositoryTouched = false

    private fun TestScope.coordinator(clock: ScheduleClock = ScheduleClock { 10_000 }): ScheduledSendCoordinator {
        whenever(auth.isAuthenticated).thenReturn(authenticated)
        whenever(auth.isLocked).thenReturn(locked)
        val sendDue = SendDueScheduledMessagesUseCase(
            session = { true },
            scheduled = { scheduled },
            alarm = alarm,
            clock = clock,
        )
        return ScheduledSendCoordinator(
            auth = auth,
            scheduled = dagger.Lazy {
                repositoryTouched = true
                scheduled
            },
            sendDue = dagger.Lazy { sendDue },
            alarm = alarm,
            clock = clock,
            scope = backgroundScope,
        )
    }

    @Test
    fun `should touch no row and arm nothing before a PIN has opened the session`() = runTest(StandardTestDispatcher()) {
        scheduled.rows.value = listOf(scheduledMessage("a", 1_000))
        coordinator().start()

        runCurrent()

        assertEquals(false, repositoryTouched)
        assertTrue(alarm.armed.isEmpty())
        assertTrue(scheduled.claims.isEmpty())
    }

    @Test
    fun `should send what came due at the unlock, and arm the alarm for the next time`() = runTest(StandardTestDispatcher()) {
        scheduled.rows.value = listOf(scheduledMessage("due", 1_000), scheduledMessage("ahead", 50_000))
        coordinator().start()

        authenticated.value = true
        locked.value = false
        runCurrent()

        assertEquals(listOf("due"), scheduled.claims.map { it.first })
        assertEquals(50_000L, alarm.armed.last())
    }

    @Test
    fun `should follow the rows with the alarm through a new one, a move, and the last one gone`() = runTest(StandardTestDispatcher()) {
        coordinator().start()
        authenticated.value = true
        locked.value = false
        runCurrent()
        val idle = alarm.cancels
        assertTrue("nothing waits, so no alarm", idle > 0)

        scheduled.storeScheduled(scheduledMessage("a", 70_000))
        runCurrent()
        assertEquals(70_000L, alarm.armed.last())

        scheduled.reschedule("a", 80_000)
        runCurrent()
        assertEquals(80_000L, alarm.armed.last())

        // A chat deleted, a message deleted: the row goes and the alarm with it
        scheduled.cancel("a")
        runCurrent()
        assertEquals(idle + 1, alarm.cancels)
    }

    @Test
    fun `should send at the time with no alarm firing, while the session is open`() = runTest(StandardTestDispatcher()) {
        // 10 000 at the start, then the test's own time
        val clock = ScheduleClock { 10_000 + testScheduler.currentTime }
        scheduled.rows.value = listOf(scheduledMessage("later", 15_000))
        coordinator(clock).start()
        authenticated.value = true
        locked.value = false
        runCurrent()
        assertTrue("not yet", scheduled.claims.isEmpty())

        advanceTimeBy(4_999)
        runCurrent()
        assertTrue("one millisecond short", scheduled.claims.isEmpty())

        advanceTimeBy(1)
        runCurrent()

        assertEquals(listOf("later"), scheduled.claims.map { it.first })
    }

    @Test
    fun `should send the next one at its time after the first went`() = runTest(StandardTestDispatcher()) {
        val clock = ScheduleClock { 10_000 + testScheduler.currentTime }
        scheduled.rows.value = listOf(scheduledMessage("first", 15_000), scheduledMessage("second", 20_000))
        coordinator(clock).start()
        authenticated.value = true
        locked.value = false
        runCurrent()

        advanceTimeBy(5_000)
        runCurrent()
        assertEquals(listOf("first"), scheduled.claims.map { it.first })

        advanceTimeBy(5_000)
        runCurrent()

        assertEquals(listOf("first", "second"), scheduled.claims.map { it.first })
    }

    @Test
    fun `should not stop a send in flight when its own claim changes the next time`() = runTest(StandardTestDispatcher()) {
        // The claim empties the queue, so the alarm is re-armed or cancelled in the middle of the send
        val clock = ScheduleClock { 10_000 + testScheduler.currentTime }
        val gate = CompletableDeferred<Unit>()
        scheduled.gate = gate
        scheduled.rows.value = listOf(scheduledMessage("later", 15_000))
        coordinator(clock).start()
        authenticated.value = true
        locked.value = false
        runCurrent()
        val cancelsBefore = alarm.cancels

        advanceTimeBy(5_000)
        runCurrent()
        assertEquals("the claim reached the alarm", cancelsBefore + 1, alarm.cancels)
        assertEquals(emptyList<String>(), scheduled.finished)

        gate.complete(Unit)
        runCurrent()

        assertEquals(listOf("later"), scheduled.finished)
    }

    @Test
    fun `should start once however often it is asked`() = runTest(StandardTestDispatcher()) {
        val coordinator = coordinator()
        coordinator.start()
        coordinator.start()
        authenticated.value = true
        locked.value = false
        scheduled.rows.value = listOf(scheduledMessage("due", 1_000))

        runCurrent()

        assertEquals(1, scheduled.claims.size)
    }
}
