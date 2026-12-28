package com.nyx.nyxchat.ui.settings

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import com.nyx.nyxchat.domain.attachment.model.MediaQuality
import com.nyx.nyxchat.domain.attachment.usecase.GetMediaQualityUseCase
import com.nyx.nyxchat.domain.attachment.usecase.SetMediaQualityUseCase
import com.nyx.nyxchat.domain.auth.usecase.EnrollBiometricWrapUseCase
import com.nyx.nyxchat.domain.auth.usecase.PrepareBiometricEnrolCipherUseCase
import com.nyx.nyxchat.domain.auth.usecase.RemoveBiometricBlockUseCase
import com.nyx.nyxchat.domain.chat.usecase.ObserveDoubleTapUseCase
import com.nyx.nyxchat.domain.chat.usecase.ObserveMessageTextSizeUseCase
import com.nyx.nyxchat.domain.chat.usecase.SetDoubleTapUseCase
import com.nyx.nyxchat.domain.chat.usecase.SetMessageTextSizeUseCase
import com.nyx.nyxchat.domain.control.usecase.GetDefaultChatTimerUseCase
import com.nyx.nyxchat.domain.control.usecase.SetDefaultChatTimerUseCase
import com.nyx.nyxchat.domain.devices.PlatformCapabilities
import com.nyx.nyxchat.domain.keyboard.usecase.GetIncognitoKeyboardEnabledUseCase
import com.nyx.nyxchat.domain.keyboard.usecase.SetIncognitoKeyboardEnabledUseCase
import com.nyx.nyxchat.domain.language.usecase.GetAvailableLanguagesUseCase
import com.nyx.nyxchat.domain.language.usecase.SetLanguageUseCase
import com.nyx.nyxchat.domain.linkpreview.usecase.GetLinkPreviewEnabledUseCase
import com.nyx.nyxchat.domain.linkpreview.usecase.SetLinkPreviewEnabledUseCase
import com.nyx.nyxchat.domain.model.DoubleTapChoice
import com.nyx.nyxchat.domain.model.MessageTextSize
import com.nyx.nyxchat.domain.notification.usecase.GetNotificationAccessUseCase
import com.nyx.nyxchat.domain.push.usecase.GetBackgroundDeliverySettingUseCase
import com.nyx.nyxchat.domain.security.AppLockTimeout
import com.nyx.nyxchat.domain.security.PresenceCheck
import com.nyx.nyxchat.domain.security.usecase.GetAppLockTimeoutUseCase
import com.nyx.nyxchat.domain.security.usecase.GetBiometricAvailabilityUseCase
import com.nyx.nyxchat.domain.security.usecase.HasSecureLockScreenUseCase
import com.nyx.nyxchat.domain.security.usecase.ObserveScreenSecurityUseCase
import com.nyx.nyxchat.domain.security.usecase.SetAppLockTimeoutUseCase
import com.nyx.nyxchat.domain.security.usecase.SetBiometricsEnabledUseCase
import com.nyx.nyxchat.domain.security.usecase.SetScreenSecurityUseCase
import com.nyx.nyxchat.domain.tor.usecase.ObservePrivacyLevelUseCase
import com.nyx.nyxchat.domain.user.ProfilePictureRepository
import com.nyx.nyxchat.domain.user.usecase.GetUserProfileUseCase
import com.nyx.nyxchat.domain.user.usecase.SetProfilePictureUseCase
import com.nyx.nyxchat.domain.user.usecase.UpdateDisplayNameUseCase
import com.nyx.nyxchat.ui.base.BaseViewModel
import com.nyx.nyxchat.ui.security.PinStepUp
import com.nyx.nyxchat.ui.security.PinStepUpPrompt
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.crypto.Cipher
import javax.inject.Inject

/**
 * Drives the Settings tab.
 *
 * Note which use cases this does NOT inject. `SaveUserProfileUseCase`,
 * `SetupPinUseCase` and `EnableBiometricsUseCase` all write into `OnboardingRepositoryImpl`,
 * an in-memory scratch store that exists only to carry setup answers between onboarding
 * screens. Calling them here would appear to succeed and lose the change at the next process
 * death. Settings goes through the persisting equivalents instead:
 * [UpdateDisplayNameUseCase], [SetBiometricsEnabledUseCase] and (for the PIN)
 * `ChangePinUseCase` on the change-PIN screen.
 */
@HiltViewModel
class SettingsViewModel
@Inject
constructor(
    private val getUserProfileUseCase: GetUserProfileUseCase,
    private val updateDisplayNameUseCase: UpdateDisplayNameUseCase,
    private val setProfilePictureUseCase: SetProfilePictureUseCase,
    private val profilePictures: ProfilePictureRepository,
    private val getBiometricAvailabilityUseCase: GetBiometricAvailabilityUseCase,
    private val setBiometricsEnabledUseCase: SetBiometricsEnabledUseCase,
    private val prepareBiometricEnrolCipherUseCase: PrepareBiometricEnrolCipherUseCase,
    private val enrollBiometricWrapUseCase: EnrollBiometricWrapUseCase,
    private val removeBiometricBlockUseCase: RemoveBiometricBlockUseCase,
    private val getAppLockTimeoutUseCase: GetAppLockTimeoutUseCase,
    private val setAppLockTimeoutUseCase: SetAppLockTimeoutUseCase,
    private val getAvailableLanguagesUseCase: GetAvailableLanguagesUseCase,
    private val setLanguageUseCase: SetLanguageUseCase,
    private val getBackgroundDeliverySettingUseCase: GetBackgroundDeliverySettingUseCase,
    private val getNotificationAccessUseCase: GetNotificationAccessUseCase,
    private val getLinkPreviewEnabledUseCase: GetLinkPreviewEnabledUseCase,
    private val setLinkPreviewEnabledUseCase: SetLinkPreviewEnabledUseCase,
    private val getIncognitoKeyboardEnabledUseCase: GetIncognitoKeyboardEnabledUseCase,
    private val setIncognitoKeyboardEnabledUseCase: SetIncognitoKeyboardEnabledUseCase,
    private val observeScreenSecurityUseCase: ObserveScreenSecurityUseCase,
    private val setScreenSecurityUseCase: SetScreenSecurityUseCase,
    private val getMediaQualityUseCase: GetMediaQualityUseCase,
    private val setMediaQualityUseCase: SetMediaQualityUseCase,
    private val getDefaultChatTimerUseCase: GetDefaultChatTimerUseCase,
    private val setDefaultChatTimerUseCase: SetDefaultChatTimerUseCase,
    private val observeDoubleTapUseCase: ObserveDoubleTapUseCase,
    private val setDoubleTapUseCase: SetDoubleTapUseCase,
    private val observeMessageTextSizeUseCase: ObserveMessageTextSizeUseCase,
    private val setMessageTextSizeUseCase: SetMessageTextSizeUseCase,
    private val hasSecureLockScreenUseCase: HasSecureLockScreenUseCase,
    private val presenceCheck: PresenceCheck,
    val capabilities: PlatformCapabilities,
    observePrivacyLevelUseCase: ObservePrivacyLevelUseCase,
    pinStepUp: PinStepUp,
    private val savedStateHandle: SavedStateHandle,
) : BaseViewModel() {
    companion object {
        /**
         * An in-flight rename survives a recreation inside the process (a rotation, a theme
         * change), the one thing on this screen worth keeping across one. A process death loses
         * it: the new process opens on the PIN with no saved state restored
         * ([com.nyx.nyxchat.ui.security.ProcessInstanceState]).
         */
        private const val KEY_DISPLAY_NAME_DRAFT = "settings_display_name_draft"
        private const val KEY_IS_EDITING_NAME = "settings_is_editing_name"
    }

    private val _uiState = MutableStateFlow(SettingsUiState())
    val uiState: StateFlow<SettingsUiState> = _uiState.asStateFlow()

    /** The PIN prompt that stands in front of turning biometrics on; the screen shows it. */
    val stepUp: PinStepUpPrompt = pinStepUp.prompt(viewModelScope)

    private val _events = MutableSharedFlow<SettingsEvent>(
        replay = 0,
        extraBufferCapacity = 1,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    val events: SharedFlow<SettingsEvent> = _events.asSharedFlow()

    init {
        load()
        viewModelScope.launch { observePrivacyLevelUseCase().collect { level -> _uiState.update { it.copy(privacyLevel = level) } } }
        viewModelScope.launch { profilePictures.observeOwn().collect { picture -> _uiState.update { it.copy(ownPicture = picture) } } }
    }

    // loading

    fun load() {
        launchWithErrorHandling(
            showGlobalBanner = false,
            onError = { _uiState.update { it.copy(isLoading = false, loadFailed = true) } },
        ) {
            _uiState.update { it.copy(isLoading = true, loadFailed = false) }

            val profile = getUserProfileUseCase()
            if (profile !is GetUserProfileUseCase.Result.Success) {
                // No stored user means the encrypted profile could not be read. Settings has
                // nothing truthful to show, so this is the error path rather than an empty one.
                _uiState.update { it.copy(isLoading = false, loadFailed = true) }
                return@launchWithErrorHandling
            }

            val user = profile.user
            val availability = getBiometricAvailabilityUseCase()
            val timeout = getAppLockTimeoutUseCase()
            val languages = when (val result = getAvailableLanguagesUseCase()) {
                is GetAvailableLanguagesUseCase.Result.Success -> result.languages
                is GetAvailableLanguagesUseCase.Result.Error -> emptyList()
            }
            val backgroundDelivery = getBackgroundDeliverySettingUseCase()
            val notificationAccess = getNotificationAccessUseCase()
            val linkPreviewEnabled = getLinkPreviewEnabledUseCase()
            val incognitoKeyboardEnabled = getIncognitoKeyboardEnabledUseCase()
            val mediaQuality = getMediaQualityUseCase()
            val defaultChatTimerSecs = getDefaultChatTimerUseCase()

            val savedDraft = savedStateHandle.get<String>(KEY_DISPLAY_NAME_DRAFT)
            val wasEditing = savedStateHandle.get<Boolean>(KEY_IS_EDITING_NAME) ?: false

            _uiState.update {
                it.copy(
                    isLoading = false,
                    loadFailed = false,
                    displayName = user.displayName,
                    avatarUrl = user.avatar,
                    isEditingDisplayName = wasEditing,
                    displayNameDraft = savedDraft ?: user.displayName,
                    biometricAvailability = availability,
                    isBiometricEnabled = user.biometricsEnabled &&
                        availability == GetBiometricAvailabilityUseCase.Result.AVAILABLE,
                    lockTimeout = timeout,
                    availableLanguages = languages,
                    currentLanguage = languages.firstOrNull { language -> language.isSelected },
                    isClosedAppDeliveryMissing = !backgroundDelivery.deliveryPossible,
                    googlePush = backgroundDelivery.googlePush,
                    notificationsEnabled = notificationAccess.notificationsEnabled,
                    showFullScreenIntentOffer = notificationAccess.fullScreenIntentBlocked,
                    showLockScreenCallsOffer = notificationAccess.lockScreenCallsBlocked,
                    ringHidden = notificationAccess.ringHidden,
                    onColorOs = notificationAccess.onColorOs,
                    isLinkPreviewEnabled = linkPreviewEnabled,
                    isIncognitoKeyboardEnabled = incognitoKeyboardEnabled,
                    isScreenSecurityEnabled = observeScreenSecurityUseCase().value,
                    mediaQuality = mediaQuality,
                    defaultChatTimerSecs = defaultChatTimerSecs,
                    doubleTap = observeDoubleTapUseCase().value,
                    messageTextSize = observeMessageTextSizeUseCase().value,
                    hasSecureLockScreen = hasSecureLockScreenUseCase(),
                    presenceInterval = presenceCheck.status()?.interval,
                )
            }
        }
    }

    /**
     * Re-reads the parts of the screen the user can change outside the app.
     *
     * Called when the tab is resumed: the user may have just come back from the system
     * biometric-enrolment screen, or changed their PIN on the change-PIN screen.
     */
    fun refreshSecurityState() {
        launchWithErrorHandling(showGlobalBanner = false) {
            val availability = getBiometricAvailabilityUseCase()
            val profile = getUserProfileUseCase()
            val enabled = (profile as? GetUserProfileUseCase.Result.Success)?.user?.biometricsEnabled ?: false

            _uiState.update {
                it.copy(
                    biometricAvailability = availability,
                    isBiometricEnabled = enabled &&
                        availability == GetBiometricAvailabilityUseCase.Result.AVAILABLE,
                    lockTimeout = getAppLockTimeoutUseCase(),
                    // They may have just set a screen lock in Android's settings
                    hasSecureLockScreen = hasSecureLockScreenUseCase(),
                    // Changed on the presence screen this tab was left for
                    presenceInterval = presenceCheck.status()?.interval,
                    // Stale once the user is back: they either enrolled or they did not, and
                    // availability above now says which.
                    enrollmentLaunchFailed = false,
                )
            }
        }
    }

    // profile

    fun onEditDisplayNameClicked() {
        savedStateHandle[KEY_IS_EDITING_NAME] = true
        savedStateHandle[KEY_DISPLAY_NAME_DRAFT] = _uiState.value.displayName
        _uiState.update {
            it.copy(
                isEditingDisplayName = true,
                displayNameDraft = it.displayName,
                displayNameError = null,
                pictureDraft = null,
            )
        }
    }

    fun onDisplayNameDraftChanged(draft: String) {
        savedStateHandle[KEY_DISPLAY_NAME_DRAFT] = draft
        _uiState.update { it.copy(displayNameDraft = draft, displayNameError = null) }
    }

    fun onDisplayNameEditCancelled() {
        clearDraft()
        _uiState.update {
            it.copy(
                isEditingDisplayName = false,
                displayNameDraft = it.displayName,
                displayNameError = null,
                pictureDraft = null,
            )
        }
    }

    fun onDisplayNameSaveClicked() {
        val draft = _uiState.value.displayNameDraft
        val picture = _uiState.value.pictureDraft
        val sameName = draft.isNotEmpty() && draft.trim() == _uiState.value.displayName
        // Nothing changed, so the editor closes with no update and no notice.
        if (sameName && picture == null) {
            onDisplayNameEditCancelled()
            return
        }
        launchWithErrorHandling {
            _uiState.update { it.copy(isSavingDisplayName = true, displayNameError = null) }
            if (sameName) {
                savePicture(picture)
                _uiState.update { it.copy(isSavingDisplayName = false) }
                onDisplayNameEditCancelled()
                return@launchWithErrorHandling
            }

            when (val result = updateDisplayNameUseCase(UpdateDisplayNameUseCase.Params(draft))) {
                is UpdateDisplayNameUseCase.Result.Success -> {
                    savePicture(picture)
                    clearDraft()
                    val saved = draft.trim()
                    _uiState.update {
                        it.copy(
                            isSavingDisplayName = false,
                            isEditingDisplayName = false,
                            displayName = saved,
                            displayNameDraft = saved,
                            displayNameError = null,
                            pictureDraft = null,
                        )
                    }
                    _events.tryEmit(SettingsEvent.DisplayNameSaved)
                }
                is UpdateDisplayNameUseCase.Result.Invalid -> {
                    _uiState.update {
                        it.copy(
                            isSavingDisplayName = false,
                            displayNameError = when (result.reason) {
                                UpdateDisplayNameUseCase.Result.Reason.EMPTY -> DisplayNameError.EMPTY
                                UpdateDisplayNameUseCase.Result.Reason.TOO_LONG -> DisplayNameError.TOO_LONG
                            },
                        )
                    }
                }
                is UpdateDisplayNameUseCase.Result.Error -> {
                    _uiState.update {
                        it.copy(
                            isSavingDisplayName = false,
                            displayNameError = DisplayNameError.SAVE_FAILED,
                        )
                    }
                }
            }
        }
    }

    /** The user asked to set a picture: the first time, the notice about what a shared picture lets contacts tell comes first. */
    fun onChangePictureClicked() {
        viewModelScope.launch {
            if (profilePictures.isNoticeSeen()) {
                _events.tryEmit(SettingsEvent.PickProfilePicture)
            } else {
                _uiState.update { it.copy(showPictureNotice = true) }
            }
        }
    }

    fun onPictureNoticeConfirmed() {
        _uiState.update { it.copy(showPictureNotice = false) }
        viewModelScope.launch {
            profilePictures.markNoticeSeen()
            _events.tryEmit(SettingsEvent.PickProfilePicture)
        }
    }

    fun onPictureNoticeDismissed() {
        _uiState.update { it.copy(showPictureNotice = false) }
    }

    /** The photo picker returned [uri], or nothing. Like the name, the picture waits for Save. */
    fun onPictureChosen(uri: String?) {
        if (uri != null) _uiState.update { it.copy(pictureDraft = PictureDraft.Chosen(uri)) }
    }

    fun onRemovePictureClicked() {
        _uiState.update { it.copy(pictureDraft = if (it.ownPicture == null) null else PictureDraft.Removed) }
    }

    private suspend fun savePicture(draft: PictureDraft?) {
        if (draft == null) return
        val uri = (draft as? PictureDraft.Chosen)?.uri
        if (setProfilePictureUseCase(uri) != SetProfilePictureUseCase.Result.SET) _events.tryEmit(SettingsEvent.ProfilePictureFailed)
    }

    private fun clearDraft() {
        savedStateHandle.remove<String>(KEY_DISPLAY_NAME_DRAFT)
        savedStateHandle.remove<Boolean>(KEY_IS_EDITING_NAME)
    }

    // security

    fun onChangePinClicked() {
        _events.tryEmit(SettingsEvent.NavigateToChangePin)
    }

    /** The row is the same whether a duress PIN is set or not, so [SettingsUiState] carries nothing about it. */
    fun onDuressPinClicked() {
        _events.tryEmit(SettingsEvent.NavigateToDuressPin)
    }

    fun onPresenceCheckClicked() {
        _events.tryEmit(SettingsEvent.NavigateToPresenceCheck)
    }

    /** The row is the same whether a secret code is set or not, so [SettingsUiState] carries nothing about it. */
    fun onSecretCodeClicked() {
        _events.tryEmit(SettingsEvent.NavigateToSecretCode)
    }

    /**
     * Handles a tap on the biometric toggle.
     *
     * Turning it *on* first asks for the PIN again ([stepUp]); then it needs a live
     * `BiometricPrompt`, which only the Composable can raise, over an encrypt cipher that wraps the
     * data keys once the prompt clears; this prepares the cipher, emits an event and waits for
     * [onBiometricAuthenticationSucceeded]. Turning it *off* needs no
     * proof — dropping a convenience never weakens the PIN underneath it — and clears the vault's
     * biometric block.
     */
    fun onBiometricToggled(enabled: Boolean) {
        _uiState.update { it.copy(biometricError = false) }

        _uiState.update { it.copy(enrollmentLaunchFailed = false) }

        when {
            !enabled -> launchWithErrorHandling {
                removeBiometricBlockUseCase()
                persistBiometrics(false)
            }
            _uiState.value.biometricAvailability == GetBiometricAvailabilityUseCase.Result.NOT_ENROLLED ->
                _uiState.update { it.copy(showBiometricEnrollmentPrompt = true) }
            _uiState.value.biometricAvailability == GetBiometricAvailabilityUseCase.Result.AVAILABLE ->
                // A fingerprint of anyone who is enrolled on the phone would open the vault from
                // here on, so the PIN is asked again first, however fresh the unlock is.
                stepUp.require {
                    launchWithErrorHandling {
                        when (val prepared = prepareBiometricEnrolCipherUseCase()) {
                            is PrepareBiometricEnrolCipherUseCase.Result.Ready ->
                                _events.tryEmit(SettingsEvent.RequestBiometricAuthentication(prepared.cipher))
                            PrepareBiometricEnrolCipherUseCase.Result.Error, PrepareBiometricEnrolCipherUseCase.Result.NotNow ->
                                _uiState.update { it.copy(biometricError = true) }
                            PrepareBiometricEnrolCipherUseCase.Result.Unsupported ->
                                _uiState.update { it.copy(biometricAvailability = GetBiometricAvailabilityUseCase.Result.KEYS_UNSUPPORTED) }
                        }
                    }
                }
            // UNSUPPORTED: the row is not rendered. KEYS_UNSUPPORTED: the row says why it stays off.
            else -> Unit
        }
    }

    /**
     * The user cleared the system biometric prompt: the data keys are wrapped under the cipher it
     * authorised, and only then may the preference be stored.
     */
    fun onBiometricAuthenticationSucceeded(cipher: Cipher?) {
        launchWithErrorHandling {
            val result = if (cipher != null) enrollBiometricWrapUseCase(EnrollBiometricWrapUseCase.Params(cipher)) else EnrollBiometricWrapUseCase.Result.Error
            when (result) {
                EnrollBiometricWrapUseCase.Result.Success -> persistBiometrics(true)
                EnrollBiometricWrapUseCase.Result.Error -> _uiState.update { it.copy(biometricError = true) }
                EnrollBiometricWrapUseCase.Result.Unsupported -> _uiState.update { it.copy(biometricAvailability = GetBiometricAvailabilityUseCase.Result.KEYS_UNSUPPORTED) }
            }
        }
    }

    /** The prompt was cancelled or failed: leave the stored preference untouched. */
    fun onBiometricAuthenticationCancelled() {
        _uiState.update { it.copy(biometricError = false) }
    }

    fun onBiometricAuthenticationFailed() {
        _uiState.update { it.copy(biometricError = true) }
    }

    fun onBiometricEnrollmentPromptDismissed() {
        _uiState.update { it.copy(showBiometricEnrollmentPrompt = false) }
    }

    fun onBiometricEnrollmentAccepted() {
        _uiState.update { it.copy(showBiometricEnrollmentPrompt = false, enrollmentLaunchFailed = false) }
        _events.tryEmit(SettingsEvent.OpenBiometricEnrollmentSettings)
    }

    fun onAutoLaunchClicked() {
        _uiState.update { it.copy(systemSettingsLaunchFailed = false) }
        _events.tryEmit(SettingsEvent.OpenPhoneSettings)
    }

    /** No activity on this device could handle either enrolment intent. */
    fun onBiometricEnrollmentLaunchFailed() {
        _uiState.update { it.copy(enrollmentLaunchFailed = true) }
    }

    private suspend fun persistBiometrics(enabled: Boolean) {
        when (setBiometricsEnabledUseCase(SetBiometricsEnabledUseCase.Params(enabled))) {
            is SetBiometricsEnabledUseCase.Result.Success ->
                _uiState.update { it.copy(isBiometricEnabled = enabled, biometricError = false) }
            is SetBiometricsEnabledUseCase.Result.Error ->
                _uiState.update { it.copy(biometricError = true) }
        }
    }

    fun onLockTimeoutClicked() {
        _uiState.update { it.copy(showLockTimeoutModal = true, lockTimeoutError = false) }
    }

    fun onLockTimeoutModalDismissed() {
        _uiState.update { it.copy(showLockTimeoutModal = false) }
    }

    fun onLockTimeoutSelected(timeout: AppLockTimeout) {
        launchWithErrorHandling {
            // Close the sheet and show the new value straight away; the write is a preferences
            // edit that cannot meaningfully fail, and rolling back on the error branch below
            // keeps the display honest if it somehow does.
            val previous = _uiState.value.lockTimeout
            _uiState.update { it.copy(showLockTimeoutModal = false, lockTimeout = timeout) }

            when (setAppLockTimeoutUseCase(SetAppLockTimeoutUseCase.Params(timeout))) {
                is SetAppLockTimeoutUseCase.Result.Success ->
                    _uiState.update { it.copy(lockTimeoutError = false) }
                is SetAppLockTimeoutUseCase.Result.Error ->
                    _uiState.update { it.copy(lockTimeout = previous, lockTimeoutError = true) }
            }
        }
    }

    // privacy

    /**
     * Turns link previews on or off: whether this phone loads the pages the user links, to build
     * their previews. The switch moves at once. Previews that arrive show either way.
     */
    fun onLinkPreviewToggled(enabled: Boolean) {
        _uiState.update { it.copy(isLinkPreviewEnabled = enabled) }
        setLinkPreviewEnabledUseCase(enabled)
    }

    /**
     * Turns the incognito keyboard of ordinary chats on or off: whether their composer asks the
     * keyboard to keep what is typed out of its learning and not to autocorrect it. The switch moves
     * at once; a chat that is already open keeps what it read when it opened.
     */
    fun onIncognitoKeyboardToggled(enabled: Boolean) {
        _uiState.update { it.copy(isIncognitoKeyboardEnabled = enabled) }
        setIncognitoKeyboardEnabledUseCase(enabled)
    }

    /**
     * Turns screen security on or off. The switch moves at once, and every window of the app takes
     * the new state without being recreated.
     */
    fun onScreenSecurityToggled(enabled: Boolean) {
        _uiState.update { it.copy(isScreenSecurityEnabled = enabled) }
        setScreenSecurityUseCase(enabled)
    }

    fun onDefaultChatTimerClicked() {
        _uiState.update { it.copy(showDefaultChatTimerSheet = true) }
    }

    fun onDefaultChatTimerSheetDismissed() {
        _uiState.update { it.copy(showDefaultChatTimerSheet = false) }
    }

    /** The user picked the lifetime new chats start with; chats that exist keep theirs. */
    fun onDefaultChatTimerSelected(secs: Int) {
        _uiState.update { it.copy(showDefaultChatTimerSheet = false, defaultChatTimerSecs = secs) }
        setDefaultChatTimerUseCase(secs)
    }

    /** The user tapped the media quality row. */
    fun onMediaQualityClicked() {
        _uiState.update { it.copy(showMediaQualityModal = true) }
    }

    fun onMediaQualityModalDismissed() {
        _uiState.update { it.copy(showMediaQualityModal = false) }
    }

    /**
     * The user picked the level photos and videos are sent at. The row moves at once; each item
     * prepared from now on reads it, one already encrypted keeps what it was prepared with.
     */
    fun onMediaQualitySelected(quality: MediaQuality) {
        _uiState.update { it.copy(showMediaQualityModal = false, mediaQuality = quality) }
        setMediaQualityUseCase(quality)
    }

    /** The user tapped the double tap row. */
    fun onDoubleTapClicked() {
        _uiState.update { it.copy(showDoubleTapModal = true) }
    }

    fun onDoubleTapModalDismissed() {
        _uiState.update { it.copy(showDoubleTapModal = false) }
    }

    /**
     * The user picked what a double tap does and, for a reaction, with which emoji. The row moves
     * at once; [closeModal] is false while a reaction is picked and its emoji is still to choose.
     */
    fun onDoubleTapSelected(choice: DoubleTapChoice, closeModal: Boolean) {
        _uiState.update { it.copy(showDoubleTapModal = !closeModal, doubleTap = choice) }
        setDoubleTapUseCase(choice)
    }

    /** The user tapped the message text size row. */
    fun onMessageTextSizeClicked() {
        _uiState.update { it.copy(showMessageTextSizeModal = true) }
    }

    /** Done, a swipe down and Back all end up here: the size was stored with each tap, so closing keeps it. */
    fun onMessageTextSizeModalDismissed() {
        _uiState.update { it.copy(showMessageTextSizeModal = false) }
    }

    /** The user picked a message text size. It is stored at once and the sheet stays open, so the sample bubble shows it. */
    fun onMessageTextSizeSelected(size: MessageTextSize) {
        _uiState.update { it.copy(messageTextSize = size) }
        setMessageTextSizeUseCase(size)
    }

    /** The user tapped the no-screen-lock row: Android's security settings, where one is set. */
    fun onSetScreenLockClicked() {
        _uiState.update { it.copy(systemSettingsLaunchFailed = false) }
        _events.tryEmit(SettingsEvent.OpenSecuritySettings)
    }

    /**
     * Re-reads what Android lets the app show. Called when the tab is resumed: the user may have
     * just allowed notifications or full-screen calls in Android's settings.
     */
    fun refreshNotificationAccess() {
        launchWithErrorHandling(showGlobalBanner = false) {
            val access = getNotificationAccessUseCase()
            // A push app may have been installed or removed while this screen was behind another app
            val delivery = getBackgroundDeliverySettingUseCase()
            _uiState.update {
                it.copy(
                    isClosedAppDeliveryMissing = !delivery.deliveryPossible,
                    googlePush = delivery.googlePush,
                    notificationsEnabled = access.notificationsEnabled,
                    showFullScreenIntentOffer = access.fullScreenIntentBlocked,
                    showLockScreenCallsOffer = access.lockScreenCallsBlocked,
                    ringHidden = access.ringHidden,
                    // Stale once the user is back: the rows above now say what changed.
                    systemSettingsLaunchFailed = false,
                )
            }
        }
    }

    fun onAllowNotificationsClicked() {
        _uiState.update { it.copy(systemSettingsLaunchFailed = false) }
        _events.tryEmit(SettingsEvent.OpenNotificationSettings)
    }

    fun onAllowFullScreenIntentClicked() {
        _uiState.update { it.copy(systemSettingsLaunchFailed = false) }
        _events.tryEmit(SettingsEvent.OpenFullScreenIntentSettings)
    }

    fun onAllowLockScreenCallsClicked() {
        _uiState.update { it.copy(systemSettingsLaunchFailed = false) }
        _events.tryEmit(if (_uiState.value.ringHidden) SettingsEvent.OpenNotificationSettings else SettingsEvent.OpenOverlaySettings)
    }

    /** No activity on this device could handle the Android settings screen that was asked for. */
    fun onSystemSettingsLaunchFailed() {
        _uiState.update { it.copy(systemSettingsLaunchFailed = true) }
    }

    // language

    fun onLanguageClicked() {
        _uiState.update { it.copy(showLanguageModal = true) }
    }

    fun onLanguageModalDismissed() {
        _uiState.update { it.copy(showLanguageModal = false) }
    }

    /**
     * Applies a new app language.
     *
     * Mirrors `WelcomeViewModel.onLanguageSelected`: the state is updated optimistically so the
     * checkmark moves on the same frame, then `SetLanguageUseCase` drives `LocaleManager`,
     * which recreates the Activity to apply the locale.
     */
    fun onLanguageSelected(languageCode: String) {
        launchWithErrorHandling {
            val updated = _uiState.value.availableLanguages.map { language ->
                language.copy(isSelected = language.code == languageCode)
            }
            _uiState.update {
                it.copy(
                    showLanguageModal = false,
                    availableLanguages = updated,
                    currentLanguage = updated.firstOrNull { language -> language.isSelected },
                )
            }

            setLanguageUseCase(SetLanguageUseCase.Params(languageCode))
        }
    }

    // about

    fun onTermsClicked() {
        _events.tryEmit(SettingsEvent.NavigateToTerms)
    }
}
