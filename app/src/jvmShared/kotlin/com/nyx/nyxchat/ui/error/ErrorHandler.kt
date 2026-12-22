package com.nyx.nyxchat.ui.error

import com.nyx.nyxchat.constants.ErrorMessages
import com.nyx.nyxchat.domain.model.AppError
import com.nyx.nyxchat.domain.websocket.model.FrameTooLargeException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.receiveAsFlow
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Error event that represents an error to be shown to the user
 */
data class ErrorEvent(
    val error: AppError,
    val actionLabel: String? = null,
    val action: (() -> Unit)? = null,
)

/**
 * Global error handler that manages application-wide errors
 */
interface ErrorHandler {
    val errorEvents: Flow<ErrorEvent>

    fun handleError(
        error: AppError,
        actionLabel: String? = null,
        action: (() -> Unit)? = null,
    )

    fun handleError(
        throwable: Throwable,
        actionLabel: String? = null,
        action: (() -> Unit)? = null,
    )
}

/**
 * Implementation of ErrorHandler that uses channels to emit error events
 */
@Singleton
class ErrorHandlerImpl
@Inject
constructor() : ErrorHandler {
    private val _errorEvents = Channel<ErrorEvent>(Channel.BUFFERED)
    override val errorEvents: Flow<ErrorEvent> = _errorEvents.receiveAsFlow()

    override fun handleError(
        error: AppError,
        actionLabel: String?,
        action: (() -> Unit)?,
    ) {
        _errorEvents.trySend(ErrorEvent(error, actionLabel, action))
    }

    override fun handleError(
        throwable: Throwable,
        actionLabel: String?,
        action: (() -> Unit)?,
    ) {
        val appError = throwable.toAppError()
        handleError(appError, actionLabel, action)
    }
}

/**
 * Extension function to convert Throwable to AppError.
 *
 * An [AppError] passes through as itself, so [toBannerMessage] picks the localized key for its
 * real type (a `ValidationError` uses its `messageResId`). A UniFFI [InternalException], a Rust
 * panic, becomes an error named by its type alone, with none of Rust's text.
 */
fun Throwable.toAppError(): AppError = when (this) {
    is AppError -> this

    is java.net.UnknownHostException,
    is java.net.ConnectException,
    is java.net.SocketTimeoutException,
    ->
        AppError.NetworkError(
            message = "Network connection error. Please check your internet connection.",
            cause = this,
        )

    is SecurityException ->
        AppError.AuthenticationError(
            message = message ?: "Authentication failed",
            cause = this,
        )

    // Refused before the socket write for its size; the connection is fine, the message is not.
    is FrameTooLargeException ->
        AppError.ValidationError(
            message = "Message is too long",
            messageResId = ErrorMessages.Validation.MESSAGE_TOO_LONG,
            cause = this,
        )

    is IllegalArgumentException ->
        AppError.ValidationError(
            message = message ?: "Invalid input",
            cause = this,
        )

    else ->
        if (isRustPanic()) {
            AppError.UnknownError(message = javaClass.simpleName)
        } else {
            platformAppError(this) ?: AppError.UnknownError(
                message = message ?: "An unexpected error occurred",
                cause = this,
            )
        }
}

// A Rust panic caught at the FFI. Its message is Rust's own text, which can quote a DID, a key or a path, so
// the error is named by its type alone and carries no cause (an AppError prints it). Matched by name because
// the UniFFI class exists only where the navia bindings are on the classpath.
private fun Throwable.isRustPanic() = javaClass.name == "uniffi.navia_core.InternalException"
