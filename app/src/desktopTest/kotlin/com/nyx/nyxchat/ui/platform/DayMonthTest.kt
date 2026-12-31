package com.nyx.nyxchat.ui.platform

import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.Locale

class DayMonthTest {

    @Test
    fun `a date is ordered and punctuated as the app's language writes it`() {
        val cases = listOf(
            Triple("en", "MMM d", "MMM d, y"),
            Triple("de", "d. MMM", "d. MMM y"),
            Triple("ja", "M月d日", "y年M月d日"),
            Triple("sr-Latn", "d. MMM", "d. MMM y."),
            Triple("es", "d 'de' MMM", "d 'de' MMM 'de' y"),
        )

        cases.forEach { (tag, dayAndMonth, withYear) ->
            val locale = Locale.forLanguageTag(tag)
            assertEquals(tag, dayAndMonth, dayMonthPattern(locale, withYear = false))
            assertEquals(tag, withYear, dayMonthPattern(locale, withYear = true))
        }
    }

    @Test
    fun `a month with its year follows the order of the app's language`() {
        val cases = listOf("en" to "LLLL y", "de" to "LLLL y", "ja" to "y年M月", "ru" to "LLLL y 'г'.", "es" to "LLLL 'de' y", "pt" to "LLLL 'de' y")

        cases.forEach { (tag, pattern) -> assertEquals(tag, pattern, monthYearPattern(Locale.forLanguageTag(tag))) }
    }
}
