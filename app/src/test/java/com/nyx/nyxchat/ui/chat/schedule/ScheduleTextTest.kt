package com.nyx.nyxchat.ui.chat.schedule

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.Locale

/** What day a scheduled message is said to go on, in the user's language and zone. */
class ScheduleTextTest {

    private val zone = ZoneId.of("Europe/Belgrade")

    private fun at(day: Int, hour: Int, minute: Int = 0, month: Int = 11) = LocalDateTime.of(2026, month, day, hour, minute).atZone(zone).toInstant().toEpochMilli()

    // Thursday, 26 November 2026
    private val now = at(26, 10)

    @Test
    fun `should call the same day today and the next one tomorrow, each with its time`() {
        val en = Locale.forLanguageTag("en")

        assertTrue(scheduledMoment(at(26, 17), now, zone, en) is ScheduledMoment.Today)
        assertTrue(scheduledMoment(at(27, 8), now, zone, en) is ScheduledMoment.Tomorrow)
        assertEquals("5:00 PM".replace(' ', ' '), (scheduledMoment(at(26, 17), now, zone, en) as ScheduledMoment.Today).time)
    }

    @Test
    fun `should name the weekday of the days after tomorrow, up to six ahead`() {
        val moment = scheduledMoment(at(30, 8), now, zone, Locale.forLanguageTag("en")) as ScheduledMoment.Day

        assertEquals("Monday", moment.day)
    }

    @Test
    fun `should give a date from a week ahead, in the locale`() {
        val moment = scheduledMoment(at(10, 8, month = 12), now, zone, Locale.forLanguageTag("es")) as ScheduledMoment.Day

        assertTrue(moment.day, moment.day.contains("dic"))
    }

    @Test
    fun `should read the day on the calendar of the zone, not of UTC`() {
        // 00:30 on the 27th in Belgrade is still the 26th in UTC
        val moment = scheduledMoment(at(27, 0, 30), now, zone, Locale.forLanguageTag("en"))

        assertTrue(moment is ScheduledMoment.Tomorrow)
    }

    @Test
    fun `should say weekdays in the locale with a capital, Serbian in Latin`() {
        // Bare sr names its days in Cyrillic; the app is Latin
        mapOf("sr" to "Ponedeljak", "es" to "Lunes").forEach { (tag, expected) ->
            val moment = scheduledMoment(at(30, 8), now, zone, Locale.forLanguageTag(tag)) as ScheduledMoment.Day

            assertEquals(tag, expected, moment.day)
        }
    }
}
