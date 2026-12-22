package com.nyx.nyxchat.ui.security

import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.window.DialogWindowProvider
import com.nyx.nyxchat.R
import com.nyx.nyxchat.ui.inapp.LocalInAppNotifier
import com.nyx.nyxchat.ui.theme.NyxTheme
import com.nyx.nyxchat.ui.theme.setSystemBarAppearance

/**
 * Applies the screen security switch ([LocalScreenSecurity]) as FLAG_SECURE, and [TapjackProtection] to the window of the enclosing Compose
 * [androidx.compose.ui.window.Dialog].
 *
 * A Dialog gets its own window, so the flag set on MainActivity's window does not cover it and
 * its content would stay capturable, and an overlay could take its taps. Call this as the first
 * child of every Dialog content lambda. The touch protection applies whatever the switch says.
 *
 * It also sets the icons of the system bars to the palette the dialog is drawn in: a dialog that
 * covers the status bar, as the PIN prompt does, decides what the icons look like, and a window of
 * its own starts with white ones, which vanish on the light palette.
 */
@Composable
fun SecureDialogWindow() {
    val view = LocalView.current
    val isDark = NyxTheme.colors.isDark
    val notifier = LocalInAppNotifier.current
    val screenSecurity = LocalScreenSecurity.current
    SideEffect {
        val window = (view.parent as? DialogWindowProvider)?.window ?: return@SideEffect
        TapjackProtection.apply(window) { notifier.info(R.string.tapjack_obscured_notice) }
        window.setSystemBarAppearance(lightIcons = !isDark)
        window.applyScreenSecurity(screenSecurity)
        window.excludeFromAutofill()
    }
}
