package com.nyx.nyxchat.ui.base

import androidx.annotation.StringRes
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.nyx.nyxchat.domain.model.AppError
import com.nyx.nyxchat.ui.error.ErrorHandler
import com.nyx.nyxchat.ui.error.toAppError
import com.nyx.nyxchat.utils.logging.Logger
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject
import kotlin.coroutines.cancellation.CancellationException

/**
 * Base ViewModel that provides common error handling functionality.
 *
 * This abstract class serves as the foundation for all ViewModels in the application,
 * providing:
 * - Centralized error handling with automatic exception catching
 * - Coroutine exception handling
 * - State management helpers for async operations
 * - Integration with global error handling
 *
 * All ViewModels should extend this class to ensure consistent error handling
 * and state management patterns throughout the application.
 */
abstract class BaseViewModel : ViewModel() {
    companion object {
        private const val TAG = "BaseViewModel"
    }

    @Inject
    lateinit var globalErrorHandler: ErrorHandler

    private val _error = MutableStateFlow<AppError?>(null)
    val error: StateFlow<AppError?> = _error.asStateFlow()

    /**
     * CoroutineExceptionHandler that converts exceptions to AppError.
     *
     * Automatically catches any uncaught exceptions in coroutines launched
     * with this handler, converts them to user-friendly error messages and shows the banner:
     * work launched with it is something the user asked for.
     */
    protected val exceptionHandler =
        CoroutineExceptionHandler { _, throwable ->
            handleError(throwable)
        }

    /**
     * Launches a coroutine with automatic error handling.
     *
     * Any exceptions thrown within the coroutine will be caught and handled
     * by the [exceptionHandler], converting them to [AppError] instances.
     * A cancellation is re-thrown, a timeout of the work itself is an error.
     *
     * The banner is on by default, because most work launched here is the user's own action and a
     * failure nobody sees is the worst outcome. A loader that runs without the user asking (a list
     * read when a screen opens, a refresh) passes `showGlobalBanner = false` to say so.
     *
     * @param showGlobalBanner Whether to show global error banner on failure (default true)
     * @param onError Runs after a failure, before the banner, to put the screen's own state right
     *   (a loading flag, a disabled button); not called for a cancellation
     * @param block The suspend function to execute in the coroutine
     */
    protected fun launchWithErrorHandling(
        showGlobalBanner: Boolean = true,
        onError: (Throwable) -> Unit = {},
        block: suspend CoroutineScope.() -> Unit,
    ): Job = viewModelScope.launch {
        try {
            block()
        } catch (throwable: Throwable) {
            if (throwable.isCancellation) throw throwable
            // The hook puts a screen's own flag right; one that throws must not hide the banner
            try {
                onError(throwable)
            } catch (hookFailure: Exception) {
                Logger.w(TAG, "Error hook failed: ${hookFailure.javaClass.simpleName}")
            }
            handleError(throwable, showGlobalBanner)
        }
    }

    /**
     * Handles an error by converting it to AppError and updating the error state.
     *
     * This method:
     * 1. Converts the throwable to an [AppError]
     * 2. Updates the error state flow ([error]), for a screen that shows its own inline message
     * 3. Forwards the error to the global error handler, whose banner the app shows at the top,
     *    unless [showGlobalBanner] is off
     *
     * A cancellation is no failure, only a screen that has gone, so one a `catch (e: Exception)`
     * hands over is dropped here. A timeout is a failure.
     *
     * @param throwable The exception to handle
     */
    protected fun handleError(throwable: Throwable, showGlobalBanner: Boolean = true) {
        if (throwable.isCancellation) return
        val appError = throwable.toAppError()
        _error.value = appError

        // Only send to global error handler if banner should be shown
        if (showGlobalBanner && ::globalErrorHandler.isInitialized) {
            globalErrorHandler.handleError(appError)
        } else if (!showGlobalBanner) {
            // Log the error for debugging but don't show banner
            Logger.w(TAG, "Suppressed error banner: ${throwable.javaClass.simpleName}")
        }
    }

    /**
     * Tells the person about a failure of something they asked for, with the screen's own words
     * ([AppError.ActionFailed]) and, if the failure can be tried again, an [action] the banner
     * offers as its retry (its [actionLabel] defaults to the standard one).
     */
    protected fun showBanner(error: AppError, @StringRes actionLabel: Int? = null, action: (() -> Unit)? = null) {
        _error.value = error
        if (::globalErrorHandler.isInitialized) globalErrorHandler.handleError(error, actionLabel, action)
    }

    /**
     * Clears the current error state.
     *
     * Should be called when the error has been displayed or handled
     * to prevent showing the same error multiple times.
     */
    fun clearError() {
        _error.value = null
    }
}

/** Whether the coroutine was cancelled, as when its screen has gone. A timeout is a [CancellationException] too, but a failure. */
internal val Throwable.isCancellation: Boolean
    get() = this is CancellationException && this !is TimeoutCancellationException
