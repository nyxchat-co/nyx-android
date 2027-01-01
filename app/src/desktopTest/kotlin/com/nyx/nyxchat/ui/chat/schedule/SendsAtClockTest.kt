package com.nyx.nyxchat.ui.chat.schedule

import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.runComposeUiTest
import com.nyx.nyxchat.resources.LocalResourceLocale
import com.nyx.nyxchat.ui.platform.ProcessLocale
import com.nyx.nyxchat.ui.platform.is24HourClock
import com.nyx.nyxchat.utils.PlatformContext
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale
import org.junit.After
import org.junit.Test

@OptIn(ExperimentalTestApi::class)
class SendsAtClockTest {
    private val computer = ProcessLocale.computer
    private val computerFormats = ProcessLocale.computerFormats

    @After
    fun tearDown() {
        Locale.setDefault(computer)
        Locale.setDefault(Locale.Category.FORMAT, computerFormats)
    }

    @Test
    fun `a scheduled time counts as the computer's clock does, not as the language's`() = runComposeUiTest {
        // A language whose own clock is the other one
        val to24 = is24HourClock(PlatformContext(Locale.ENGLISH))
        val language = Locale.forLanguageTag(if (to24) "en" else "de")
        ProcessLocale.follow(language)
        val at = LocalDate.now().atTime(17, 0).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()

        setContent {
            CompositionLocalProvider(LocalResourceLocale provides language) { Text(sendsAtText(at, at)) }
        }

        onNodeWithText(if (to24) "17:00" else "5:00", substring = true).assertExists()
    }
}
