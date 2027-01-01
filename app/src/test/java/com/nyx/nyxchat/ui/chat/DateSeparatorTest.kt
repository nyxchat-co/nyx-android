package com.nyx.nyxchat.ui.chat

import com.nyx.nyxchat.TestNyxChatApplication
import com.nyx.nyxchat.ui.chat.components.formatMessageDate
import com.nyx.nyxchat.ui.platform.formatDayAndMonth
import com.nyx.nyxchat.ui.platform.inAppScript
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class)
class DateSeparatorTest {

    @Test
    fun `a date is ordered and punctuated as the app's language writes it`() {
        val millis = LocalDateTime.of(2025, 12, 31, 12, 0).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        val cases = listOf(
            Triple("en", "Dec 31", "Dec 31, 2025"),
            Triple("de", "31. Dez.", "31. Dez. 2025"),
            Triple("ja", "12月31日", "2025年12月31日"),
            Triple("sr", "31. dec", "31. dec 2025."),
        )

        cases.forEach { (tag, dayAndMonth, withYear) ->
            val locale = Locale.forLanguageTag(tag).inAppScript()
            assertEquals(tag, dayAndMonth, formatDayAndMonth(millis, locale, withYear = false))
            // The separator of another year, as the chat draws it
            assertEquals(tag, withYear, formatMessageDate(millis, locale))
        }
    }
}
