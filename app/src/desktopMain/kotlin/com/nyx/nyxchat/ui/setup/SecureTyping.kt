package com.nyx.nyxchat.ui.setup

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.platform.LocalWindowInfo
import com.nyx.nyxchat.utils.logging.Logger
import com.sun.jna.Library
import com.sun.jna.Native
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.collectLatest

/**
 * macOS secure event input: while it is on, no other program reads what is typed. It holds for the whole system and is
 * counted, so every [enable] has its [disable].
 */
internal interface SecureInput {
    fun enable()
    fun disable()
}

/** Null where there is none, as on Windows and Linux. */
internal val LocalSecureInput = staticCompositionLocalOf<SecureInput?> { null }

internal fun systemSecureInput(os: String = System.getProperty("os.name")): SecureInput? = CarbonSecureInput.takeIf { os.startsWith("Mac") }

private object CarbonSecureInput : SecureInput {
    private interface Carbon : Library {
        fun EnableSecureEventInput(): Int

        fun DisableSecureEventInput(): Int
    }

    private val carbon: Carbon? by lazy {
        try {
            Native.load("Carbon", Carbon::class.java)
        } catch (e: LinkageError) {
            Logger.w("SecureInput", "Secure input is not available: ${e.javaClass.simpleName}")
            null
        }
    }

    override fun enable() {
        carbon?.EnableSecureEventInput()
    }

    override fun disable() {
        carbon?.DisableSecureEventInput()
    }
}

/**
 * Keeps [LocalSecureInput] on while [typing] and the window is the active one, and at no other time, or other programs would
 * lose their keys. The window is watched by a flow and not by recomposition, which a window out of sight may not get.
 */
@Composable
internal fun SecureTyping(typing: Boolean) {
    val input = LocalSecureInput.current ?: return
    val window = LocalWindowInfo.current
    LaunchedEffect(input, window, typing) {
        if (!typing) return@LaunchedEffect
        snapshotFlow { window.isWindowFocused }.collectLatest { active ->
            if (!active) return@collectLatest
            input.enable()
            try {
                awaitCancellation()
            } finally {
                input.disable()
            }
        }
    }
}
