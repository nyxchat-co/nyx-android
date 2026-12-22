package com.nyx.nyxchat.ui.update

import android.content.Context
import android.content.Intent
import android.provider.Settings
import androidx.test.core.app.ApplicationProvider
import com.nyx.nyxchat.TestNyxChatApplication
import com.nyx.nyxchat.ui.ComposeSemanticsHost
import com.nyx.nyxchat.ui.theme.MyApplicationTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * The quiet banner for a phone whose clock fails the time check: its line, and the one button,
 * which opens the system date and time settings.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class)
class ClockFaultBannerTest {

    private val context: Context = ApplicationProvider.getApplicationContext()

    @Test
    fun `says the phone's time looks wrong and offers the settings`() {
        var opened = 0
        ComposeSemanticsHost {
            MyApplicationTheme { ClockFaultBanner(onOpenSettings = { opened++ }) }
        }.use { host ->
            assertTrue(host.hasText(context.getString(com.nyx.nyxchat.R.string.clock_fault_message)))

            host.click(host.nodeWithText(context.getString(com.nyx.nyxchat.R.string.clock_fault_action)))

            assertEquals(1, opened)
        }
    }

    @Test
    fun `words the line as agreed`() {
        assertEquals(
            "Your phone's time looks wrong — set it to automatic",
            context.getString(com.nyx.nyxchat.R.string.clock_fault_message),
        )
    }

    @Test
    fun `the button opens the system date and time settings`() {
        assertTrue(openDateSettings(context))

        val started: Intent? = shadowOf(context as android.app.Application).nextStartedActivity
        assertNotNull(started)
        assertEquals(Settings.ACTION_DATE_SETTINGS, started!!.action)
    }

    @Test
    fun `a phone with no date settings screen is left where it is`() {
        val refusing = object : android.content.ContextWrapper(context) {
            override fun startActivity(intent: Intent?) = throw android.content.ActivityNotFoundException()
        }

        assertFalse(openDateSettings(refusing))
    }
}
