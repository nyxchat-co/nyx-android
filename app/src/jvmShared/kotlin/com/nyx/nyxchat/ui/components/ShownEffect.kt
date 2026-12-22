package com.nyx.nyxchat.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.withResumed

/**
 * Calls [onShown] once [shown] is true and the screen is resumed, so an outcome counts as seen by
 * the user and not merely composed while the app sat in the background.
 */
@Composable
fun ShownWhenResumedEffect(shown: Boolean, onShown: () -> Unit) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(shown) {
        if (shown) {
            lifecycle.withResumed { }
            onShown()
        }
    }
}
