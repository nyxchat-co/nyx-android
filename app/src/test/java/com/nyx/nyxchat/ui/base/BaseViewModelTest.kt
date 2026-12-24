package com.nyx.nyxchat.ui.base

import android.util.Log
import androidx.lifecycle.viewModelScope
import com.nyx.nyxchat.domain.model.AppError
import com.nyx.nyxchat.ui.error.ErrorEvent
import com.nyx.nyxchat.ui.error.ErrorHandler
import com.nyx.nyxchat.ui.error.toAppError
import com.nyx.nyxchat.util.LogCapture
import com.nyx.nyxchat.util.MainDispatcherRule
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/**
 * Unit tests for [BaseViewModel]'s error handling.
 *
 * Pinned here: a failure of work the user asked for reaches the banner by default, and a loader
 * that opts out says so; a failure whose banner is suppressed is logged by its type only (anything
 * a subclass launches can fail with a Navia error, whose text can quote DIDs, and a debug build
 * prints an attached throwable unsanitised); the `onError` hook runs before the banner and never
 * for a cancellation.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class BaseViewModelTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private class FailingViewModel(private val failure: Exception) : BaseViewModel() {
        fun run() = launchWithErrorHandling { throw failure }

        fun runQuietly() = launchWithErrorHandling(showGlobalBanner = false) { throw failure }

        fun runWithHook(onError: (Throwable) -> Unit) = launchWithErrorHandling(onError = onError) { throw failure }

        fun runUntilCancelled(started: CompletableDeferred<Unit>, onError: (Throwable) -> Unit) = launchWithErrorHandling(onError = onError) {
            started.complete(Unit)
            awaitCancellation()
        }

        fun runWithLastResortHandler() {
            viewModelScope.launch(exceptionHandler) { throw failure }
        }

        fun report(caught: Throwable) = handleError(caught)

        fun cancelScreenScope() = viewModelScope.cancel()
    }

    /** The banner's feed: what the screen sees is what the view model hands it. */
    private class RecordingErrorHandler : ErrorHandler {
        val shown = mutableListOf<AppError>()
        override val errorEvents: Flow<ErrorEvent> = emptyFlow()

        override fun handleError(error: AppError, actionLabel: String?, action: (() -> Unit)?) {
            shown += error
        }

        override fun handleError(throwable: Throwable, actionLabel: String?, action: (() -> Unit)?) {
            handleError(throwable.toAppError(), actionLabel, action)
        }
    }

    private fun viewModelWith(handler: ErrorHandler, failure: Exception = IllegalStateException("boom")) = FailingViewModel(failure).also { it.globalErrorHandler = handler }

    @Test
    fun `a failure of launched work reaches the banner by default`() = runTest {
        // Given a view model whose work fails and a banner feed
        val handler = RecordingErrorHandler()
        val viewModel = viewModelWith(handler)

        // When
        viewModel.run()
        advanceUntilIdle()

        // Then the user is told, and the error state holds it for a screen with an inline message
        assertEquals(1, handler.shown.size)
        assertNotNull(viewModel.error.value)
    }

    @Test
    fun `a loader that opts out shows no banner but still records the error`() = runTest {
        val handler = RecordingErrorHandler()
        val viewModel = viewModelWith(handler)

        viewModel.runQuietly()
        advanceUntilIdle()

        assertTrue("A silent loader raised a banner: ${handler.shown}", handler.shown.isEmpty())
        assertNotNull(viewModel.error.value)
    }

    @Test
    fun `a cancellation a catch-all handed over is no error, a timeout is`() = runTest {
        val handler = RecordingErrorHandler()
        val viewModel = viewModelWith(handler)

        viewModel.report(CancellationException("the screen is gone"))
        assertTrue(handler.shown.isEmpty())
        assertNull(viewModel.error.value)

        viewModel.report(runCatching { withTimeout(1) { awaitCancellation() } }.exceptionOrNull()!!)
        assertEquals(1, handler.shown.size)
    }

    @Test
    fun `an uncaught failure of work with the last-resort handler reaches the banner`() = runTest {
        val handler = RecordingErrorHandler()
        val viewModel = viewModelWith(handler)

        viewModel.runWithLastResortHandler()
        advanceUntilIdle()

        assertEquals(1, handler.shown.size)
    }

    @Test
    fun `the error hook runs on a failure before the banner, so a stuck flag is put right`() = runTest {
        val order = mutableListOf<String>()
        val handler = object : ErrorHandler by RecordingErrorHandler() {
            override fun handleError(error: AppError, actionLabel: String?, action: (() -> Unit)?) {
                order += "banner"
            }
        }
        val viewModel = viewModelWith(handler)

        viewModel.runWithHook { order += "hook" }
        advanceUntilIdle()

        assertEquals(listOf("hook", "banner"), order)
    }

    @Test
    fun `the banner still shows when the error hook itself throws`() = runTest {
        val handler = RecordingErrorHandler()
        val viewModel = viewModelWith(handler)

        viewModel.runWithHook { throw IllegalStateException("hook") }
        advanceUntilIdle()

        assertEquals(1, handler.shown.size)
    }

    @Test
    fun `a cancelled screen scope is no failure, so no hook and no banner`() = runTest {
        val handler = RecordingErrorHandler()
        val viewModel = viewModelWith(handler)
        var hookRan = false
        val started = CompletableDeferred<Unit>()
        viewModel.runUntilCancelled(started) { hookRan = true }
        advanceUntilIdle()
        assertTrue(started.isCompleted)

        viewModel.cancelScreenScope()
        advanceUntilIdle()

        assertTrue("The hook ran for a cancellation", !hookRan)
        assertTrue(handler.shown.isEmpty())
        assertNull(viewModel.error.value)
    }

    @Test
    fun `no log line of a suppressed failure carries a DID, Navia's text or a throwable`() = runTest {
        // Given work that fails with Navia text naming a DID
        val viewModel = viewModelWith(
            RecordingErrorHandler(),
            IllegalStateException("Packing error: unknown recipient did:key:zRecipient000"),
        )

        LogCapture().use { log ->
            // When
            viewModel.runQuietly()
            advanceUntilIdle()

            // Then
            val warnings = log.lines("BaseViewModel", Log.WARN)
            assertEquals(listOf("Suppressed error banner: IllegalStateException"), warnings.map { it.msg })
            assertTrue("Expected no throwable on $warnings", warnings.all { it.throwable == null })
        }
    }
}
