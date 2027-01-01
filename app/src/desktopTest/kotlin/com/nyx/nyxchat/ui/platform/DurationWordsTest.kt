package com.nyx.nyxchat.ui.platform

import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Test

class DurationWordsTest {
    @Test
    fun `a length of time is said in the chosen language, in its plural form`() {
        fun said(language: String, amount: Int, unit: DurationUnit, width: DurationWidth = DurationWidth.WIDE) = formatMeasure(Locale.forLanguageTag(language), amount, unit, width)

        assertEquals("1 day", said("en", 1, DurationUnit.DAY))
        assertEquals("2 wks", said("en", 2, DurationUnit.WEEK, DurationWidth.SHORT))
        assertEquals("1W", said("de", 1, DurationUnit.WEEK, DurationWidth.NARROW))
        assertEquals("1 minut", said("sr", 1, DurationUnit.MINUTE))
        assertEquals("3 minuta", said("sr", 3, DurationUnit.MINUTE))
        assertEquals("2 sekunde", said("sr", 2, DurationUnit.SECOND))
        assertEquals("21 день", said("ru", 21, DurationUnit.DAY))
        assertEquals("2 часа", said("ru", 2, DurationUnit.HOUR))
        assertEquals("5 часов", said("ru", 5, DurationUnit.HOUR))
        assertEquals("يومان", said("ar", 2, DurationUnit.DAY))
        assertEquals("٣ أيام", said("ar", 3, DurationUnit.DAY))
        assertEquals("١١ ساعة", said("ar", 11, DurationUnit.HOUR))
        assertEquals("5秒钟", said("zh", 5, DurationUnit.SECOND))
    }
}
