package com.nyx.nyxchat.ui

import com.nyx.nyxchat.domain.auth.AuthenticationStateManager
import com.nyx.nyxchat.domain.auth.SessionUsableCheck
import com.nyx.nyxchat.domain.onboarding.model.StartDestination
import com.nyx.nyxchat.domain.onboarding.usecase.GetStartDestinationUseCase
import com.nyx.nyxchat.domain.pay.PaywallRequests
import com.nyx.nyxchat.domain.security.PresenceCheck
import com.nyx.nyxchat.ui.navigation.NavigationHandler
import com.nyx.nyxchat.util.MainDispatcherRule
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

/**
 * Tests for the app's opening route and the setup flag that [NavigationViewModel] publishes.
 *
 * The flag matters beyond navigation: `WebSocketInitializer` connects, and `GlobalModalManager`
 * shows group invites, only once it is true. So each case pins both the route and what happened to
 * the flag, including a failed check, which leaves it alone.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class NavigationViewModelTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val getStartDestinationUseCase: GetStartDestinationUseCase = mock()
    private val authStateManager: AuthenticationStateManager = mock()
    private val navigationHandler: NavigationHandler = mock()
    private val presenceCheck: PresenceCheck = mock()
    private var sessionUsable = false
    private val sessionUsableCheck = SessionUsableCheck { sessionUsable }

    private fun viewModel() = NavigationViewModel(
        getStartDestinationUseCase = getStartDestinationUseCase,
        authStateManager = authStateManager,
        presenceCheck = presenceCheck,
        sessionUsableCheck = sessionUsableCheck,
        navigationHandler = navigationHandler,
        paywallRequests = PaywallRequests(),
    )

    @Test
    fun `finished setup opens at login and marks setup complete`() = runTest {
        // Given
        whenever(getStartDestinationUseCase()).thenReturn(
            GetStartDestinationUseCase.Result(destination = StartDestination.LOGIN),
        )

        // When
        val viewModel = viewModel()
        advanceUntilIdle()

        // Then
        assertEquals(Destinations.LOGIN, viewModel.startDestination.value)
        verify(authStateManager).setSetupCompletedState(true)
    }

    @Test
    fun `unfinished setup opens at welcome and marks setup incomplete`() = runTest {
        // Given
        whenever(getStartDestinationUseCase()).thenReturn(
            GetStartDestinationUseCase.Result(destination = StartDestination.WELCOME),
        )

        // When
        val viewModel = viewModel()
        advanceUntilIdle()

        // Then
        assertEquals(Destinations.WELCOME, viewModel.startDestination.value)
        verify(authStateManager).setSetupCompletedState(false)
    }

    @Test
    fun `failed start check opens at welcome and leaves the setup flag alone`() = runTest {
        // Given - an exception without a message: error is null, so only checkFailed marks it
        whenever(getStartDestinationUseCase()).thenReturn(
            GetStartDestinationUseCase.Result(
                destination = StartDestination.WELCOME,
                error = null,
                checkFailed = true,
            ),
        )

        // When
        val viewModel = viewModel()
        advanceUntilIdle()

        // Then
        assertEquals(Destinations.WELCOME, viewModel.startDestination.value)
        verify(authStateManager, never()).setSetupCompletedState(any())
    }

    @Test
    fun `a committed vault with a lost setup flag opens at login and marks setup complete`() = runTest {
        // Given - the use case's answer for a device whose vault is committed and whose flag is gone
        whenever(getStartDestinationUseCase()).thenReturn(
            GetStartDestinationUseCase.Result(destination = StartDestination.LOGIN, checkFailed = true),
        )

        // When
        val viewModel = viewModel()
        advanceUntilIdle()

        // Then - the PIN starts a session with Navia and the socket, which wait on this flag
        assertEquals(Destinations.LOGIN, viewModel.startDestination.value)
        verify(authStateManager).setSetupCompletedState(true)
    }

    @Test
    fun `start destination stays unset until the check answers`() = runTest {
        // Given
        whenever(getStartDestinationUseCase()).thenReturn(
            GetStartDestinationUseCase.Result(destination = StartDestination.LOGIN),
        )

        // When - constructed, but the launched check has not run yet
        val viewModel = viewModel()

        // Then - the NavHost keeps waiting rather than flashing a default route
        assertNull(viewModel.startDestination.value)
        verify(authStateManager, never()).setSetupCompletedState(any())
    }

    @Test
    fun `a presence erase keeps the start destination unset and never asks the use case`() = runTest {
        whenever(presenceCheck.isErasing).thenReturn(true)

        val viewModel = viewModel()
        advanceUntilIdle()

        assertNull(viewModel.startDestination.value)
        verify(getStartDestinationUseCase, never()).invoke()
        verify(authStateManager, never()).setSetupCompletedState(any())
    }

    @Test
    fun `an activity created anew over a usable session opens at home, a locked or closed one at login`() = runTest {
        // Given - a set-up install; the check answers whether this process holds a session inside its lock deadline
        whenever(getStartDestinationUseCase()).thenReturn(
            GetStartDestinationUseCase.Result(destination = StartDestination.LOGIN),
        )

        for ((usable, expected) in listOf(true to Destinations.HOME, false to Destinations.LOGIN)) {
            sessionUsable = usable

            // When - BACK finished the last activity, or a new task made one, and the user returns
            val viewModel = viewModel()
            advanceUntilIdle()

            // Then - only a usable session skips the PIN; a cold start or a session past its deadline asks for it
            assertEquals("usable=$usable", expected, viewModel.startDestination.value)
        }
    }

    @Test
    fun `a check that throws opens at login`() = runTest {
        whenever(getStartDestinationUseCase()).thenReturn(
            GetStartDestinationUseCase.Result(destination = StartDestination.LOGIN),
        )
        val throwing = SessionUsableCheck { error("clock unavailable") }

        val viewModel = NavigationViewModel(getStartDestinationUseCase, authStateManager, presenceCheck, throwing, navigationHandler, PaywallRequests())
        advanceUntilIdle()

        assertEquals(Destinations.LOGIN, viewModel.startDestination.value)
    }
}
