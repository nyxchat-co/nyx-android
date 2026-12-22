package com.nyx.nyxchat.data.schedule

import com.nyx.nyxchat.domain.message.schedule.FakeScheduledMessages
import com.nyx.nyxchat.domain.message.schedule.RecordingScheduledAlarm
import com.nyx.nyxchat.domain.message.schedule.ScheduleClock
import com.nyx.nyxchat.domain.message.schedule.SendDueScheduledMessagesUseCase
import com.nyx.nyxchat.domain.message.schedule.scheduledMessage
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** What runs when the system wakes the app for a scheduled send, the alarm's broadcast and the fallback job. */
@OptIn(ExperimentalCoroutinesApi::class)
class ScheduledSendWakeTest {

    private val scheduled = FakeScheduledMessages(scheduledMessage("due", 1_000))
    private var usable = true
    private var built = false

    private fun TestScopeWake(scope: kotlinx.coroutines.CoroutineScope) = ScheduledSendWake(
        session = { usable },
        sendDue = dagger.Lazy {
            built = true
            SendDueScheduledMessagesUseCase({ usable }, { scheduled }, RecordingScheduledAlarm(), ScheduleClock { 10_000 })
        },
        scope = scope,
    )

    /** The application scope's shape: a failing pass is held by its Deferred and does not take the scope down. */
    private fun TestScope.supervised() = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler))

    @Test
    fun `should build nothing and send nothing when the alarm wakes a process with no PIN`() = runTest(StandardTestDispatcher()) {
        usable = false

        TestScopeWake(backgroundScope).onAlarm()

        assertFalse("the use case, which holds the repository, was not built", built)
        assertTrue(scheduled.claims.isEmpty())
    }

    @Test
    fun `should send what is due when the alarm wakes an unlocked app`() = runTest(StandardTestDispatcher()) {
        val wake = TestScopeWake(backgroundScope)

        wake.onAlarm()

        assertEquals(listOf("due"), scheduled.claims.map { it.first })
    }

    @Test
    fun `should end the fallback job without a retry when the app is locked, and send at the next unlock`() = runTest(StandardTestDispatcher()) {
        usable = false

        val ok = TestScopeWake(backgroundScope).run()

        assertTrue(ok)
        assertTrue(scheduled.claims.isEmpty())
        assertFalse(built)
    }

    @Test
    fun `should finish the pass when the fallback job is stopped mid-send`() = runTest(StandardTestDispatcher()) {
        // Re-arming the alarm stops the running unique job; the send in flight must not go with it
        val gate = CompletableDeferred<Unit>()
        scheduled.gate = gate
        val job = launch { TestScopeWake(backgroundScope).run() }
        runCurrent()
        assertEquals(listOf("due"), scheduled.claims.map { it.first })

        job.cancel()
        gate.complete(Unit)
        runCurrent()

        assertEquals("the send ran to its end", listOf("due"), scheduled.finished)
    }

    @Test
    fun `should leave a failing pass to the log when the alarm's broadcast runs it`() = runTest(StandardTestDispatcher()) {
        val wake = ScheduledSendWake(
            session = { usable },
            sendDue = dagger.Lazy { throw IllegalStateException("database is locked") },
            scope = supervised(),
        )

        // No exception reaches the receiver's coroutine, which has no handler
        wake.onAlarm()
    }

    @Test
    fun `should ask for another try when the fallback job's pass fails`() = runTest(StandardTestDispatcher()) {
        val wake = ScheduledSendWake(
            session = { usable },
            sendDue = dagger.Lazy { throw IllegalStateException("database is locked") },
            scope = supervised(),
        )

        assertFalse(wake.run())
    }

    @Test
    fun `should send from the fallback job when unlocked`() = runTest(StandardTestDispatcher()) {
        val ok = TestScopeWake(backgroundScope).run()

        assertTrue(ok)
        assertEquals(listOf("due"), scheduled.claims.map { it.first })
    }
}
