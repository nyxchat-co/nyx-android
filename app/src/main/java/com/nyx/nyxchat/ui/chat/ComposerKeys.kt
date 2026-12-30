package com.nyx.nyxchat.ui.chat

import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.ui.Modifier

/** Send is a button on the phone, and the keyboard's own Enter breaks the line. */
@Suppress("UnusedReceiverParameter", "UNUSED_PARAMETER")
fun Modifier.composerKeys(field: TextFieldState, canSend: Boolean, onSend: () -> Unit, onEditLast: () -> Unit, takesText: Boolean = true): Modifier = this
