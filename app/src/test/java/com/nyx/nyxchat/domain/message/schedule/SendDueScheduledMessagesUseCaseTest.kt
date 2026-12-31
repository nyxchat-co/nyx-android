package com.nyx.nyxchat.domain.message.schedule

import com.nyx.nyxchat.constants.AppConstants
import com.nyx.nyxchat.domain.auth.SessionUsableCheck
import com.nyx.nyxchat.domain.whistle.ChatSpacing
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/**
 * The pass that sends what came due: in the order of the times, stamped one after the other,
 * and only in a session that can use its keys. What it does at an unlock, at the alarm and at the
 * fallback job is this one pass.
 */
class SendDueScheduledMessagesUseCaseTest {

    private val scheduled = FakeScheduledMessages()
    private val alarm = RecordingScheduledAlarm()
    private var usable = true
    private var now = 10_000L
    private var repositoryTouched = false

    private val useCase = SendDueScheduledMessagesUseCase(
        session = SessionUsableCheck { usable },
        scheduled = {
            repositoryTouched = true
            scheduled
        },
        alarm = alarm,
        clock = ScheduleClock { now },
    )

    @Test
    fun `should send what came due while the app was locked, in the order of the times they were set for`() = runTest {
        // Given - three scheduled while locked, set out of order, and one still ahead
        scheduled.rows.value = listOf(
            scheduledMessage("third", at = 3_000),
            scheduledMessage("first", at = 1_000),
            scheduledMessage("second", at = 2_000),
            scheduledMessage("ahead", at = 99_000),
        )

        // When - the unlock
        val claimed = useCase()

        // Then - each claimed once, oldest time first
        assertEquals(3, claimed)
        assertEquals(listOf("first", "second", "third"), scheduled.claims.map { it.first })
    }

    @Test
    fun `should stamp each send later than the one before, so the chat reads in the order they left`() = runTest {
        // Given - the clock does not move between the claims
        scheduled.rows.value = listOf(scheduledMessage("a", 1_000), scheduledMessage("b", 2_000), scheduledMessage("c", 3_000))

        // When
        useCase()

        // Then
        val stamps = scheduled.claims.map { it.second }
        assertEquals(stamps.sorted(), stamps)
        assertEquals(3, stamps.toSet().size)
        assertTrue(stamps.all { it >= 10_000 })
    }

    @Test
    fun `should touch nothing while the session cannot use its keys`() = runTest {
        // Given - due rows, and a process the system started with no PIN
        scheduled.rows.value = listOf(scheduledMessage("a", 1_000))
        usable = false

        // When
        val claimed = useCase()

        // Then - the repository was not even asked for, so no database was opened, and the row waits
        assertNull(claimed)
        assertEquals(false, repositoryTouched)
        assertTrue(scheduled.claims.isEmpty())
        assertTrue(alarm.armed.isEmpty())
    }

    @Test
    fun `should stop at a lock that comes in the middle of a pass and leave the rest for the next unlock`() = runTest {
        // Given
        scheduled.rows.value = listOf(scheduledMessage("a", 1_000), scheduledMessage("b", 2_000))
        var checks = 0
        val locking = SendDueScheduledMessagesUseCase(
            session = SessionUsableCheck { ++checks <= 2 },
            scheduled = { scheduled },
            alarm = alarm,
            clock = ScheduleClock { now },
        )

        // When
        locking()

        // Then - the first went, the second still waits
        assertEquals(listOf("a"), scheduled.claims.map { it.first })
        assertEquals(listOf("b"), scheduled.dueMessages(now).map { it.id })
    }

    @Test
    fun `should send nothing before the time`() = runTest {
        scheduled.rows.value = listOf(scheduledMessage("ahead", at = 10_001))

        val claimed = useCase()

        assertEquals(0, claimed)
        assertTrue(scheduled.claims.isEmpty())
    }

    @Test
    fun `should arm the alarm for the next time after a pass, and cancel it when nothing waits`() = runTest {
        // Given - one due, one ahead
        scheduled.rows.value = listOf(scheduledMessage("due", 1_000), scheduledMessage("later", 50_000))

        // When
        useCase()

        // Then
        assertEquals(listOf(50_000L), alarm.armed)

        // ...and when the last one has gone, the alarm goes with it
        now = 60_000
        useCase()
        assertEquals(1, alarm.cancels)
    }

    @Test
    fun `should send now ahead of the time, once, and say so when it was sent meanwhile`() = runTest {
        scheduled.rows.value = listOf(scheduledMessage("a", at = 99_000))

        assertTrue(useCase.sendNow("a"))
        assertEquals(false, useCase.sendNow("a"))
        assertEquals(1, scheduled.claims.size)
    }

    @Test
    fun `should send what came due as nothing done by hand, and what the person sends now as their own`() = runTest {
        scheduled.rows.value = listOf(scheduledMessage("due", at = 1_000), scheduledMessage("ahead", at = 99_000))

        useCase()
        useCase.sendNow("ahead")

        assertEquals(listOf("due"), scheduled.byItself)
    }

    @Test
    fun `should not send now in a session that cannot use its keys`() = runTest {
        scheduled.rows.value = listOf(scheduledMessage("a", at = 99_000))
        usable = false

        assertEquals(false, useCase.sendNow("a"))

        assertTrue(scheduled.claims.isEmpty())
    }

    @Test
    fun `should leave a row another send claimed first alone`() = runTest {
        scheduled.rows.value = listOf(scheduledMessage("a", 1_000), scheduledMessage("b", 2_000))
        scheduled.claimFailsFor = setOf("a")

        val claimed = useCase()

        assertEquals(1, claimed)
        assertEquals(listOf("b"), scheduled.claims.map { it.first })
    }

    @Test
    fun `should send to the next chat a gap after the one before at the maximum level`() = runTest {
        scheduled.rows.value = listOf(scheduledMessage("a", 1_000, "one"), scheduledMessage("b", 2_000, "two"), scheduledMessage("a2", 3_000, "one"))
        val spaced = SendDueScheduledMessagesUseCase(SessionUsableCheck { true }, { scheduled }, alarm, ScheduleClock { now }, ChatSpacing({ true }, Random(1)))

        val pass = launch { spaced() }
        runCurrent()
        assertEquals(listOf("a", "a2"), scheduled.claims.map { it.first })

        advanceTimeBy(AppConstants.Mailbox.CATCH_UP_GAP_MAX_MS)
        runCurrent()
        assertEquals(listOf("a", "a2", "b"), scheduled.claims.map { it.first })
        assertTrue(pass.isCompleted)
    }
}
