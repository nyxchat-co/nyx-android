package com.nyx.nyxchat.ui

import com.nyx.nyxchat.R
import com.nyx.nyxchat.domain.auth.AuthenticationStateManager
import com.nyx.nyxchat.domain.model.AppError
import com.nyx.nyxchat.domain.model.ConnectionIndicator
import com.nyx.nyxchat.domain.network.usecase.ObserveConnectionIndicatorUseCase
import com.nyx.nyxchat.domain.security.PresenceCheck
import com.nyx.nyxchat.ui.error.BannerMessage
import com.nyx.nyxchat.ui.error.ErrorEvent
import com.nyx.nyxchat.ui.error.ErrorHandler
import com.nyx.nyxchat.ui.error.QrErrorProvider
import com.nyx.nyxchat.ui.error.toBannerMessage
import com.nyx.nyxchat.util.MainDispatcherRule
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import java.util.concurrent.atomic.AtomicInteger

/** Unit tests for [AppBannersViewModel]: the error banner, its action, the Navia failure and the connection strip. */
@OptIn(ExperimentalCoroutinesApi::class)
class AppBannersViewModelTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule(UnconfinedTestDispatcher())

    private val naviaInitFailed = MutableStateFlow(false)
    private val authStateManager: AuthenticationStateManager = mock {
        on { naviaInitFailed } doReturn naviaInitFailed
    }
    private val errorEvents = MutableSharedFlow<ErrorEvent>()
    private val errorHandler: ErrorHandler = mock()
    private val unlockNotCounted = MutableSharedFlow<Unit>()
    private val presenceCheck: PresenceCheck = mock {
        on { unlockNotCounted } doReturn unlockNotCounted
    }

    private fun createViewModel(connectionIndicator: Flow<ConnectionIndicator> = MutableStateFlow(ConnectionIndicator.HIDDEN)): AppBannersViewModel {
        whenever(errorHandler.errorEvents).thenReturn(errorEvents)
        val qrErrorProvider: QrErrorProvider = mock()
        whenever(qrErrorProvider.qrErrors).thenReturn(emptyFlow())
        val observeConnectionIndicatorUseCase: ObserveConnectionIndicatorUseCase = mock()
        whenever(observeConnectionIndicatorUseCase()).thenReturn(connectionIndicator)

        return AppBannersViewModel(
            errorHandler = errorHandler,
            qrErrorProvider = qrErrorProvider,
            observeConnectionIndicatorUseCase = observeConnectionIndicatorUseCase,
            authStateManager = authStateManager,
            navigationHandler = mock(),
            presenceCheck = presenceCheck,
        )
    }

    @Test
    fun `an unlock the presence check could not save tells the user the deadline did not move`() = runTest {
        createViewModel()

        unlockNotCounted.emit(Unit)

        val shown = argumentCaptor<AppError>()
        verify(errorHandler).handleError(shown.capture(), anyOrNull(), anyOrNull())
        assertEquals(R.string.presence_unlock_not_counted, (shown.firstValue as AppError.ActionFailed).messageResId)
    }

    @Test
    fun `a failed Navia open shows a banner that stays and offers a retry`() = runTest {
        val viewModel = createViewModel()

        naviaInitFailed.value = true

        assertEquals(BannerMessage.Resource(R.string.error_session_start_failed), viewModel.errorMessage.value)
        assertNotNull(viewModel.errorAction.value)
        // No timer closes it: well past the longest banner it is still there
        advanceTimeBy(60_000)
        assertNotNull(viewModel.errorMessage.value)
    }

    @Test
    fun `the retry of the banner asks the session to open Navia again and closes the banner`() = runTest {
        val viewModel = createViewModel()
        naviaInitFailed.value = true

        viewModel.onErrorActionClicked()

        verify(authStateManager).retryNaviaInitialization()
        assertNull(viewModel.errorMessage.value)
        assertNull(viewModel.errorAction.value)
    }

    @Test
    fun `the banner goes when Navia opens`() = runTest {
        val viewModel = createViewModel()
        naviaInitFailed.value = true

        naviaInitFailed.value = false

        assertNull(viewModel.errorMessage.value)
    }

    @Test
    fun `an error with an action shows it, and an error without one shows none`() = runTest {
        val viewModel = createViewModel()
        var ran = false

        errorEvents.emit(ErrorEvent(AppError.NetworkError(), actionLabel = "Again", action = { ran = true }))
        assertEquals("Again", viewModel.errorAction.value?.label)
        viewModel.onErrorActionClicked()
        assertTrue(ran)

        errorEvents.emit(ErrorEvent(AppError.NetworkError()))
        assertNotNull(viewModel.errorMessage.value)
        assertNull(viewModel.errorAction.value)
    }

    @Test
    fun `a banner that comes later is not closed by the timer of the one before`() = runTest {
        val viewModel = createViewModel()
        errorEvents.emit(ErrorEvent(AppError.NetworkError()))
        advanceTimeBy(2_000)

        errorEvents.emit(ErrorEvent(AppError.GeneralError()))
        advanceTimeBy(2_000)

        // 4 s after the first, 2 s after the second
        assertNotNull(viewModel.errorMessage.value)
        advanceTimeBy(1_100)
        assertNull(viewModel.errorMessage.value)
    }

    @Test
    fun `the Navia banner comes back once an error banner on top of it has gone`() = runTest {
        val viewModel = createViewModel()
        naviaInitFailed.value = true

        errorEvents.emit(ErrorEvent(AppError.NetworkError()))
        assertEquals(AppError.NetworkError().toBannerMessage(), viewModel.errorMessage.value)
        advanceTimeBy(3_100)

        assertEquals(BannerMessage.Resource(R.string.error_session_start_failed), viewModel.errorMessage.value)
    }

    @Test
    fun `a strip raised before the screen stopped listening does not come back stale`() = runTest {
        // Given a strip that shows, as the real flow does: it starts hidden each time it is
        // collected, and shows only after the outage has lasted
        val collections = AtomicInteger()
        val viewModel = createViewModel(
            flow {
                emit(ConnectionIndicator.HIDDEN)
                if (collections.incrementAndGet() == 1) emit(ConnectionIndicator.CONNECTING)
                awaitCancellation()
            },
        )
        val first = backgroundScope.launch { viewModel.connectionIndicator.collect {} }
        runCurrent()
        assertEquals(ConnectionIndicator.CONNECTING, viewModel.connectionIndicator.value)

        // When the screen stops listening for longer than the sharing grace, then listens again
        first.cancel()
        advanceTimeBy(6_000)
        val seen = mutableListOf<ConnectionIndicator>()
        backgroundScope.launch { viewModel.connectionIndicator.collect { seen += it } }
        runCurrent()

        // Then the first reading is the hidden one, not the cached strip
        assertEquals(ConnectionIndicator.HIDDEN, seen.first())
    }
}
