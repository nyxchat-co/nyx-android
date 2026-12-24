package com.nyx.nyxchat.ui.theme

import android.app.ActivityManager
import android.graphics.drawable.ColorDrawable
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.core.view.WindowCompat
import com.nyx.nyxchat.TestNyxChatApplication
import com.nyx.nyxchat.domain.model.ThemeMode
import com.nyx.nyxchat.ui.ComposeSemanticsHost
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers

/** The theme turns a mode into a palette, and a change of mode reaches everything under it in place. */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class)
class ThemeApplicationTest {

    @Test
    fun `a composable shown with no theme reads the dark palette`() {
        var seen: NyxColors? = null
        ComposeSemanticsHost { seen = NyxTheme.colors }.use { assertSame(NyxDarkColors, seen) }
    }

    @Test
    fun `the default mode is dark on a light phone, in the Material scheme too`() {
        var nyx: NyxColors? = null
        var background: Color? = null
        ComposeSemanticsHost {
            MyApplicationTheme {
                nyx = NyxTheme.colors
                background = MaterialTheme.colorScheme.background
            }
        }.use {
            assertSame(NyxDarkColors, nyx)
            assertEquals(NyxDarkColors.background, background)
        }
    }

    @Test
    fun `a change of mode recomposes the palette in place, with the same activity`() {
        var mode by mutableStateOf(ThemeMode.DARK)
        var nyx: NyxColors? = null
        var scheme: Color? = null
        var onScheme: Color? = null
        ComposeSemanticsHost {
            MyApplicationTheme(themeMode = mode) {
                nyx = NyxTheme.colors
                scheme = MaterialTheme.colorScheme.background
                onScheme = MaterialTheme.colorScheme.onBackground
            }
        }.use { host ->
            val activity = host.view.context

            mode = ThemeMode.LIGHT
            host.settle()

            assertSame(NyxLightColors, nyx)
            assertEquals(NyxLightColors.background, scheme)
            assertEquals(NyxLightColors.content, onScheme)
            assertSame("the activity is not recreated", activity, host.view.context)

            mode = ThemeMode.DARK
            host.settle()

            assertSame(NyxDarkColors, nyx)
            assertEquals(NyxDarkColors.background, scheme)
        }
    }

    @Test
    fun `the window background follows the palette`() {
        var mode by mutableStateOf(ThemeMode.LIGHT)
        ComposeSemanticsHost { ApplyWindowTheme(mode) }.use { host ->
            val window = (host.view.context as ComponentActivity).window
            assertEquals(NyxLightColors.background.toArgb(), (window.decorView.background as ColorDrawable).color)

            mode = ThemeMode.DARK
            host.settle()

            assertEquals(NyxDarkColors.background.toArgb(), (window.decorView.background as ColorDrawable).color)
        }
    }

    @Test
    fun `the blank recents card and its bars take the palette's background`() {
        var mode by mutableStateOf(ThemeMode.LIGHT)
        ComposeSemanticsHost { ApplyWindowTheme(mode) }.use { host ->
            val activity = host.view.context as ComponentActivity
            fun colours() = ReflectionHelpers.getField<ActivityManager.TaskDescription>(activity, "mTaskDescription")
                .run { listOf(backgroundColor, statusBarColor, navigationBarColor) }
            assertEquals(List(3) { NyxLightColors.background.toArgb() }, colours())

            mode = ThemeMode.DARK
            host.settle()

            assertEquals(List(3) { NyxDarkColors.background.toArgb() }, colours())
        }
    }

    @Test
    fun `the system bar icons follow the palette, dark on light and white on dark`() {
        var mode by mutableStateOf(ThemeMode.LIGHT)
        ComposeSemanticsHost { ApplyWindowTheme(mode) }.use { host ->
            val window = (host.view.context as ComponentActivity).window
            val controller = WindowCompat.getInsetsController(window, window.decorView)
            assertTrue("light: status bar icons are dark", controller.isAppearanceLightStatusBars)
            assertTrue("light: navigation bar icons are dark", controller.isAppearanceLightNavigationBars)

            mode = ThemeMode.DARK
            host.settle()

            assertFalse("dark: status bar icons are white", controller.isAppearanceLightStatusBars)
            assertFalse("dark: navigation bar icons are white", controller.isAppearanceLightNavigationBars)
        }
    }

    @Test
    fun `the bars are drawn over by the content, and the display cutout mode is not changed`() {
        ComposeSemanticsHost { ApplyWindowTheme(ThemeMode.LIGHT) }.use { host ->
            val window = (host.view.context as ComponentActivity).window
            assertEquals(android.graphics.Color.TRANSPARENT, window.statusBarColor)
            assertEquals(android.graphics.Color.TRANSPARENT, window.navigationBarColor)
            assertEquals(
                "a side cutout still letterboxes the window in landscape",
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_DEFAULT,
                window.attributes.layoutInDisplayCutoutMode,
            )
        }
    }

    @Test
    fun `the choice is handed to AppCompat as night yes, night no or follow system`() {
        val before = AppCompatDelegate.getDefaultNightMode()
        try {
            NightMode.apply(ThemeMode.DARK)
            assertEquals(AppCompatDelegate.MODE_NIGHT_YES, AppCompatDelegate.getDefaultNightMode())
            NightMode.apply(ThemeMode.LIGHT)
            assertEquals(AppCompatDelegate.MODE_NIGHT_NO, AppCompatDelegate.getDefaultNightMode())
            NightMode.apply(ThemeMode.SYSTEM)
            assertEquals(AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM, AppCompatDelegate.getDefaultNightMode())
        } finally {
            AppCompatDelegate.setDefaultNightMode(before)
        }
    }

    @Test
    fun `System follows a light phone`() {
        var nyx: NyxColors? = null
        ComposeSemanticsHost { MyApplicationTheme(themeMode = ThemeMode.SYSTEM) { nyx = NyxTheme.colors } }.use {
            assertSame(NyxLightColors, nyx)
        }
    }

    @Test
    @Config(qualifiers = "night")
    fun `System follows a dark phone, and Light and Dark ignore it`() {
        val seen = mutableMapOf<ThemeMode, NyxColors>()
        ThemeMode.entries.forEach { mode ->
            ComposeSemanticsHost { MyApplicationTheme(themeMode = mode) { seen[mode] = NyxTheme.colors } }.use { }
        }

        assertSame(NyxDarkColors, seen[ThemeMode.SYSTEM])
        assertSame(NyxLightColors, seen[ThemeMode.LIGHT])
        assertSame(NyxDarkColors, seen[ThemeMode.DARK])
    }
}
