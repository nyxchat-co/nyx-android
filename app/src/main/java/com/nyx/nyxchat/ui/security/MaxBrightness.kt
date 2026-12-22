package com.nyx.nyxchat.ui.security

import android.view.WindowManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.platform.LocalView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner

/**
 * Raises the brightness of this activity's window to the maximum while the surface is shown and
 * the app is started, so a code on screen is easy for another phone's camera. The system setting
 * stays untouched; the window value is restored when the surface leaves and when the app stops.
 */
@Composable
fun MaxBrightness() {
    val view = LocalView.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(view, lifecycle) {
        val window = view.context.findActivity()?.window
        var previous: Float? = null

        fun raise() {
            if (window == null || previous != null) return
            val attributes = window.attributes
            previous = attributes.screenBrightness
            attributes.screenBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_FULL
            window.attributes = attributes
        }

        fun restore() {
            val saved = previous ?: return
            previous = null
            val attributes = window?.attributes ?: return
            attributes.screenBrightness = saved
            window.attributes = attributes
        }

        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> raise()
                Lifecycle.Event.ON_STOP -> restore()
                else -> Unit
            }
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            restore()
        }
    }
}
