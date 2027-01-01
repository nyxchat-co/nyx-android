package com.nyx.nyxchat.domain.security

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The presence check's clock rule, one case per row. These rows are the shared vector the iOS
 * `PresencePolicy` is held to: the same inputs must give the same `usedMs`, stage and delay.
 */
class PresencePolicyTest {
    private val hour = 3_600_000L
    private val day = 24 * hour
    private val interval = 7 * day

    private fun state(used: Long = 0, elapsed: Long = 1_000, boot: Int = 5, wall: Long = 1_000_000, interval: Long = this.interval, reminded: Int = 0) = PresenceState(true, interval, used, elapsed, boot, wall, reminded)

    private data class Case(val name: String, val start: PresenceState, val now: PresenceNow, val usedAfter: Long)

    @Test
    fun `advance counts the right clock for each situation`() {
        val sameBoot = state(used = 2 * hour)
        val cases = listOf(
            Case("same boot counts elapsed only", sameBoot, PresenceNow(1_000 + 3 * hour, 5, 1_000_000 + 3 * hour), 5 * hour),
            Case("wall moved forward in the same boot is ignored", sameBoot, PresenceNow(1_000 + hour, 5, 1_000_000 + 40 * day), 3 * hour),
            Case("wall moved back in the same boot is ignored", sameBoot, PresenceNow(1_000 + hour, 5, 1_000_000 - 40 * day), 3 * hour),
            Case("a new boot counts the wall gap", sameBoot, PresenceNow(60_000, 6, 1_000_000 + 2 * day), 2 * hour + 2 * day),
            Case("a new boot with the wall behind jumps to the reminder window", sameBoot, PresenceNow(60_000, 6, 1_000_000 - hour), interval - day),
            Case("the jump never goes below what was used", state(used = interval - hour), PresenceNow(60_000, 6, 1_000_000 - hour), interval - hour),
            Case("an unknown boot id with elapsed below the anchor is a new boot", state(boot = UNKNOWN_BOOT, elapsed = 50_000_000), PresenceNow(60_000, UNKNOWN_BOOT, 1_000_000 + day), day),
            Case("an unknown boot id with elapsed past the anchor is the same boot", state(boot = UNKNOWN_BOOT), PresenceNow(1_000 + hour, UNKNOWN_BOOT, 1_000_000 + 40 * day), hour),
            Case("the same boot id with elapsed below the anchor is a new boot", state(elapsed = 50_000_000), PresenceNow(60_000, 5, 1_000_000 + day), day),
            Case("a new boot with a gap of ten intervals stops at the first reminder stage", state(used = 2 * hour), PresenceNow(60_000, 6, 1_000_000 + 10 * interval), interval - day),
            Case("a new boot from 30 minutes left with a big gap is unchanged", state(used = interval - 30 * 60_000L), PresenceNow(60_000, 6, 1_000_000 + 10 * interval), interval - 30 * 60_000L),
            Case("a new boot that ends exactly at the first stage stays there", state(used = 0), PresenceNow(60_000, 6, 1_000_000 + interval - day), interval - day),
            Case("a new boot that ends inside the reminder window stops at its start", state(used = 0), PresenceNow(60_000, 6, 1_000_000 + interval - hour), interval - day),
            Case("the 24-hour rung stops 6 hours before", state(interval = day), PresenceNow(60_000, 6, 1_000_000 + 10 * day), day - 6 * hour),
            Case("a new boot already past the deadline stays where it was", state(used = interval + hour), PresenceNow(60_000, 6, 1_000_000 + day), interval + hour),
            Case("the count saturates", state(used = Long.MAX_VALUE - 10), PresenceNow(1_000 + hour, 5, 0), Long.MAX_VALUE),
        )

        cases.forEach { case ->
            val advanced = PresencePolicy.advance(case.start, case.now)
            assertEquals(case.name, case.usedAfter, advanced.usedMs)
            assertEquals(case.name, case.now.elapsedMs, advanced.anchorElapsedMs)
            assertEquals(case.name, case.now.wallMs, advanced.anchorWallMs)
        }
    }

    @Test
    fun `the reminder leads depend on the interval`() {
        assertEquals(listOf(6 * hour, hour), PresencePolicy.reminderLeads(day))
        assertEquals(listOf(day, 6 * hour, hour), PresencePolicy.reminderLeads(3 * day))
        assertEquals(listOf(day, 6 * hour, hour), PresencePolicy.reminderLeads(30 * day))
    }

    @Test
    fun `the stage counts the reminders that are out, and the deadline is due at the interval`() {
        listOf(
            0L to 0,
            interval - day - 1 to 0,
            interval - day to 1,
            interval - 6 * hour to 2,
            interval - hour to 3,
            interval - 1 to 3,
        ).forEach { (used, stage) ->
            assertEquals("used $used", stage, PresencePolicy.stage(state(used = used)))
            assertFalse(PresencePolicy.isDue(state(used = used)))
        }
        assertTrue(PresencePolicy.isDue(state(used = interval)))
        assertFalse("off is never due", PresencePolicy.isDue(state(used = interval).copy(enabled = false)))
    }

    @Test
    fun `the next look is capped at six hours, and at one hour inside the reminder window`() {
        listOf(
            0L to 6 * hour,
            interval - day - 2 * hour to 2 * hour,
            interval - day to hour,
            interval - 30 * 60_000L to 30 * 60_000L,
            interval - 5 * hour to hour,
            interval to 0L,
        ).forEach { (used, delay) ->
            assertEquals("used $used", delay, PresencePolicy.nextTickDelay(state(used = used)))
        }
    }

    @Test
    fun `a confirmation starts the count over from now`() {
        val confirmed = PresencePolicy.confirm(state(used = interval - hour, reminded = 3), PresenceNow(9_000, 6, 2_000_000))

        assertEquals(0, confirmed.usedMs)
        assertEquals(0, confirmed.remindedStage)
        assertEquals(9_000, confirmed.anchorElapsedMs)
        assertEquals(6, confirmed.anchorBoot)
        assertEquals(2_000_000, confirmed.anchorWallMs)
    }

    @Test
    fun `an unknown stored interval falls to the shortest rung`() {
        assertEquals(PresenceInterval.HOURS_24, PresenceInterval.fromMillisOrDefault(12345))
        assertEquals(PresenceInterval.DAYS_14, PresenceInterval.fromMillisOrDefault(14 * day))
    }

    @Test
    fun `a clock set forward inside a boot is anchored at once, so a reboot after it counts only the later gap`() {
        val anchored = state(used = 2 * hour)
        val fixed = PresencePolicy.advance(anchored, PresenceNow(1_000 + hour, 5, 1_000_000 + 400 * day))

        val rebooted = PresencePolicy.advance(fixed, PresenceNow(60_000, 6, 1_000_000 + 400 * day + 2 * hour))

        assertEquals(3 * hour, fixed.usedMs)
        assertEquals(5 * hour, rebooted.usedMs)
        assertFalse(PresencePolicy.isDue(rebooted))
    }

    @Test
    fun `a corrupt stored interval of an hour or less is raised to the shortest rung and does not throw`() {
        listOf(0L, 1L, hour, -5L).forEach { corrupt ->
            val advanced = PresencePolicy.advance(state(interval = corrupt), PresenceNow(60_000, 6, 1_000_000 - hour))

            assertEquals(day, advanced.intervalMs)
        }
    }

    @Test
    fun `after a capped new-boot gap only monotonic time in the boot makes it due`() {
        val capped = PresencePolicy.advance(state(used = 2 * hour), PresenceNow(60_000, 6, 1_000_000 + 10 * interval))
        assertEquals(1, PresencePolicy.stage(capped))
        assertFalse(PresencePolicy.isDue(capped))

        val fromThirtyMinutes = PresencePolicy.advance(state(used = interval - 30 * 60_000L), PresenceNow(60_000, 6, 1_000_000 + 10 * interval))
        assertEquals(30 * 60_000L, fromThirtyMinutes.intervalMs - fromThirtyMinutes.usedMs)

        val later = PresencePolicy.advance(capped, PresenceNow(60_000 + day, 6, 1_000_000 + 10 * interval + day))
        assertTrue(PresencePolicy.isDue(later))
    }

    @Test
    fun `a stored interval of two hours or Long MAX is enforced as the shortest rung and does not crash`() {
        listOf(2 * hour, Long.MAX_VALUE).forEach { odd ->
            val advanced = PresencePolicy.advance(state(interval = odd, used = day - hour), PresenceNow(60_000, 6, 1_000_000 + 10 * day))

            assertEquals(PresenceInterval.fromMillisOrDefault(odd).millis, advanced.intervalMs)
            assertEquals(day - hour, advanced.usedMs)
            assertFalse(PresencePolicy.isDue(advanced))
            assertTrue(PresencePolicy.isDue(PresencePolicy.advance(advanced, PresenceNow(60_000 + hour, 6, 0))))
        }
    }
}
