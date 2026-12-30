package com.nyx.nyxchat.ui.chat

import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.TextRange

internal enum class ComposerKey { SEND, NEW_LINE, EDIT_LAST, UNHANDLED }

/**
 * What a key does in the composer. Enter sends and Shift+Enter breaks the line, except while an input method is composing
 * text: the Enter that confirms a candidate belongs to it and never sends. Up in an empty composer edits the last message.
 */
internal fun composerKey(key: Key, shift: Boolean, otherModifier: Boolean, composing: Boolean, empty: Boolean): ComposerKey = when {
    otherModifier || composing -> ComposerKey.UNHANDLED
    key == Key.Enter || key == Key.NumPadEnter -> if (shift) ComposerKey.NEW_LINE else ComposerKey.SEND
    key == Key.DirectionUp && !shift && empty -> ComposerKey.EDIT_LAST
    else -> ComposerKey.UNHANDLED
}

fun Modifier.composerKeys(field: TextFieldState, canSend: Boolean, onSend: () -> Unit, onEditLast: () -> Unit, takesText: Boolean = true): Modifier = onPreviewKeyEvent { event ->
    if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
    when (composerKey(event.key, event.isShiftPressed, event.isCtrlPressed || event.isMetaPressed || event.isAltPressed, field.composition != null, field.text.isEmpty())) {
        ComposerKey.SEND -> {
            if (canSend) onSend()
            true
        }
        ComposerKey.NEW_LINE -> {
            if (takesText) {
                field.edit {
                    val start = selection.min
                    replace(start, selection.max, "\n")
                    selection = TextRange(start + 1)
                }
            }
            true
        }
        ComposerKey.EDIT_LAST -> {
            onEditLast()
            true
        }
        ComposerKey.UNHANDLED -> false
    }
}
