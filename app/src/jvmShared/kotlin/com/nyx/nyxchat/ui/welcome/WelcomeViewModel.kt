package com.nyx.nyxchat.ui.welcome

import androidx.lifecycle.SavedStateHandle
import com.nyx.nyxchat.domain.language.usecase.GetAvailableLanguagesUseCase
import com.nyx.nyxchat.domain.language.usecase.SetLanguageUseCase
import com.nyx.nyxchat.domain.model.Language
import com.nyx.nyxchat.domain.onboarding.model.StartDestination
import com.nyx.nyxchat.domain.onboarding.usecase.GetStartDestinationUseCase
import com.nyx.nyxchat.ui.Destinations
import com.nyx.nyxchat.ui.base.BaseViewModel
import com.nyx.nyxchat.utils.logging.Logger
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import javax.inject.Inject

data class WelcomeUiState(
    val isLoading: Boolean = false,
    val shouldNavigateToSetup: Boolean = false,
    val navigationDestination: String? = null,
    val showLanguageModal: Boolean = false,
    val availableLanguages: List<Language> = emptyList(),
    val currentLanguage: Language? = null,
)

/**
 * ViewModel for the Welcome screen following clean architecture patterns.
 *
 * Handles:
 * - Welcome screen state management
 * - Navigation decisions
 * - Initial app state validation
 * - Language selection and modal management
 */
@HiltViewModel
class WelcomeViewModel
@Inject
constructor(
    private val getStartDestinationUseCase: GetStartDestinationUseCase,
    private val getAvailableLanguagesUseCase: GetAvailableLanguagesUseCase,
    private val setLanguageUseCase: SetLanguageUseCase,
    private val savedStateHandle: SavedStateHandle,
) : BaseViewModel() {

    companion object {
        private const val TAG = "WelcomeViewModel"
        private const val KEY_SELECTED_LANGUAGE = "selected_language_code"
    }
    private val _uiState = MutableStateFlow(WelcomeUiState())
    val uiState: StateFlow<WelcomeUiState> = _uiState.asStateFlow()

    init {
        loadLanguages()
    }

    /**
     * Handles the user tapping "Set up" button.
     * Determines the appropriate destination based on app state.
     */
    fun onSetupClicked() {
        launchWithErrorHandling(showGlobalBanner = true) {
            _uiState.value = _uiState.value.copy(isLoading = true)

            try {
                val result = getStartDestinationUseCase()

                // The setup goes on whatever the check came to, so its failure is not the person's to act on
                if (result.error != null) {
                    handleError(Exception(result.error), showGlobalBanner = false)
                }

                val destination =
                    when (result.destination) {
                        // LOGIN: onboarding already finished on this device, so unlock instead of setting up again.
                        StartDestination.LOGIN -> Destinations.LOGIN
                        StartDestination.WELCOME -> Destinations.PIN_CODE_SET_UP
                        StartDestination.CLEAR_APP_DATA -> Destinations.CLEAR_APP_DATA
                    }

                _uiState.value =
                    _uiState.value.copy(
                        isLoading = false,
                        shouldNavigateToSetup = true,
                        navigationDestination = destination,
                    )
            } catch (e: CancellationException) {
                // A cancelled scope is not a failed setup check; let launchWithErrorHandling rethrow it
                throw e
            } catch (e: Exception) {
                _uiState.value =
                    _uiState.value.copy(
                        isLoading = false,
                        shouldNavigateToSetup = true,
                        navigationDestination = Destinations.PIN_CODE_SET_UP,
                    )
                handleError(e, showGlobalBanner = false)
            }
        }
    }

    /**
     * Resets navigation state after navigation is complete.
     */
    fun onNavigationHandled() {
        _uiState.value =
            _uiState.value.copy(
                shouldNavigateToSetup = false,
                navigationDestination = null,
            )
    }

    /**
     * Clears any UI-specific errors.
     */
    fun clearUiError() {
        clearError()
    }

    /**
     * Shows the language selection modal
     */
    fun onLanguageButtonClicked() {
        _uiState.value = _uiState.value.copy(showLanguageModal = true)
    }

    /**
     * Hides the language selection modal
     */
    fun onLanguageModalDismissed() {
        _uiState.value = _uiState.value.copy(showLanguageModal = false)
    }

    /**
     * Handles language selection with proper state management
     */
    fun onLanguageSelected(languageCode: String) {
        launchWithErrorHandling {
            // Save to SavedState IMMEDIATELY before activity recreation
            savedStateHandle[KEY_SELECTED_LANGUAGE] = languageCode

            // Update UI state immediately
            val updatedLanguages = _uiState.value.availableLanguages.map { lang ->
                lang.copy(isSelected = lang.code == languageCode)
            }
            val newCurrentLanguage = updatedLanguages.find { it.code == languageCode }

            _uiState.value = _uiState.value.copy(
                showLanguageModal = false,
                availableLanguages = updatedLanguages,
                currentLanguage = newCurrentLanguage,
            )

            when (val result = setLanguageUseCase(SetLanguageUseCase.Params(languageCode))) {
                is SetLanguageUseCase.Result.Success -> {
                    // Activity will be recreated by AppCompatDelegate.setApplicationLocales()
                }
                is SetLanguageUseCase.Result.Error -> {
                    Logger.e(TAG, "Language change failed: ${result.message}")
                    handleError(Exception(result.message))
                }
            }
        }
    }

    /**
     * Loads available languages and current selection with SavedState priority
     */
    private fun loadLanguages() {
        launchWithErrorHandling(showGlobalBanner = false) {
            when (val result = getAvailableLanguagesUseCase()) {
                is GetAvailableLanguagesUseCase.Result.Success -> {
                    // Check SavedState first, then fall back to use case result
                    val savedLanguageCode = savedStateHandle.get<String>(KEY_SELECTED_LANGUAGE)
                    val currentLanguageFromUseCase = result.languages.find { it.isSelected }

                    val actualCurrentLanguageCode = savedLanguageCode ?: currentLanguageFromUseCase?.code

                    val updatedLanguages = result.languages.map { lang ->
                        lang.copy(isSelected = lang.code == actualCurrentLanguageCode)
                    }
                    val currentLanguage = updatedLanguages.find { it.isSelected }

                    _uiState.value = _uiState.value.copy(
                        availableLanguages = updatedLanguages,
                        currentLanguage = currentLanguage,
                    )

                    if (savedLanguageCode == null && currentLanguage != null) {
                        savedStateHandle[KEY_SELECTED_LANGUAGE] = currentLanguage.code
                    }
                }
                is GetAvailableLanguagesUseCase.Result.Error -> {
                    Logger.e(TAG, "Failed to load languages: ${result.message}")
                    handleError(Exception(result.message), showGlobalBanner = false)
                }
            }
        }
    }
}
