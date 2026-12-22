package com.nyx.nyxchat.desktop.window

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Keeps the Nyx window hidden for the length of one share of a whole screen. [sharing] is true from the moment the share is asked for until
 * it ends, so a start that waits on the system's dialog keeps the window hidden, and one that fails brings it back. It also comes back when
 * no share was asked for within [startWaitMs]: a click that never reached the call must not leave the person with no window.
 */
internal class ScreenShareHiding(
    private val scope: CoroutineScope,
    private val sharing: Flow<Boolean>,
    private val settleMs: Long = SETTLE_MS,
    private val startWaitMs: Long = START_WAIT_MS,
) {
    private val mutableHidden = MutableStateFlow(false)
    val hidden: StateFlow<Boolean> = mutableHidden.asStateFlow()
    private var watch: Job? = null

    /** Hides the window and returns once the system has had time to take it off the screen. */
    suspend fun hide() {
        watch?.cancel()
        mutableHidden.value = true
        watch = scope.launch {
            if (withTimeoutOrNull(startWaitMs) { sharing.first { it } } != null) sharing.first { !it }
            mutableHidden.value = false
        }
        delay(settleMs)
    }

    fun show() {
        watch?.cancel()
        mutableHidden.value = false
    }

    companion object {
        const val SETTLE_MS = 400L
        const val START_WAIT_MS = 5_000L
    }
}
