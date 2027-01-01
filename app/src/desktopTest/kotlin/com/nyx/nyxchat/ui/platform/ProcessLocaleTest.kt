package com.nyx.nyxchat.ui.platform

import com.nyx.nyxchat.utils.PlatformContext
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.WeekFields
import java.util.Locale

/** The language is the app's, the week and the order of a date are the computer's region's. */
class ProcessLocaleTest {
    private val computer = ProcessLocale.computer
    private val computerFormats = ProcessLocale.computerFormats
    private val march = LocalDate.of(2026, 3, 12).atTime(12, 0).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()

    @After
    fun tearDown() {
        Locale.setDefault(computer)
        Locale.setDefault(Locale.Category.FORMAT, computerFormats)
    }

    private fun follow(language: String, country: String) = ProcessLocale.follow(ProcessLocale.of(language, Locale("en", country)))

    private fun date() = formatShortDateWithYear(PlatformContext(Locale.ENGLISH), march)

    @Test
    fun `the week starts on the day the computer's region starts it`() {
        listOf(Triple("en", "GB", DayOfWeek.MONDAY), Triple("de", "DE", DayOfWeek.MONDAY), Triple("sr", "RS", DayOfWeek.MONDAY), Triple("en", "US", DayOfWeek.SUNDAY))
            .forEach { (language, country, first) ->
                follow(language, country)

                assertEquals("$language in $country", first, WeekFields.of(Locale.getDefault()).firstDayOfWeek)
            }
    }

    @Test
    fun `English dates go in the order of the computer's region`() {
        follow("en", "GB")
        assertEquals("12 Mar 2026", date())

        follow("en", "US")
        assertEquals("Mar 12, 2026", date())
    }

    @Test
    fun `a region the language is not at home in keeps the script of the app's words`() {
        follow("sr", "DE")
        assertEquals("sr-Latn-DE", Locale.getDefault().toLanguageTag())
        assertEquals("12.03.2026.", date())

        follow("zh", "TW")
        assertEquals("zh-Hans-TW", Locale.getDefault().toLanguageTag())
        assertEquals("2026年3月12日", date())
    }
}
