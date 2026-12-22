package com.nyx.nyxchat.ui.attachmentviewer

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.view.Window
import android.view.WindowManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.nyx.nyxchat.ui.security.LocalScreenSecurity

/**
 * Keeps a view-once item out of every capture while the viewer shows it: the window is secure from
 * the moment this runs, for as long as the viewer is on screen. Returns what ends it, for the
 * composition's `onDispose`.
 *
 * The flag stays forced whatever the "Screen security" switch says. When the viewer ends, the window
 * goes back to the switch: [screenSecurity] says whether it is on and the flag is to stay.
 */
internal fun secureWhileViewed(window: Window?, viewOnce: Boolean, screenSecurity: () -> Boolean): () -> Unit {
    if (viewOnce) window?.setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE)
    return { if (viewOnce && !screenSecurity()) window?.clearFlags(WindowManager.LayoutParams.FLAG_SECURE) }
}

/**
 * The observer that ends the look when the screen leaves the foreground (`ON_STOP`). A turn of the
 * phone stops the screen as well and is not that: [changingConfigurations] says it is one.
 */
internal fun endLookWhenStopped(changingConfigurations: () -> Boolean, onStopped: () -> Unit): LifecycleEventObserver = LifecycleEventObserver { _, event ->
    if (event == Lifecycle.Event.ON_STOP && !changingConfigurations()) onStopped()
}

/**
 * A view-once item is out of every capture, debug builds included, for as long as it is on screen,
 * and the look ends when the screen leaves the foreground: a turn of the phone is not that.
 */
@Composable
internal fun ViewOnceGuard(viewOnce: Boolean, onStopped: () -> Unit) {
    val context = LocalContext.current
    val activity = remember(context) { context.findActivity() }
    val lifecycleOwner = LocalLifecycleOwner.current
    val screenSecurity by rememberUpdatedState(LocalScreenSecurity.current)
    val currentOnStopped by rememberUpdatedState(onStopped)
    DisposableEffect(viewOnce, activity) {
        val release = secureWhileViewed(activity?.window, viewOnce) { screenSecurity }
        onDispose(release)
    }
    DisposableEffect(lifecycleOwner, activity) {
        val observer = endLookWhenStopped(
            changingConfigurations = { activity?.isChangingConfigurations == true },
            onStopped = { currentOnStopped() },
        )
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
