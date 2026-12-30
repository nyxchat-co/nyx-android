package com.nyx.nyxchat.ui.window

import androidx.compose.foundation.layout.BoxScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.window.DialogProperties
import com.nyx.nyxchat.ui.components.LocalModalLook
import com.nyx.nyxchat.ui.components.ModalHazeWindow
import com.nyx.nyxchat.ui.components.ModalLook
import com.nyx.nyxchat.ui.security.LocalPinStepUpPanel

private val WindowModalLook = ModalLook { dismissible ->
    DialogProperties(
        usePlatformDefaultWidth = false,
        dismissOnBackPress = dismissible,
        dismissOnClickOutside = false,
        // The modal draws the theme's scrim, and the dialog's own would darken it a second time
        scrimColor = Color.Transparent,
    )
}

/** The modals that [content] opens are panels in the middle of the window, over the content blurred behind them. */
@Composable
fun WindowModals(content: @Composable BoxScope.() -> Unit) {
    CompositionLocalProvider(
        LocalModalLook provides WindowModalLook,
        LocalPinStepUpPanel provides { prompt, current, subtitle -> PinStepUpPanel(prompt, current, subtitle) },
    ) {
        ModalHazeWindow(content)
    }
}
