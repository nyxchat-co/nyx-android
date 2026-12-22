package com.nyx.nyxchat.ui.aboutyou

import androidx.annotation.StringRes
import androidx.lifecycle.viewModelScope
import com.nyx.nyxchat.R
import com.nyx.nyxchat.domain.auth.AuthenticationStateManager
import com.nyx.nyxchat.domain.auth.unlessLocked
import com.nyx.nyxchat.domain.model.AppError
import com.nyx.nyxchat.domain.onboarding.usecase.CompleteOnboardingUseCase
import com.nyx.nyxchat.domain.onboarding.usecase.SaveUserProfileUseCase
import com.nyx.nyxchat.domain.pay.PaywallGate
import com.nyx.nyxchat.domain.security.usecase.HasSecureLockScreenUseCase
import com.nyx.nyxchat.domain.user.ProfilePictureRepository
import com.nyx.nyxchat.domain.user.usecase.SetProfilePictureUseCase
import com.nyx.nyxchat.ui.Destinations
import com.nyx.nyxchat.ui.base.BaseViewModel
import com.nyx.nyxchat.ui.common.OperationState
import com.nyx.nyxchat.ui.paywall.setupEnd
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

data class AboutYouUiState(
    val displayName: String = "",
    val avatar: String = "",
    val isLoading: Boolean = false,
    val isSaveSuccess: Boolean = false,
    /** Where setup goes on once saved: the subscription step, or Home. */
    val nextRoute: String = Destinations.HOME,
    /** The text of what went wrong, as a string resource; the banner shows it, this keeps it for the screen. */
    @StringRes val errorRes: Int? = null,
    // The phone has no screen lock: the end of onboarding warns, and lets the user go on
    val showNoScreenLockWarning: Boolean = false,
    /** The photo the person picked, held until setup completes; null while there is none. */
    val pictureUri: String? = null,
    val showPictureNotice: Boolean = false,
)

sealed interface AboutYouEvent {
    data object PickPicture : AboutYouEvent
}

@HiltViewModel
class AboutYouViewModel
@Inject
constructor(
    private val saveUserProfileUseCase: SaveUserProfileUseCase,
    private val completeOnboardingUseCase: CompleteOnboardingUseCase,
    private val authStateManager: AuthenticationStateManager,
    hasSecureLockScreenUseCase: HasSecureLockScreenUseCase,
    // Lazy: both reach the encrypted database, which nothing built before the PIN may (PrePinInjectionGraphTest)
    private val setProfilePicture: dagger.Lazy<SetProfilePictureUseCase>,
    private val profilePictures: dagger.Lazy<ProfilePictureRepository>,
    // Lazy for the same reason: the gate reaches the wallet
    private val gate: dagger.Lazy<PaywallGate>,
) : BaseViewModel() {
    private val _uiState = MutableStateFlow(AboutYouUiState(showNoScreenLockWarning = !hasSecureLockScreenUseCase()))
    val uiState: StateFlow<AboutYouUiState> = _uiState.asStateFlow()

    private val _saveState = MutableStateFlow<OperationState<Unit>>(OperationState.Idle)
    val saveState: StateFlow<OperationState<Unit>> = _saveState.asStateFlow()

    private val _events = MutableSharedFlow<AboutYouEvent>(
        replay = 0,
        extraBufferCapacity = 1,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    val events: SharedFlow<AboutYouEvent> = _events.asSharedFlow()

    init {
        viewModelScope.launch { unlessLocked(Unit) { gate.get().warmUp() } }
    }

    /** The notice is read once per setup: the preferences that remember it for Settings are not open before the PIN session. */
    private var noticeRead = false

    fun updateDisplayName(name: String) {
        _uiState.value =
            _uiState.value.copy(
                displayName = name,
                errorRes = null,
            )
    }

    fun updateAvatar(avatar: String) {
        _uiState.value = _uiState.value.copy(avatar = avatar)
    }

    /** The person asked to add or change the picture: the notice about what a shared picture tells comes first. */
    fun onChangePictureClicked() {
        if (noticeRead) {
            _events.tryEmit(AboutYouEvent.PickPicture)
        } else {
            _uiState.value = _uiState.value.copy(showPictureNotice = true)
        }
    }

    fun onPictureNoticeConfirmed() {
        noticeRead = true
        _uiState.value = _uiState.value.copy(showPictureNotice = false)
        _events.tryEmit(AboutYouEvent.PickPicture)
    }

    fun onPictureNoticeDismissed() {
        _uiState.value = _uiState.value.copy(showPictureNotice = false)
    }

    /** The photo picker returned [uri], or nothing; the picture is made and stored once setup is complete. */
    fun onPictureChosen(uri: String?) {
        if (uri != null) _uiState.value = _uiState.value.copy(pictureUri = uri)
    }

    fun saveUserInfo() {
        val currentState = _uiState.value

        // Local validation
        if (currentState.displayName.isBlank()) {
            fail(R.string.error_display_name_required)
            return
        }

        launchWithErrorHandling(onError = { _uiState.value = _uiState.value.copy(isLoading = false) }) {
            _uiState.value = currentState.copy(isLoading = true, errorRes = null)
            _saveState.value = OperationState.Loading

            val params =
                SaveUserProfileUseCase.Params(
                    displayName = currentState.displayName,
                    avatar = currentState.avatar.ifEmpty { null },
                )

            when (val result = saveUserProfileUseCase(params)) {
                is SaveUserProfileUseCase.Result.Success -> completeOnboarding()
                is SaveUserProfileUseCase.Result.Error -> {
                    _uiState.value = _uiState.value.copy(isLoading = false)
                    fail(R.string.about_you_save_failed)
                    _saveState.value = OperationState.Error(result.message)
                }
            }
        }
    }

    /** The name is saved: this is the last onboarding step, so it finishes setup and lets the screen go to HOME. */
    private suspend fun completeOnboarding() {
        when (val result = completeOnboardingUseCase()) {
            is CompleteOnboardingUseCase.Result.Success -> {
                // It runs before isSaveSuccess, which navigates to HOME: the session and the
                // key gate are open before HOME's screens read the database, as at login.
                authStateManager.onSetupCompleted()
                savePicture()
                // Asked before leaving, with the screen still busy, so a subscriber never sees the step
                val next = gate.get().setupEnd()
                _uiState.value = _uiState.value.copy(isLoading = false, isSaveSuccess = true, nextRoute = next)
                _saveState.value = OperationState.Success(Unit)
            }
            is CompleteOnboardingUseCase.Result.Error -> {
                _uiState.value = _uiState.value.copy(isLoading = false)
                fail(R.string.onboarding_complete_failed)
                _saveState.value = OperationState.Error(result.message)
            }
        }
    }

    /** The account row and the key gate exist now, so the held photo goes through the Settings use case; a failure tells the person and does not hold setup back. */
    private suspend fun savePicture() {
        val uri = _uiState.value.pictureUri ?: return
        val result = try {
            profilePictures.get().markNoticeSeen()
            setProfilePicture.get()(uri)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            SetProfilePictureUseCase.Result.FAILED
        }
        if (result != SetProfilePictureUseCase.Result.SET) {
            showBanner(AppError.ActionFailed(message = "Onboarding picture failed", messageResId = R.string.settings_profile_picture_failed))
        }
    }

    /** Keeps [messageRes] in the state and tells the person in the banner. */
    private fun fail(@StringRes messageRes: Int) {
        _uiState.value = _uiState.value.copy(errorRes = messageRes)
        showBanner(AppError.ActionFailed(message = "Onboarding step failed", messageResId = messageRes))
    }
}
