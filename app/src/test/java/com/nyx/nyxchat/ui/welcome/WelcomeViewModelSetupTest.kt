package com.nyx.nyxchat.ui.welcome

import androidx.lifecycle.SavedStateHandle
import com.nyx.nyxchat.domain.language.usecase.GetAvailableLanguagesUseCase
import com.nyx.nyxchat.domain.language.usecase.SetLanguageUseCase
import com.nyx.nyxchat.domain.onboarding.model.StartDestination
import com.nyx.nyxchat.domain.onboarding.usecase.GetStartDestinationUseCase
import com.nyx.nyxchat.ui.Destinations
import com.nyx.nyxchat.ui.error.ErrorHandler
import com.nyx.nyxchat.util.MainDispatcherRule
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.mockito.kotlin.mock
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.whenever

/**
 * Tests for where [WelcomeViewModel.onSetupClicked] sends the user.
 *
 * [WelcomeViewModelTest] is ignored as a whole, so these cases keep the [StartDestination] to
 * route mapping and the cancellation rethrow under test. Both use cases are stubbed before the
 * ViewModel is built, because its `init` loads the languages straight away.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class WelcomeViewModelSetupTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val getStartDestinationUseCase: GetStartDestinationUseCase = mock()
    private val getAvailableLanguagesUseCase: GetAvailableLanguagesUseCase = mock()
    private val setLanguageUseCase: SetLanguageUseCase = mock()
    private val savedStateHandle: SavedStateHandle = mock()
    private val errorHandler: ErrorHandler = mock()

    private suspend fun viewModel(): WelcomeViewModel {
        whenever(getAvailableLanguagesUseCase()).thenReturn(
            GetAvailableLanguagesUseCase.Result.Success(emptyList()),
        )
        return WelcomeViewModel(
            getStartDestinationUseCase = getStartDestinationUseCase,
            getAvailableLanguagesUseCase = getAvailableLanguagesUseCase,
            setLanguageUseCase = setLanguageUseCase,
            savedStateHandle = savedStateHandle,
        ).also { it.globalErrorHandler = errorHandler }
    }

    @Test
    fun `finished onboarding sends setup to login`() = runTest {
        // Given
        whenever(getStartDestinationUseCase()).thenReturn(
            GetStartDestinationUseCase.Result(destination = StartDestination.LOGIN),
        )
        val viewModel = viewModel()

        // When
        viewModel.onSetupClicked()
        advanceUntilIdle()

        // Then
        val state = viewModel.uiState.value
        assertEquals(Destinations.LOGIN, state.navigationDestination)
        assertTrue(state.shouldNavigateToSetup)
        assertFalse(state.isLoading)
        assertNull(viewModel.error.value)
    }

    @Test
    fun `unfinished onboarding sends setup to pin set-up`() = runTest {
        // Given
        whenever(getStartDestinationUseCase()).thenReturn(
            GetStartDestinationUseCase.Result(destination = StartDestination.WELCOME),
        )
        val viewModel = viewModel()

        // When
        viewModel.onSetupClicked()
        advanceUntilIdle()

        // Then
        val state = viewModel.uiState.value
        assertEquals(Destinations.PIN_CODE_SET_UP, state.navigationDestination)
        assertTrue(state.shouldNavigateToSetup)
        assertFalse(state.isLoading)
        assertNull(viewModel.error.value)
    }

    @Test
    fun `cancellation is rethrown rather than handled as a failed check`() = runTest {
        // Given
        whenever(getStartDestinationUseCase()).thenThrow(CancellationException("screen closed"))
        val viewModel = viewModel()

        // When
        viewModel.onSetupClicked()
        advanceUntilIdle()

        // Then - no fallback navigation and no error: the catch-all branch never ran
        val state = viewModel.uiState.value
        assertNull(state.navigationDestination)
        assertFalse(state.shouldNavigateToSetup)
        assertNull(viewModel.error.value)
        verifyNoInteractions(errorHandler)
    }
}
