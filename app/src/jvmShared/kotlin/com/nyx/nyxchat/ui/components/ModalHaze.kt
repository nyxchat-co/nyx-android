package com.nyx.nyxchat.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import dev.chrisbanes.haze.HazeState

/**
 * Counts the modals that are open so the app root can blur its content behind them. A modal sits in
 * its own window, so a blur source in the host window never reaches its panel; blurring the host
 * content itself does.
 */
@Stable
class ModalHazeHost {
    var openCount by mutableIntStateOf(0)
        private set

    fun open() {
        openCount++
    }

    fun close() {
        openCount--
    }
}

val LocalModalHaze = staticCompositionLocalOf<ModalHazeHost?> { null }

/**
 * Registers the calling modal with the app root, which blurs the whole app while any modal is
 * composed. A screen that blurs its own content passes `enabled = false`. Always null: the blur is
 * applied to the host, not drawn by the modal.
 */
@Composable
@Suppress("UNUSED_PARAMETER")
fun rememberModalHaze(explicit: HazeState?, enabled: Boolean = true): HazeState? {
    val host = LocalModalHaze.current
    DisposableEffect(host, enabled) {
        if (enabled) host?.open()
        onDispose { if (enabled) host?.close() }
    }
    return null
}
