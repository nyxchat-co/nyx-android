package com.nyx.nyxchat.ui.theme

import android.content.Context
import android.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.test.core.app.ApplicationProvider
import com.nyx.nyxchat.R
import com.nyx.nyxchat.TestNyxChatApplication
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The splash screen is black with a white logo on every phone and every Android version, whatever
 * the phone's night setting: before Android 12 and from it, the system draws it from the phone's
 * setting before the app can say which palette the user chose, and Dark, the default, is what Nyx
 * always showed. The window background, which only the app's own activity reads, follows the night
 * qualifier.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class)
class SplashColoursTest {

    private fun color(id: Int): Int = ApplicationProvider.getApplicationContext<Context>().getColor(id)

    private fun assertSplashIsDark() {
        assertEquals(Color.BLACK, color(R.color.nyx_splash_background))
        assertEquals(Color.WHITE, color(R.color.nyx_splash_logo))
    }

    @Test
    @Config(sdk = [30])
    fun `the splash is dark before Android 12 on a light phone`() = assertSplashIsDark()

    @Test
    @Config(sdk = [30], qualifiers = "night")
    fun `the splash is dark before Android 12 on a dark phone`() = assertSplashIsDark()

    @Test
    @Config(sdk = [31])
    fun `the splash is dark from Android 12 on a light phone`() = assertSplashIsDark()

    @Test
    @Config(sdk = [31], qualifiers = "night")
    fun `the splash is dark from Android 12 on a dark phone`() = assertSplashIsDark()

    @Test
    fun `the window background is the light palette's`() {
        assertEquals(NyxLightColors.background.toArgb(), color(R.color.nyx_window_background))
    }

    @Test
    @Config(qualifiers = "night")
    fun `the window background is the dark palette's in night`() {
        assertEquals(NyxDarkColors.background.toArgb(), color(R.color.nyx_window_background))
    }
}
