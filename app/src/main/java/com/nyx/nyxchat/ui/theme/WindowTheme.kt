package com.nyx.nyxchat.ui.theme

import android.app.ActivityManager
import android.graphics.drawable.ColorDrawable
import android.os.Build
import android.view.Window
import androidx.activity.ComponentActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.core.view.WindowCompat
import com.nyx.nyxchat.domain.model.ThemeMode
import android.graphics.Color as AndroidColor

/**
 * Moves the window to the palette [themeMode] names, at each change: the window background (what
 * shows before the first frame and in the recents cover) and the system bars with their icons. It
 * belongs to an activity's own content, next to [MyApplicationTheme], not inside it: a theme drawn
 * in a dialog or a preview must not repaint the window it sits in.
 */
@Composable
fun ApplyWindowTheme(themeMode: ThemeMode) {
    LocalConfiguration.current
    val colors = nyxColorsFor(themeMode)
    val activity = LocalContext.current.findComponentActivity()
    SideEffect {
        activity?.applyWindowTheme(colors)
    }
}

/**
 * Paints what is outside Compose in [colors]: the window background, and system bars, drawn over
 * by the app's content, whose icons are light on the dark palette and dark on the light one. The
 * window is set up as it always was (content under the bars, no change to how a display cutout is
 * handled), only the bars' colours and icons follow the palette. Safe to call again for each
 * change of palette; the activity is not recreated.
 */
@Suppress("DEPRECATION")
fun ComponentActivity.applyWindowTheme(colors: NyxColors) {
    window.setBackgroundDrawable(ColorDrawable(colors.background.toArgb()))
    WindowCompat.setDecorFitsSystemWindows(window, false)
    window.statusBarColor = AndroidColor.TRANSPARENT
    window.navigationBarColor = AndroidColor.TRANSPARENT
    window.setSystemBarAppearance(lightIcons = !colors.isDark)
    paintRecentsCover(colors.background.toArgb())
}

/**
 * With FLAG_SECURE the recents card is a blank page the system draws from the task's colours, and
 * its bars keep the theme's: where edge to edge is enforced, `window.statusBarColor` is ignored.
 */
private fun ComponentActivity.paintRecentsCover(background: Int) {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
    setTaskDescription(
        ActivityManager.TaskDescription.Builder()
            .setBackgroundColor(background)
            .setStatusBarColor(background)
            .setNavigationBarColor(background)
            .build(),
    )
}

/**
 * Sets the icons of the status bar and the navigation bar of this window: dark ones when
 * [lightIcons] is true, for a light background, white ones otherwise.
 */
fun Window.setSystemBarAppearance(lightIcons: Boolean) {
    WindowCompat.getInsetsController(this, decorView).apply {
        isAppearanceLightStatusBars = lightIcons
        isAppearanceLightNavigationBars = lightIcons
    }
}

private tailrec fun android.content.Context.findComponentActivity(): ComponentActivity? = when (this) {
    is ComponentActivity -> this
    is android.content.ContextWrapper -> baseContext.findComponentActivity()
    else -> null
}

/**
 * Hands the user's choice to AppCompat, which resolves the day or night variant of the resources
 * an activity is built from (its theme, the splash screen's colours). Called once, as the process
 * starts and before any activity exists: setting it with one on screen would recreate it, and a
 * change made in the app is applied by [MyApplicationTheme] and [ApplyWindowTheme] without that.
 */
object NightMode {
    fun apply(mode: ThemeMode) {
        AppCompatDelegate.setDefaultNightMode(
            when (mode) {
                ThemeMode.DARK -> AppCompatDelegate.MODE_NIGHT_YES
                ThemeMode.LIGHT -> AppCompatDelegate.MODE_NIGHT_NO
                ThemeMode.SYSTEM -> AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM
            },
        )
    }
}
