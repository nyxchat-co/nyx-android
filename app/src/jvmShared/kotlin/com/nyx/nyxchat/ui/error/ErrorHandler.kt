package com.nyx.nyxchat.ui.error

import androidx.annotation.StringRes
import com.nyx.nyxchat.R
import com.nyx.nyxchat.constants.ErrorMessages
import com.nyx.nyxchat.domain.model.AppError
import com.nyx.nyxchat.domain.websocket.model.FrameTooLargeException
import com.nyx.nyxchat.ui.inapp.InAppNotifier
import com.nyx.nyxchat.ui.inapp.NoticeAction
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Tells the person about an error raised anywhere in the app. [action] adds a button, named by
 * [actionLabel] or "Retry".
 */
interface ErrorHandler {
    fun handleError(
        error: AppError,
        @StringRes actionLabel: Int? = null,
        action: (() -> Unit)? = null,
    )

    fun handleError(
        throwable: Throwable,
        @StringRes actionLabel: Int? = null,
        action: (() -> Unit)? = null,
    )
}

/** Shows each error as a glass notice. One raised while the app is not in front shows only if the app is back within a few seconds ([InAppNotifier]). */
@Singleton
class ErrorHandlerImpl
@Inject
constructor(
    private val notifier: InAppNotifier,
) : ErrorHandler {
    override fun handleError(
        error: AppError,
        actionLabel: Int?,
        action: (() -> Unit)?,
    ) {
        notifier.show(error.toBannerMessage().toNotice(action?.let { NoticeAction(actionLabel ?: R.string.error_action_retry, it) }))
    }

    override fun handleError(
        throwable: Throwable,
        actionLabel: Int?,
        action: (() -> Unit)?,
    ) = handleError(throwable.toAppError(), actionLabel, action)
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
