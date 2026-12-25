package com.nyx.nyxchat.ui.call

import androidx.activity.ComponentActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch

/**
 * Has a call's window [close] when its call is [ended] while the window is stopped. The composition stands still then, so its
 * own "call ended" would only start the next time the window is seen. A window that has not been shown yet stays: the state may
 * still hold the call before the one it opens for. A picture-in-picture window is not stopped.
 */
internal fun ComponentActivity.closeWhenEndedUnseen(ended: Flow<Boolean>, close: () -> Unit) {
    var hidden = false
    lifecycle.addObserver(
        LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> hidden = false
                Lifecycle.Event.ON_STOP -> hidden = !isChangingConfigurations
                else -> Unit
            }
        },
    )
    lifecycleScope.launch { ended.collect { if (it && hidden) close() } }
}
