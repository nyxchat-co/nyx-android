package com.nyx.nyxchat.ui.security

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.os.Build
import android.view.View
import android.view.Window
import android.view.WindowManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.window.DialogWindowProvider
import java.util.WeakHashMap

/** The "Screen security" switch as the UI sees it; on where nothing provides it. */
val LocalScreenSecurity = staticCompositionLocalOf { true }

/** What decides the secure flag of one window: the switch, and the surfaces that need it whatever the switch says. */
private class CaptureState(var switchOn: Boolean = true, var holds: Int = 0)

private val captureStates = WeakHashMap<Window, CaptureState>()

private fun Window.captureState() = captureStates.getOrPut(this) { CaptureState() }

private fun Window.syncSecureFlag() {
    val state = captureState()
    if (state.switchOn || state.holds > 0) {
        setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE)
    } else {
        clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
    }
}

/**
 * Applies the switch to this window as `FLAG_SECURE`: the one flag that blocks screenshots and
 * screen recording and blanks the recents thumbnail. A surface that holds the window secure
 * (see [ProtectedSurface]) keeps the flag on whatever the switch says.
 */
fun Window.applyScreenSecurity(enabled: Boolean) {
    captureState().switchOn = enabled
    syncSecureFlag()
}

/** Keeps this window secure until the returned release runs, whatever the switch says. */
internal fun Window.holdSecure(): () -> Unit {
    val state = captureState()
    state.holds++
    syncSecureFlag()
    return {
        state.holds--
        syncSecureFlag()
    }
}

/** The system keeps no recents thumbnail of this activity, whatever the switch says (API 33+). */
fun Activity.hideRecentsThumbnail() {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) setRecentsScreenshotEnabled(false)
}

/** Keeps autofill services out of this window and everything in it. */
fun Window.excludeFromAutofill() {
    decorView.importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
}

/**
 * While it is in the composition, the window of the surface stays `FLAG_SECURE` whatever the
 * "Screen security" switch says: the PIN pad, a secret code, the backup phrase, an invite code, a
 * whistle thread. With [hidesFromAccessibility] a service that does not declare it handles
 * sensitive data (API 34+) does not see the surface either.
 */
@Composable
fun ProtectedSurface(hidesFromAccessibility: Boolean = false) {
    val view = LocalView.current
    DisposableEffect(view, hidesFromAccessibility) {
        val window = (view.parent as? DialogWindowProvider)?.window ?: view.context.findActivity()?.window
        val release = window?.holdSecure()
        val sensitive = hidesFromAccessibility && Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE
        if (sensitive && Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) view.setAccessibilityDataSensitive(View.ACCESSIBILITY_DATA_SENSITIVE_YES)
        onDispose {
            release?.invoke()
            if (sensitive && Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) view.setAccessibilityDataSensitive(View.ACCESSIBILITY_DATA_SENSITIVE_AUTO)
        }
    }
}

internal tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
