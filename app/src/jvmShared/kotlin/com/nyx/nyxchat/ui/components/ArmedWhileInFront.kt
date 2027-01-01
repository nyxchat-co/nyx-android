package com.nyx.nyxchat.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.lifecycle.compose.LifecycleResumeEffect
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * For a sheet that comes up unasked, perhaps under a finger that is on something else: [onArmed] hears true a second after the
 * sheet comes to the front, and false as soon as it leaves it, as a dialog over it takes the focus, a call screen or the
 * phone's lock the resume. A window that gets its focus late, or never, arms a second after whichever came last. Compose it
 * inside the sheet and let nothing on the sheet or beside it act while it is not armed.
 */
@Composable
internal fun ArmedWhileInFront(focused: Boolean, onArmed: (Boolean) -> Unit) {
    val scope = rememberCoroutineScope()
    LifecycleResumeEffect(focused) {
        val arming = scope.launch {
            delay(ARMED_AFTER_MS)
            onArmed(true)
        }
        onPauseOrDispose {
            arming.cancel()
            onArmed(false)
        }
    }
}

private const val ARMED_AFTER_MS = 1_000L
