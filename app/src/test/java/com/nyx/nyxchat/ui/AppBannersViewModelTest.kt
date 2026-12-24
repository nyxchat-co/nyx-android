package com.nyx.nyxchat.ui

import com.nyx.nyxchat.R
import com.nyx.nyxchat.domain.auth.AuthenticationStateManager
import com.nyx.nyxchat.domain.model.ConnectionIndicator
import com.nyx.nyxchat.domain.network.usecase.ObserveConnectionIndicatorUseCase
import com.nyx.nyxchat.domain.security.PresenceCheck
import com.nyx.nyxchat.ui.inapp.InAppNotifier
import com.nyx.nyxchat.util.MainDispatcherRule
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import java.util.concurrent.atomic.AtomicInteger

/** Unit tests for [AppBannersViewModel]: the notices of the session and the connection strip. */
@OptIn(ExperimentalCoroutinesApi::class)
class AppBannersViewModelTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule(UnconfinedTestDispatcher())

    private val naviaInitFailed = MutableStateFlow(false)
    private val authStateManager: AuthenticationStateManager = mock {
        on { naviaInitFailed } doReturn naviaInitFailed
    }
    private val unlockNotCounted = MutableSharedFlow<Unit>()
    private val presenceCheck: PresenceCheck = mock {
        on { unlockNotCounted } doReturn unlockNotCounted
    }
    private val notifier = InAppNotifier()

    private fun createViewModel(connectionIndicator: Flow<ConnectionIndicator> = MutableStateFlow(ConnectionIndicator.HIDDEN)): AppBannersViewModel {
        val observeConnectionIndicatorUseCase: ObserveConnectionIndicatorUseCase = mock()
        whenever(observeConnectionIndicatorUseCase()).thenReturn(connectionIndicator)

        return AppBannersViewModel(
            notifier = notifier,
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

        assertEquals(R.string.presence_unlock_not_counted, notifier.takeEarly()?.title?.res)
    }

    @Test
    fun `a failed Navia open stands until Navia opens`() = runTest {
        val viewModel = createViewModel()

        naviaInitFailed.value = true
        assertEquals(R.string.error_session_start_failed, viewModel.sessionFailure.value?.title?.res)

        naviaInitFailed.value = false
        assertNull(viewModel.sessionFailure.value)
    }

    @Test
    fun `the retry asks the session to open Navia again and takes the notice down`() = runTest {
        val viewModel = createViewModel()
        naviaInitFailed.value = true

        viewModel.sessionFailure.value?.action?.onClick?.invoke()

        verify(authStateManager).retryNaviaInitialization()
        assertNull(viewModel.sessionFailure.value)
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
