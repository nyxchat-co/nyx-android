package com.nyx.nyxchat.data.schedule

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The scheduled send's wake-up: an exact alarm where the platform allows it, the nearest
 * WorkManager job where it does not, and never both.
 */
class AndroidScheduledSendAlarmTest {

    private var exactAllowed = true
    private var exactRefuses = false
    private val exact = mutableListOf<Long>()
    private val jobs = mutableListOf<Long>()
    private var exactCancels = 0
    private var jobCancels = 0
    private var now = 1_000L

    private val alarm = AndroidScheduledSendAlarm(
        canScheduleExact = { exactAllowed },
        setExact = { at ->
            if (exactRefuses) throw SecurityException("permission taken back")
            exact += at
        },
        cancelExact = { exactCancels++ },
        enqueueJob = { delay -> jobs += delay },
        cancelJob = { jobCancels++ },
        now = { now },
    )

    @Test
    fun `should set an exact alarm at the time and no job while the platform allows it`() {
        alarm.arm(5_000)

        assertEquals(listOf(5_000L), exact)
        assertTrue(jobs.isEmpty())
        // ...and drops a job an earlier fallback left, so the pass does not run twice
        assertEquals(1, jobCancels)
    }

    @Test
    fun `should fall back to a job with the time as its initial delay when exact alarms are not granted`() {
        exactAllowed = false

        alarm.arm(5_000)

        assertTrue(exact.isEmpty())
        assertEquals(listOf(4_000L), jobs)
        assertEquals(1, exactCancels)
    }

    @Test
    fun `should fall back when the permission is taken back after the check`() {
        exactRefuses = true

        alarm.arm(5_000)

        assertEquals(listOf(4_000L), jobs)
    }

    @Test
    fun `should run a time already past as soon as the platform can`() {
        exactAllowed = false

        alarm.arm(500)

        assertEquals(listOf(0L), jobs)
    }

    @Test
    fun `should cancel the alarm and the job`() {
        alarm.cancel()

        assertEquals(1, exactCancels)
        assertEquals(1, jobCancels)
    }

    @Test
    fun `should cancel the exact alarm alone, without touching the job queue`() {
        alarm.cancelExactAlarm()

        assertEquals(1, exactCancels)
        assertEquals(0, jobCancels)
        assertTrue(jobs.isEmpty())
    }

    @Test
    fun `should not let a failing job queue take the process down`() {
        exactAllowed = false
        val failing = AndroidScheduledSendAlarm({ false }, {}, {}, { throw IllegalStateException("WorkManager is not initialised") }, { throw IllegalStateException("none") }, { 0 })

        failing.arm(1)
        failing.cancel()
    }
}
