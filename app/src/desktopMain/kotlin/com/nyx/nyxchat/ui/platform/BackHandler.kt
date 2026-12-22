package com.nyx.nyxchat.ui.platform

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.rememberUpdatedState

/** The screens that want Back, innermost last. The desktop has no back gesture; Escape asks the innermost one. */
object BackHandlers {
    private val handlers = mutableListOf<() -> Unit>()

    internal fun register(handler: () -> Unit) {
        handlers.add(handler)
    }

    internal fun unregister(handler: () -> Unit) {
        handlers.remove(handler)
    }

    /** Runs the innermost enabled handler; false when no screen is waiting for Back. */
    fun dispatch(): Boolean {
        val handler = handlers.lastOrNull() ?: return false
        handler()
        return true
    }
}

@Composable
fun BackHandler(enabled: Boolean = true, onBack: () -> Unit) {
    val current = rememberUpdatedState(onBack)
    DisposableEffect(enabled) {
        if (!enabled) return@DisposableEffect onDispose { }
        val handler = { current.value() }
        BackHandlers.register(handler)
        onDispose { BackHandlers.unregister(handler) }
    }
}

/** Escape closes this while it is [enabled]; Android has no such key, and its Back keeps the behaviour it had. */
@Composable
fun EscapeHandler(enabled: Boolean, onEscape: () -> Unit) = BackHandler(enabled, onEscape)
