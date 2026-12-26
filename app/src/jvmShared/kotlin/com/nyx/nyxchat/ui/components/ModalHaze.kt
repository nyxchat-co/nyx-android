package com.nyx.nyxchat.ui.components

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.BlurredEdgeTreatment
import androidx.compose.ui.draw.blur
import androidx.compose.ui.unit.dp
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

/** Blurs this content while a modal of [host] is open. */
fun Modifier.blurBehindModals(host: ModalHazeHost): Modifier = if (host.openCount > 0) blur(20.dp, BlurredEdgeTreatment.Unbounded) else this

/** The content of a window other than the app's main one, blurred behind the modals it opens as the app root is behind its own. */
@Composable
fun ModalHazeWindow(content: @Composable BoxScope.() -> Unit) {
    val host = remember { ModalHazeHost() }
    CompositionLocalProvider(LocalModalHaze provides host) {
        Box(Modifier.fillMaxSize().blurBehindModals(host), content = content)
    }
}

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
