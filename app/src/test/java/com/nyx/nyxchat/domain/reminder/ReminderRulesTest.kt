package com.nyx.nyxchat.domain.reminder

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneId

class ReminderRulesTest {

    private val zone = ZoneId.of("Europe/Belgrade")

    private fun at(year: Int, month: Int, day: Int, hour: Int = 9, minute: Int = 0): Long = LocalDateTime.of(year, month, day, hour, minute).atZone(zone).toInstant().toEpochMilli()

    @Test
    fun `should refuse a time that is not ahead`() {
        assertFalse(ReminderRules.isAcceptable(at = 1_000, now = 1_000))
        assertFalse(ReminderRules.isAcceptable(at = 999, now = 1_000))
        assertTrue(ReminderRules.isAcceptable(at = 1_001, now = 1_000))
    }

    @Test
    fun `should keep the 31st of a monthly reminder whose anchor has passed, and refuse a one-time one`() {
        val anchor = at(2026, 1, 31)
        val monthly = Reminder(anchor, ReminderRepeat.MONTHLY)
        val feb10 = at(2026, 2, 10)

        assertTrue(ReminderRules.isAcceptable(monthly, feb10))
        assertFalse(ReminderRules.isAcceptable(Reminder(anchor, ReminderRepeat.NONE), feb10))
        assertEquals(at(2026, 2, 28), ReminderRules.nextAfter(monthly, feb10, zone))
        assertEquals(at(2026, 3, 31), ReminderRules.nextAfter(monthly, at(2026, 3, 1), zone))
    }

    @Test
    fun `should default to the next full hour today, or nine tomorrow when none is left`() {
        listOf(
            at(2026, 12, 7, 14, 10) to at(2026, 12, 7, 15, 0),
            at(2026, 12, 7, 14, 0) to at(2026, 12, 7, 15, 0),
            at(2026, 12, 7, 23, 30) to at(2026, 12, 8, 9, 0),
            at(2026, 12, 31, 23, 59) to at(2027, 1, 1, 9, 0),
        ).forEach { (now, expected) -> assertEquals(expected, ReminderRules.defaultTime(now, zone)) }
    }

    @Test
    fun `should keep a time that is ahead whatever the repeat`() {
        val now = at(2026, 12, 7, 12)
        ReminderRepeat.entries.forEach { repeat ->
            assertEquals(at(2026, 12, 8), ReminderRules.nextAfter(Reminder(at(2026, 12, 8), repeat), now, zone))
        }
    }

    @Test
    fun `should give a one-time reminder in the past no next time`() {
        assertNull(ReminderRules.nextAfter(Reminder(at(2026, 12, 1), ReminderRepeat.NONE), at(2026, 12, 7), zone))
    }

    @Test
    fun `should roll a repeating reminder forward to the first time after now`() {
        val anchor = at(2026, 12, 1, 9, 0)
        listOf(
            Triple(ReminderRepeat.DAILY, at(2026, 12, 7, 8, 0), at(2026, 12, 7, 9, 0)),
            Triple(ReminderRepeat.DAILY, at(2026, 12, 7, 9, 0), at(2026, 12, 8, 9, 0)),
            Triple(ReminderRepeat.WEEKLY, at(2026, 12, 7, 12, 0), at(2026, 12, 8, 9, 0)),
            Triple(ReminderRepeat.WEEKLY, at(2026, 12, 8, 12, 0), at(2026, 12, 15, 9, 0)),
            Triple(ReminderRepeat.MONTHLY, at(2026, 12, 7, 12, 0), at(2027, 1, 1, 9, 0)),
        ).forEach { (repeat, now, expected) ->
            assertEquals("$repeat from $now", expected, ReminderRules.nextAfter(Reminder(anchor, repeat), now, zone))
        }
    }

    @Test
    fun `should fall back to the last day of a short month and come back to the day after it`() {
        val reminder = Reminder(at(2026, 1, 31), ReminderRepeat.MONTHLY)
        listOf(
            at(2026, 1, 31, 10) to at(2026, 2, 28),
            at(2026, 2, 28, 10) to at(2026, 3, 31),
            at(2026, 3, 31, 10) to at(2026, 4, 30),
            at(2028, 1, 31, 10) to at(2028, 2, 29),
        ).forEach { (now, expected) -> assertEquals(expected, ReminderRules.nextAfter(reminder, now, zone)) }
    }

    @Test
    fun `should keep the wall clock hour across the change to summer time`() {
        val reminder = Reminder(at(2026, 3, 20, 9), ReminderRepeat.DAILY)

        assertEquals(at(2026, 3, 30, 9), ReminderRules.nextAfter(reminder, at(2026, 3, 29, 10), zone))
    }
}
