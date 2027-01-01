package com.nyx.nyxchat.ui.platform

import com.nyx.nyxchat.utils.PlatformContext
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.Locale

/** Whether a time counts to 12 or to 24 is the computer's setting, whatever language the app is in. */
class TimeOfDayTest {
    private val computer = ProcessLocale.computer
    private val computerFormats = ProcessLocale.computerFormats
    private val context = PlatformContext(Locale.ENGLISH)
    private val fivePastOne = LocalDateTime.of(2027, 1, 1, 13, 5).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()

    @After
    fun tearDown() {
        Locale.setDefault(computer)
        Locale.setDefault(Locale.Category.FORMAT, computerFormats)
    }

    @Test
    fun `each language writes the time on the clock the computer counts on`() {
        listOf(
            Triple("en", Locale.US, "h:mm a"),
            Triple("en", Locale.GERMANY, "HH:mm"),
            Triple("de", Locale.US, "h:mm a"),
            Triple("de", Locale.GERMANY, "HH:mm"),
            Triple("ja", Locale.US, "ah:mm"),
            Triple("ja", Locale.GERMANY, "H:mm"),
            Triple("ko", Locale.US, "a h:mm"),
            Triple("ko", Locale.GERMANY, "HH:mm"),
        ).forEach { (language, clock, pattern) ->
            assertEquals("$language on the clock of $clock", pattern, timePattern(Locale.forLanguageTag(language), clock))
        }
    }

    @Test
    fun `a change of language does not move the clock`() {
        val to24 = is24HourClock(context)
        for (language in listOf("en", "de", "ru")) {
            ProcessLocale.follow(Locale.forLanguageTag(language))

            val time = formatTimeOfDay(context, fivePastOne)
            assertEquals(language, to24, is24HourClock(context))
            assertEquals("$language: $time", to24, "13:05" in time)
            assertTrue(language, formatShortDateTime(context, fivePastOne).endsWith(time))
        }
    }
}
