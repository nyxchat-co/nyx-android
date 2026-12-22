package com.nyx.nyxchat.ui.chat

import androidx.annotation.StringRes
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update

/**
 * What the parts of [ChatViewModel] share: the screen's state, the scope their work runs in, the
 * transient messages, and the error handling of the ViewModel's base class.
 */
internal class ChatSession(
    val conversationId: String,
    val scope: CoroutineScope,
    val state: MutableStateFlow<ChatUiState>,
    val exceptionHandler: CoroutineExceptionHandler,
    private val messages: MutableSharedFlow<Int>,
    private val onError: (Throwable, Boolean) -> Unit,
    private val launchGuarded: (Boolean, suspend CoroutineScope.() -> Unit) -> Unit,
) {
    /** The composer's text: the one place it is typed into, from which [ChatUiState.messageInput] is derived. */
    val input = TextFieldState()

    /** Puts [text] in the field, cursor at its end, and in [ChatUiState.messageInput] at once. */
    fun setInput(text: String) {
        state.update { it.copy(messageInput = text) }
        input.setTextAndPlaceCursorAtEnd(text)
    }

    fun showMessage(@StringRes message: Int) = messages.tryEmit(message)

    fun handleError(throwable: Throwable, showGlobalBanner: Boolean = true) = onError(throwable, showGlobalBanner)

    fun launchWithErrorHandling(showGlobalBanner: Boolean = true, block: suspend CoroutineScope.() -> Unit) = launchGuarded(showGlobalBanner, block)
}
