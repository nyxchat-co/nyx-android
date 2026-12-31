package com.nyx.nyxchat.ui.window

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.Popup
import com.nyx.nyxchat.ui.components.LocalModalHaze
import com.nyx.nyxchat.ui.components.LocalModalLook
import com.nyx.nyxchat.ui.components.ModalHazeWindow
import com.nyx.nyxchat.ui.components.ModalLook
import com.nyx.nyxchat.ui.security.LocalPinStepUpPanel
import com.nyx.nyxchat.ui.setup.LocalSecureInput
import com.nyx.nyxchat.ui.setup.systemSecureInput
import com.nyx.nyxchat.ui.theme.NyxTheme

private val WindowModalLook = ModalLook { dismissible ->
    DialogProperties(
        usePlatformDefaultWidth = false,
        dismissOnBackPress = dismissible,
        dismissOnClickOutside = false,
        // The modal draws the theme's scrim, and the dialog's own would darken it a second time
        scrimColor = Color.Transparent,
    )
}

/**
 * [content] above whatever modal is open: a modal blurs the window under it, and what is drawn there cannot be read.
 * A popup opened after the modal lies over it.
 */
@Composable
fun AboveModals(content: @Composable () -> Unit) {
    val open = LocalModalHaze.current?.openCount ?: 0
    // A further modal needs a popup of its own, over that one
    if (open > 0) key(open) { Popup(alignment = Alignment.TopCenter) { content() } } else content()
}

/** The modals that [content] opens are panels in the middle of the window, over the content blurred behind them. */
@Composable
fun WindowModals(content: @Composable BoxScope.() -> Unit) {
    CompositionLocalProvider(
        // No Surface stands under the window to set it, and a text that names no colour would be black
        LocalContentColor provides NyxTheme.colors.content,
        LocalModalLook provides WindowModalLook,
        // Here with the PIN panel, so every window that asks for a PIN types it in private
        LocalSecureInput provides remember { systemSecureInput() },
        LocalPinStepUpPanel provides { prompt, current, subtitle -> PinStepUpPanel(prompt, current, subtitle) },
    ) {
        // The blur fades out at the edges of the window, onto this
        Box(Modifier.fillMaxSize().background(NyxTheme.colors.background)) { ModalHazeWindow(content) }
    }
}
