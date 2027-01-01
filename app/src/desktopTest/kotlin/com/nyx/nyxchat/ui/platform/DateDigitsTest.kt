package com.nyx.nyxchat.ui.platform

import com.nyx.nyxchat.ui.window.monthTitle
import com.nyx.nyxchat.utils.PlatformContext
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.util.Locale

/** A date is written in the digits of its language, as the time beside it is. */
class DateDigitsTest {
    private val computer = ProcessLocale.computer
    private val computerFormats = ProcessLocale.computerFormats

    @After
    fun tearDown() {
        Locale.setDefault(computer)
        Locale.setDefault(Locale.Category.FORMAT, computerFormats)
    }

    @Test
    fun `Arabic and Persian dates carry their own digits`() {
        val march = LocalDate.of(2026, 3, 12).atTime(12, 0).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        for (language in listOf("ar", "fa")) {
            val locale = ProcessLocale.of(language)
            ProcessLocale.follow(locale)

            listOf(formatShortDateWithYear(PlatformContext(locale), march), monthTitle(YearMonth.of(2020, 3), locale)).forEach { written ->
                assertTrue(written, written.any(Char::isDigit) && written.none { it in '0'..'9' })
            }
        }
    }
}
