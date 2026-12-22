package com.nyx.nyxchat.ui.notification

import android.app.Application
import androidx.compose.ui.graphics.toArgb
import com.nyx.nyxchat.R
import com.nyx.nyxchat.TestNyxChatApplication
import com.nyx.nyxchat.domain.model.ThemeMode
import com.nyx.nyxchat.ui.theme.NyxDarkColors
import com.nyx.nyxchat.ui.theme.NyxLightColors
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** A notification takes its accent from the palette the user chose, on every channel. */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class)
class NotificationAccentTest {
    private val context: Application = RuntimeEnvironment.getApplication()

    @After
    fun tearDown() {
        NotificationAccent.set(ThemeMode.DEFAULT)
    }

    @Test
    fun `every channel colours its notifications with the accent of the chosen palette`() {
        mapOf(ThemeMode.DARK to NyxDarkColors, ThemeMode.LIGHT to NyxLightColors).forEach { (mode, palette) ->
            NotificationAccent.set(mode)

            NotificationChannelSpec.entries.forEach { spec ->
                val notification = spec.builder(context).setSmallIcon(R.drawable.logo).build()
                assertEquals("$mode ${spec.id}", palette.accent.toArgb(), notification.color)
            }
        }
    }

    @Test
    fun `the accent is dark, even on a light phone, until a choice is handed over`() {
        assertEquals(NyxDarkColors.accent.toArgb(), NotificationAccent.color())
    }
}
