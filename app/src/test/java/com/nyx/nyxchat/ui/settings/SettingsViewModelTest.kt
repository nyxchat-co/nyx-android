package com.nyx.nyxchat.ui.settings

import androidx.lifecycle.SavedStateHandle
import com.nyx.nyxchat.domain.attachment.model.MediaQuality
import com.nyx.nyxchat.domain.attachment.usecase.GetMediaQualityUseCase
import com.nyx.nyxchat.domain.attachment.usecase.SetMediaQualityUseCase
import com.nyx.nyxchat.domain.auth.usecase.EnrollBiometricWrapUseCase
import com.nyx.nyxchat.domain.auth.usecase.PrepareBiometricEnrolCipherUseCase
import com.nyx.nyxchat.domain.auth.usecase.RemoveBiometricBlockUseCase
import com.nyx.nyxchat.domain.auth.usecase.ValidatePinUseCase
import com.nyx.nyxchat.domain.chat.usecase.ObserveDoubleTapUseCase
import com.nyx.nyxchat.domain.chat.usecase.ObserveMessageTextSizeUseCase
import com.nyx.nyxchat.domain.chat.usecase.SetDoubleTapUseCase
import com.nyx.nyxchat.domain.chat.usecase.SetMessageTextSizeUseCase
import com.nyx.nyxchat.domain.devices.PlatformCapabilities
import com.nyx.nyxchat.domain.keyboard.usecase.GetIncognitoKeyboardEnabledUseCase
import com.nyx.nyxchat.domain.keyboard.usecase.SetIncognitoKeyboardEnabledUseCase
import com.nyx.nyxchat.domain.language.usecase.GetAvailableLanguagesUseCase
import com.nyx.nyxchat.domain.language.usecase.SetLanguageUseCase
import com.nyx.nyxchat.domain.linkpreview.usecase.GetLinkPreviewEnabledUseCase
import com.nyx.nyxchat.domain.linkpreview.usecase.SetLinkPreviewEnabledUseCase
import com.nyx.nyxchat.domain.model.DoubleTapChoice
import com.nyx.nyxchat.domain.model.DoubleTapKind
import com.nyx.nyxchat.domain.model.Language
import com.nyx.nyxchat.domain.model.MessageTextSize
import com.nyx.nyxchat.domain.notification.model.NotificationAccess
import com.nyx.nyxchat.domain.notification.usecase.GetNotificationAccessUseCase
import com.nyx.nyxchat.domain.push.model.BackgroundDeliverySetting
import com.nyx.nyxchat.domain.push.model.GooglePush
import com.nyx.nyxchat.domain.push.usecase.GetBackgroundDeliverySettingUseCase
import com.nyx.nyxchat.domain.repository.DoubleTapRepository
import com.nyx.nyxchat.domain.repository.MessageTextSizeRepository
import com.nyx.nyxchat.domain.security.AppLockTimeout
import com.nyx.nyxchat.domain.security.usecase.GetAppLockTimeoutUseCase
import com.nyx.nyxchat.domain.security.usecase.GetBiometricAvailabilityUseCase
import com.nyx.nyxchat.domain.security.usecase.HasSecureLockScreenUseCase
import com.nyx.nyxchat.domain.security.usecase.ObserveScreenSecurityUseCase
import com.nyx.nyxchat.domain.security.usecase.SetAppLockTimeoutUseCase
import com.nyx.nyxchat.domain.security.usecase.SetBiometricsEnabledUseCase
import com.nyx.nyxchat.domain.security.usecase.SetScreenSecurityUseCase
import com.nyx.nyxchat.domain.tor.FakeMediatorRouteRepository
import com.nyx.nyxchat.domain.tor.usecase.ObservePrivacyLevelUseCase
import com.nyx.nyxchat.domain.user.ProfilePictureRepository
import com.nyx.nyxchat.domain.user.usecase.GetUserProfileUseCase
import com.nyx.nyxchat.domain.user.usecase.SetProfilePictureUseCase
import com.nyx.nyxchat.domain.user.usecase.UpdateDisplayNameUseCase
import com.nyx.nyxchat.testUser
import com.nyx.nyxchat.ui.security.FakeScreenSecurityRepository
import com.nyx.nyxchat.ui.security.PinStepUpTestKit
import com.nyx.nyxchat.ui.security.typePin
import com.nyx.nyxchat.util.MainDispatcherRule
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.eq
import org.mockito.kotlin.inOrder
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.whenever
import javax.crypto.Cipher

/**
 * Tests for the Settings tab.
 *
 * The three things worth pinning down here are the ones that write to persistent storage:
 * renaming the account, changing the lock timeout, and flipping biometric unlock. The last is
 * the subtlest — enabling has to go through a live `BiometricPrompt` first, disabling must not.
 *
 * The Privacy section adds the "Background delivery" switch, on by default, and says how to allow
 * notifications and full-screen calls when Android does not let Nyx show them
 * (`docs/protocols/push.md`, "Registration").
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SettingsViewModelTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val getUserProfileUseCase: GetUserProfileUseCase = mock()
    private val messageTextSizeRepository: MessageTextSizeRepository = mock { on { size } doReturn MutableStateFlow(MessageTextSize.DEFAULT) }
    private val doubleTapRepository: DoubleTapRepository = mock { on { choice } doReturn MutableStateFlow(DoubleTapChoice.DEFAULT) }
    private val updateDisplayNameUseCase: UpdateDisplayNameUseCase = mock()
    private val setProfilePictureUseCase: SetProfilePictureUseCase = mock()
    private val profilePictures: ProfilePictureRepository = mock { on { observeOwn() } doReturn flowOf(null) }
    private val getBiometricAvailabilityUseCase: GetBiometricAvailabilityUseCase = mock()
    private val setBiometricsEnabledUseCase: SetBiometricsEnabledUseCase = mock()
    private val prepareBiometricEnrolCipherUseCase: PrepareBiometricEnrolCipherUseCase = mock()
    private val enrollBiometricWrapUseCase: EnrollBiometricWrapUseCase = mock()
    private val removeBiometricBlockUseCase: RemoveBiometricBlockUseCase = mock()
    private val cipher: Cipher = Cipher.getInstance("AES/GCM/NoPadding")
    private val getAppLockTimeoutUseCase: GetAppLockTimeoutUseCase = mock()
    private val setAppLockTimeoutUseCase: SetAppLockTimeoutUseCase = mock()
    private val getAvailableLanguagesUseCase: GetAvailableLanguagesUseCase = mock()
    private val setLanguageUseCase: SetLanguageUseCase = mock()
    private val getBackgroundDeliverySettingUseCase: GetBackgroundDeliverySettingUseCase = mock()
    private val getNotificationAccessUseCase: GetNotificationAccessUseCase = mock()
    private val getLinkPreviewEnabledUseCase: GetLinkPreviewEnabledUseCase = mock()
    private val setLinkPreviewEnabledUseCase: SetLinkPreviewEnabledUseCase = mock()
    private val getIncognitoKeyboardEnabledUseCase: GetIncognitoKeyboardEnabledUseCase = mock()
    private val setIncognitoKeyboardEnabledUseCase: SetIncognitoKeyboardEnabledUseCase = mock()
    private val screenSecurityRepository = FakeScreenSecurityRepository()
    private val setScreenSecurityUseCase = SetScreenSecurityUseCase(screenSecurityRepository)
    private val getMediaQualityUseCase: GetMediaQualityUseCase = mock()
    private val setMediaQualityUseCase: SetMediaQualityUseCase = mock()
    private val hasSecureLockScreenUseCase: HasSecureLockScreenUseCase = mock()

    private companion object {
        const val NAME = "Mark Anderson"
        val ENGLISH = Language(code = "en", displayName = "English", isSelected = true)
        val SERBIAN = Language(code = "sr", displayName = "Srpski")
    }

    private fun user(
        displayName: String = NAME,
        biometricsEnabled: Boolean = false,
    ) = testUser(displayName, biometricsEnabled)

    private var stepUpKit = PinStepUpTestKit()

    private fun viewModel(savedStateHandle: SavedStateHandle = SavedStateHandle()) = SettingsViewModel(
        getUserProfileUseCase = getUserProfileUseCase,
        updateDisplayNameUseCase = updateDisplayNameUseCase,
        setProfilePictureUseCase = setProfilePictureUseCase,
        profilePictures = profilePictures,
        getBiometricAvailabilityUseCase = getBiometricAvailabilityUseCase,
        setBiometricsEnabledUseCase = setBiometricsEnabledUseCase,
        prepareBiometricEnrolCipherUseCase = prepareBiometricEnrolCipherUseCase,
        enrollBiometricWrapUseCase = enrollBiometricWrapUseCase,
        removeBiometricBlockUseCase = removeBiometricBlockUseCase,
        getAppLockTimeoutUseCase = getAppLockTimeoutUseCase,
        setAppLockTimeoutUseCase = setAppLockTimeoutUseCase,
        getAvailableLanguagesUseCase = getAvailableLanguagesUseCase,
        setLanguageUseCase = setLanguageUseCase,
        getBackgroundDeliverySettingUseCase = getBackgroundDeliverySettingUseCase,
        getNotificationAccessUseCase = getNotificationAccessUseCase,
        getLinkPreviewEnabledUseCase = getLinkPreviewEnabledUseCase,
        setLinkPreviewEnabledUseCase = setLinkPreviewEnabledUseCase,
        getIncognitoKeyboardEnabledUseCase = getIncognitoKeyboardEnabledUseCase,
        setIncognitoKeyboardEnabledUseCase = setIncognitoKeyboardEnabledUseCase,
        observeScreenSecurityUseCase = ObserveScreenSecurityUseCase(screenSecurityRepository),
        setScreenSecurityUseCase = setScreenSecurityUseCase,
        getMediaQualityUseCase = getMediaQualityUseCase,
        setMediaQualityUseCase = setMediaQualityUseCase,
        getDefaultChatTimerUseCase = mock(),
        setDefaultChatTimerUseCase = mock(),
        observeDoubleTapUseCase = ObserveDoubleTapUseCase(doubleTapRepository),
        observeMessageTextSizeUseCase = ObserveMessageTextSizeUseCase(messageTextSizeRepository),
        setMessageTextSizeUseCase = SetMessageTextSizeUseCase(messageTextSizeRepository),
        setDoubleTapUseCase = SetDoubleTapUseCase(doubleTapRepository),
        hasSecureLockScreenUseCase = hasSecureLockScreenUseCase,
        presenceCheck = mock(),
        capabilities = PlatformCapabilities,
        observePrivacyLevelUseCase = ObservePrivacyLevelUseCase(FakeMediatorRouteRepository()),
        pinStepUp = stepUpKit.pinStepUp,
        savedStateHandle = savedStateHandle,
    )

    @Before
    fun setUp() = runTest {
        whenever(getUserProfileUseCase()).thenReturn(GetUserProfileUseCase.Result.Success(user()))
        whenever(getBiometricAvailabilityUseCase()).thenReturn(GetBiometricAvailabilityUseCase.Result.AVAILABLE)
        whenever(getAppLockTimeoutUseCase()).thenReturn(AppLockTimeout.ONE_MINUTE)
        whenever(getAvailableLanguagesUseCase()).thenReturn(
            GetAvailableLanguagesUseCase.Result.Success(listOf(ENGLISH, SERBIAN)),
        )
        whenever(getBackgroundDeliverySettingUseCase()).thenReturn(BackgroundDeliverySetting(deliveryPossible = true, googlePush = GooglePush.AVAILABLE, batteryRestricted = false))
        whenever(getNotificationAccessUseCase()).thenReturn(NotificationAccess(notificationsEnabled = true, fullScreenIntentBlocked = false))
        whenever(getLinkPreviewEnabledUseCase()).thenReturn(true)
        whenever(getMediaQualityUseCase()).thenReturn(MediaQuality.STANDARD)
        whenever(hasSecureLockScreenUseCase()).thenReturn(true)
        whenever(prepareBiometricEnrolCipherUseCase()).thenReturn(PrepareBiometricEnrolCipherUseCase.Result.Ready(cipher))
        whenever(enrollBiometricWrapUseCase(any())).thenReturn(EnrollBiometricWrapUseCase.Result.Success)
    }

    // loading

    @Test
    fun `should populate every section when the profile loads`() = runTest {
        // Given the default happy-path mocks

        // When
        val vm = viewModel()
        advanceUntilIdle()

        // Then
        val state = vm.uiState.first()
        assertFalse(state.isLoading)
        assertFalse(state.loadFailed)
        assertEquals(NAME, state.displayName)
        assertEquals(AppLockTimeout.ONE_MINUTE, state.lockTimeout)
        assertEquals(ENGLISH, state.currentLanguage)
        assertTrue(state.showBiometricRow)
    }

    @Test
    fun `should show the error path when there is no stored profile`() = runTest {
        // Given the encrypted profile cannot be read
        whenever(getUserProfileUseCase()).thenReturn(GetUserProfileUseCase.Result.NoUser)

        // When
        val vm = viewModel()
        advanceUntilIdle()

        // Then Settings has nothing truthful to render, so this is an error rather than empty
        val state = vm.uiState.first()
        assertFalse(state.isLoading)
        assertTrue(state.loadFailed)
        assertFalse(state.hasContent)
    }

    @Test
    fun `should show the error path when a read throws`() = runTest {
        whenever(getAppLockTimeoutUseCase()).thenThrow(IllegalStateException("read failed"))

        val vm = viewModel()
        advanceUntilIdle()

        val state = vm.uiState.first()
        assertFalse(state.isLoading)
        assertTrue(state.loadFailed)
    }

    // display name

    @Test
    fun `should persist the trimmed display name and close the editor when saving succeeds`() = runTest {
        // Given
        whenever(updateDisplayNameUseCase(any())).thenReturn(UpdateDisplayNameUseCase.Result.Success)
        val vm = viewModel()
        advanceUntilIdle()

        // When
        vm.onEditDisplayNameClicked()
        vm.onDisplayNameDraftChanged("  Renamed User  ")
        vm.onDisplayNameSaveClicked()
        advanceUntilIdle()

        // Then
        val state = vm.uiState.first()
        assertEquals("Renamed User", state.displayName)
        assertFalse(state.isEditingDisplayName)
        assertFalse(state.isSavingDisplayName)
        assertNull(state.displayNameError)
        // The raw draft goes to the use case; trimming is the use case's rule to own.
        verify(updateDisplayNameUseCase).invoke(UpdateDisplayNameUseCase.Params("  Renamed User  "))
    }

    @Test
    fun `should emit DisplayNameSaved when the rename lands`() = runTest {
        // Given
        whenever(updateDisplayNameUseCase(any())).thenReturn(UpdateDisplayNameUseCase.Result.Success)
        val vm = viewModel()
        advanceUntilIdle()

        val events = mutableListOf<SettingsEvent>()
        val collector = launch { vm.events.toList(events) }
        advanceUntilIdle()

        // When
        vm.onEditDisplayNameClicked()
        vm.onDisplayNameDraftChanged("Renamed User")
        vm.onDisplayNameSaveClicked()
        advanceUntilIdle()
        collector.cancel()

        // Then
        assertEquals(listOf(SettingsEvent.DisplayNameSaved), events)
    }

    @Test
    fun `a chosen picture waits for Save and goes without a rename when the name is the same`() = runTest {
        whenever(setProfilePictureUseCase(any())).thenReturn(SetProfilePictureUseCase.Result.SET)
        val vm = viewModel()
        advanceUntilIdle()

        vm.onEditDisplayNameClicked()
        vm.onPictureChosen("content://photo")
        advanceUntilIdle()
        verify(setProfilePictureUseCase, never()).invoke(any())

        vm.onDisplayNameSaveClicked()
        advanceUntilIdle()

        verify(setProfilePictureUseCase).invoke("content://photo")
        verify(updateDisplayNameUseCase, never()).invoke(any())
        assertFalse(vm.uiState.value.isEditingDisplayName)
        assertEquals(null, vm.uiState.value.pictureDraft)
    }

    @Test
    fun `Cancel leaves the picture as it was`() = runTest {
        val vm = viewModel()
        advanceUntilIdle()

        vm.onEditDisplayNameClicked()
        vm.onPictureChosen("content://photo")
        vm.onDisplayNameEditCancelled()
        advanceUntilIdle()

        verify(setProfilePictureUseCase, never()).invoke(any())
        assertEquals(null, vm.uiState.value.pictureDraft)
    }

    @Test
    fun `should close the editor without saving when the trimmed name is unchanged`() = runTest {
        // Given
        val vm = viewModel()
        advanceUntilIdle()
        val current = vm.uiState.value.displayName

        // When
        vm.onEditDisplayNameClicked()
        vm.onDisplayNameDraftChanged("  $current ")
        vm.onDisplayNameSaveClicked()
        advanceUntilIdle()

        // Then
        assertFalse(vm.uiState.value.isEditingDisplayName)
        verify(updateDisplayNameUseCase, never()).invoke(any())
    }

    @Test
    fun `should keep the editor open and surface the reason when the name is empty`() = runTest {
        // Given
        whenever(updateDisplayNameUseCase(any())).thenReturn(
            UpdateDisplayNameUseCase.Result.Invalid(UpdateDisplayNameUseCase.Result.Reason.EMPTY),
        )
        val vm = viewModel()
        advanceUntilIdle()

        // When
        vm.onEditDisplayNameClicked()
        vm.onDisplayNameDraftChanged("   ")
        vm.onDisplayNameSaveClicked()
        advanceUntilIdle()

        // Then the user stays in the editor with their text intact
        val state = vm.uiState.first()
        assertTrue(state.isEditingDisplayName)
        assertEquals(DisplayNameError.EMPTY, state.displayNameError)
        assertEquals(NAME, state.displayName)
    }

    @Test
    fun `should report a save failure without dropping the draft`() = runTest {
        // Given
        whenever(updateDisplayNameUseCase(any())).thenReturn(UpdateDisplayNameUseCase.Result.Error("disk full"))
        val vm = viewModel()
        advanceUntilIdle()

        // When
        vm.onEditDisplayNameClicked()
        vm.onDisplayNameDraftChanged("Renamed User")
        vm.onDisplayNameSaveClicked()
        advanceUntilIdle()

        // Then
        val state = vm.uiState.first()
        assertEquals(DisplayNameError.SAVE_FAILED, state.displayNameError)
        assertEquals("Renamed User", state.displayNameDraft)
        assertTrue(state.isEditingDisplayName)
    }

    @Test
    fun `should restore an in-flight rename from SavedStateHandle after process death`() = runTest {
        // Given the process was killed mid-edit
        val handle = SavedStateHandle(
            mapOf(
                "settings_is_editing_name" to true,
                "settings_display_name_draft" to "Half typed",
            ),
        )

        // When the screen is rebuilt
        val vm = viewModel(handle)
        advanceUntilIdle()

        // Then the user finds their editor exactly where they left it
        val state = vm.uiState.first()
        assertTrue(state.isEditingDisplayName)
        assertEquals("Half typed", state.displayNameDraft)
    }

    // lock timeout

    @Test
    fun `should persist the chosen lock timeout and close the sheet`() = runTest {
        // Given
        whenever(setAppLockTimeoutUseCase(any())).thenReturn(SetAppLockTimeoutUseCase.Result.Success)
        val vm = viewModel()
        advanceUntilIdle()

        // When
        vm.onLockTimeoutClicked()
        vm.onLockTimeoutSelected(AppLockTimeout.FIFTEEN_MINUTES)
        advanceUntilIdle()

        // Then
        val state = vm.uiState.first()
        assertEquals(AppLockTimeout.FIFTEEN_MINUTES, state.lockTimeout)
        assertFalse(state.showLockTimeoutModal)
        assertFalse(state.lockTimeoutError)
        verify(setAppLockTimeoutUseCase).invoke(
            SetAppLockTimeoutUseCase.Params(AppLockTimeout.FIFTEEN_MINUTES),
        )
    }

    @Test
    fun `should roll the displayed lock timeout back when the write fails`() = runTest {
        // Given the preferences write fails
        whenever(setAppLockTimeoutUseCase(any())).thenReturn(SetAppLockTimeoutUseCase.Result.Error("nope"))
        val vm = viewModel()
        advanceUntilIdle()

        // When
        vm.onLockTimeoutSelected(AppLockTimeout.FIFTEEN_MINUTES)
        advanceUntilIdle()

        // Then the row must not claim a longer unlocked window than is actually stored
        val state = vm.uiState.first()
        assertEquals(AppLockTimeout.ONE_MINUTE, state.lockTimeout)
        assertTrue(state.lockTimeoutError)
    }

    // biometrics

    @Test
    fun `should ask for biometric authentication before enabling rather than writing straight away`() = runTest {
        // Given hardware with an enrolled biometric
        val vm = viewModel()
        advanceUntilIdle()

        val events = mutableListOf<SettingsEvent>()
        val collector = launch { vm.events.toList(events) }
        advanceUntilIdle()

        // When the PIN is typed again, as the toggle asks
        vm.onBiometricToggled(true)
        advanceUntilIdle()
        vm.stepUp.typePin()
        advanceUntilIdle()
        collector.cancel()

        // Then the preference is untouched until the prompt is cleared
        val request = events.single() as SettingsEvent.RequestBiometricAuthentication
        assertSame(cipher, request.cipher)
        verifyNoInteractions(setBiometricsEnabledUseCase)
        assertFalse(vm.uiState.first().isBiometricEnabled)
    }

    @Test
    fun `should ask for the PIN again before preparing anything to turn biometrics on`() = runTest {
        // Given an unlocked session, as fresh as it gets
        val vm = viewModel()
        advanceUntilIdle()
        val events = mutableListOf<SettingsEvent>()
        val collector = launch { vm.events.toList(events) }
        advanceUntilIdle()

        // When the toggle is tapped
        vm.onBiometricToggled(true)
        advanceUntilIdle()

        // Then the PIN prompt is up, and no cipher is prepared and no prompt requested
        assertTrue(vm.stepUp.state.value != null)
        verifyNoInteractions(prepareBiometricEnrolCipherUseCase)
        assertTrue(events.isEmpty())
        collector.cancel()
    }

    @Test
    fun `should not turn biometrics on after a wrong PIN, and count it through the PIN check`() = runTest {
        // Given the PIN check refuses
        stepUpKit = PinStepUpTestKit(result = ValidatePinUseCase.Result.InvalidPin)
        val vm = viewModel()
        advanceUntilIdle()
        val events = mutableListOf<SettingsEvent>()
        val collector = launch { vm.events.toList(events) }
        advanceUntilIdle()

        // When
        vm.onBiometricToggled(true)
        advanceUntilIdle()
        vm.stepUp.typePin()
        advanceUntilIdle()
        collector.cancel()

        // Then the check ran once, nothing was prepared, and the prompt is still up
        verify(stepUpKit.validatePin).invoke(ValidatePinUseCase.Params(PinStepUpTestKit.PIN))
        verifyNoInteractions(prepareBiometricEnrolCipherUseCase)
        assertTrue(events.isEmpty())
        assertTrue(vm.stepUp.state.value != null)
    }

    @Test
    fun `should drop the request when the PIN prompt is closed`() = runTest {
        val vm = viewModel()
        advanceUntilIdle()

        vm.onBiometricToggled(true)
        advanceUntilIdle()
        vm.stepUp.dismiss()
        advanceUntilIdle()

        assertNull(vm.stepUp.state.value)
        verifyNoInteractions(prepareBiometricEnrolCipherUseCase)
        verifyNoInteractions(setBiometricsEnabledUseCase)
    }

    @Test
    fun `should persist biometrics once the prompt is cleared`() = runTest {
        // Given
        whenever(setBiometricsEnabledUseCase(any())).thenReturn(SetBiometricsEnabledUseCase.Result.Success)
        val vm = viewModel()
        advanceUntilIdle()

        // When
        vm.onBiometricToggled(true)
        vm.onBiometricAuthenticationSucceeded(cipher)
        advanceUntilIdle()

        // Then
        assertTrue(vm.uiState.first().isBiometricEnabled)
        verify(setBiometricsEnabledUseCase).invoke(SetBiometricsEnabledUseCase.Params(enabled = true))
    }

    @Test
    fun `should disable biometrics immediately without a prompt`() = runTest {
        // Given biometrics are currently on
        whenever(getUserProfileUseCase()).thenReturn(
            GetUserProfileUseCase.Result.Success(user(biometricsEnabled = true)),
        )
        whenever(setBiometricsEnabledUseCase(any())).thenReturn(SetBiometricsEnabledUseCase.Result.Success)
        val vm = viewModel()
        advanceUntilIdle()
        assertTrue(vm.uiState.first().isBiometricEnabled)

        val events = mutableListOf<SettingsEvent>()
        val collector = launch { vm.events.toList(events) }
        advanceUntilIdle()

        // When
        vm.onBiometricToggled(false)
        advanceUntilIdle()
        collector.cancel()

        // Then dropping a convenience never needs proof — no prompt is raised, and the vault's
        // biometric block goes before the preference does
        assertTrue(events.isEmpty())
        assertFalse(vm.uiState.first().isBiometricEnabled)
        val order = inOrder(removeBiometricBlockUseCase, setBiometricsEnabledUseCase)
        order.verify(removeBiometricBlockUseCase).invoke()
        order.verify(setBiometricsEnabledUseCase).invoke(SetBiometricsEnabledUseCase.Params(enabled = false))
    }

    @Test
    fun `should wrap the keys under the prompt's cipher before it stores the preference`() = runTest {
        // Given
        whenever(setBiometricsEnabledUseCase(any())).thenReturn(SetBiometricsEnabledUseCase.Result.Success)
        val vm = viewModel()
        advanceUntilIdle()

        // When
        vm.onBiometricAuthenticationSucceeded(cipher)
        advanceUntilIdle()

        // Then
        val order = inOrder(enrollBiometricWrapUseCase, setBiometricsEnabledUseCase)
        order.verify(enrollBiometricWrapUseCase).invoke(any())
        order.verify(setBiometricsEnabledUseCase).invoke(SetBiometricsEnabledUseCase.Params(enabled = true))
    }

    @Test
    fun `should not store the preference when the keys cannot be wrapped`() = runTest {
        // Given
        whenever(enrollBiometricWrapUseCase(any())).thenReturn(EnrollBiometricWrapUseCase.Result.Error)
        val vm = viewModel()
        advanceUntilIdle()

        // When
        vm.onBiometricAuthenticationSucceeded(cipher)
        advanceUntilIdle()

        // Then
        assertFalse(vm.uiState.first().isBiometricEnabled)
        assertTrue(vm.uiState.first().biometricError)
        verify(setBiometricsEnabledUseCase, never()).invoke(any())
    }

    @Test
    fun `should not store the preference when the prompt returns no cipher`() = runTest {
        val vm = viewModel()
        advanceUntilIdle()

        vm.onBiometricAuthenticationSucceeded(null)
        advanceUntilIdle()

        assertTrue(vm.uiState.first().biometricError)
        verify(enrollBiometricWrapUseCase, never()).invoke(any())
        verify(setBiometricsEnabledUseCase, never()).invoke(any())
    }

    @Test
    fun `should show an error and raise no prompt when the enrolment cipher cannot be made`() = runTest {
        // Given
        whenever(prepareBiometricEnrolCipherUseCase()).thenReturn(PrepareBiometricEnrolCipherUseCase.Result.Error)
        val vm = viewModel()
        advanceUntilIdle()
        val events = mutableListOf<SettingsEvent>()
        val collector = launch { vm.events.toList(events) }
        advanceUntilIdle()

        // When
        vm.onBiometricToggled(true)
        advanceUntilIdle()
        vm.stepUp.typePin()
        advanceUntilIdle()
        collector.cancel()

        // Then
        assertTrue(events.isEmpty())
        assertTrue(vm.uiState.first().biometricError)
    }

    @Test
    fun `should offer device enrolment instead of a prompt when nothing is enrolled`() = runTest {
        // Given hardware is present but the user has no fingerprint or face registered
        whenever(getBiometricAvailabilityUseCase())
            .thenReturn(GetBiometricAvailabilityUseCase.Result.NOT_ENROLLED)
        val vm = viewModel()
        advanceUntilIdle()

        // When
        vm.onBiometricToggled(true)
        advanceUntilIdle()

        // Then
        val state = vm.uiState.first()
        assertTrue(state.showBiometricEnrollmentPrompt)
        assertTrue(state.isAnyModalVisible)
        verifyNoInteractions(setBiometricsEnabledUseCase)
    }

    @Test
    fun `should leave the preference alone when the biometric prompt is cancelled`() = runTest {
        // Given
        val vm = viewModel()
        advanceUntilIdle()

        // When the user backs out of the system prompt
        vm.onBiometricToggled(true)
        vm.onBiometricAuthenticationCancelled()
        advanceUntilIdle()

        // Then nothing is written and no error is shown - cancelling is not a failure
        val state = vm.uiState.first()
        assertFalse(state.isBiometricEnabled)
        assertFalse(state.biometricError)
        verifyNoInteractions(setBiometricsEnabledUseCase)
    }

    @Test
    fun `should surface an error when persisting the biometric preference fails`() = runTest {
        // Given
        whenever(setBiometricsEnabledUseCase(any()))
            .thenReturn(SetBiometricsEnabledUseCase.Result.Error("keystore unavailable"))
        val vm = viewModel()
        advanceUntilIdle()

        // When
        vm.onBiometricAuthenticationSucceeded(cipher)
        advanceUntilIdle()

        // Then the toggle must not claim to be on
        val state = vm.uiState.first()
        assertFalse(state.isBiometricEnabled)
        assertTrue(state.biometricError)
    }

    @Test
    fun `should not show biometrics as on when the device no longer supports it`() = runTest {
        // Given the user enabled biometrics before removing their enrolment
        whenever(getUserProfileUseCase()).thenReturn(
            GetUserProfileUseCase.Result.Success(user(biometricsEnabled = true)),
        )
        whenever(getBiometricAvailabilityUseCase())
            .thenReturn(GetBiometricAvailabilityUseCase.Result.UNSUPPORTED)

        // When
        val vm = viewModel()
        advanceUntilIdle()

        // Then the row is hidden and the toggle does not lie about the current protection
        val state = vm.uiState.first()
        assertFalse(state.showBiometricRow)
        assertFalse(state.isBiometricEnabled)
    }

    @Test
    fun `should report when no activity can handle the biometric enrolment intent`() = runTest {
        // Given a device with biometric hardware but nothing enrolled
        whenever(getBiometricAvailabilityUseCase())
            .thenReturn(GetBiometricAvailabilityUseCase.Result.NOT_ENROLLED)
        val vm = viewModel()
        advanceUntilIdle()

        // When the user accepts the prompt but neither enrolment intent resolves
        vm.onBiometricToggled(true)
        vm.onBiometricEnrollmentAccepted()
        vm.onBiometricEnrollmentLaunchFailed()
        advanceUntilIdle()

        // Then the row says so rather than leaving the user waiting for a screen that never opens
        assertTrue(vm.uiState.first().enrollmentLaunchFailed)
    }

    @Test
    fun `should clear the enrolment failure notice on resume`() = runTest {
        // Given the notice is showing
        whenever(getBiometricAvailabilityUseCase())
            .thenReturn(GetBiometricAvailabilityUseCase.Result.NOT_ENROLLED)
        val vm = viewModel()
        advanceUntilIdle()
        vm.onBiometricEnrollmentLaunchFailed()
        advanceUntilIdle()
        assertTrue(vm.uiState.first().enrollmentLaunchFailed)

        // When the tab comes back to the foreground
        vm.refreshSecurityState()
        advanceUntilIdle()

        // Then the stale notice is gone - availability now says what actually happened
        assertFalse(vm.uiState.first().enrollmentLaunchFailed)
    }

    // language

    @Test
    fun `should apply a new language and move the selection`() = runTest {
        // Given
        whenever(setLanguageUseCase(any())).thenReturn(SetLanguageUseCase.Result.Success)
        val vm = viewModel()
        advanceUntilIdle()

        // When
        vm.onLanguageClicked()
        vm.onLanguageSelected("sr")
        advanceUntilIdle()

        // Then
        val state = vm.uiState.first()
        assertFalse(state.showLanguageModal)
        assertEquals("sr", state.currentLanguage?.code)
        assertTrue(state.availableLanguages.single { it.code == "sr" }.isSelected)
        assertFalse(state.availableLanguages.single { it.code == "en" }.isSelected)
        verify(setLanguageUseCase).invoke(SetLanguageUseCase.Params("sr"))
    }

    // navigation

    @Test
    fun `should emit navigation events for change PIN and terms`() = runTest {
        // Given
        val vm = viewModel()
        advanceUntilIdle()

        val events = mutableListOf<SettingsEvent>()
        val collector = launch { vm.events.toList(events) }
        advanceUntilIdle()

        // When
        vm.onChangePinClicked()
        advanceUntilIdle()
        vm.onTermsClicked()
        advanceUntilIdle()
        collector.cancel()

        // Then
        assertEquals(
            listOf(SettingsEvent.NavigateToChangePin, SettingsEvent.NavigateToTerms),
            events,
        )
    }

    @Test
    fun `should open the duress PIN screen from its row, and carry nothing about it in the state`() = runTest {
        val vm = viewModel()
        advanceUntilIdle()
        val events = mutableListOf<SettingsEvent>()
        val collector = launch { vm.events.toList(events) }
        advanceUntilIdle()

        vm.onDuressPinClicked()
        advanceUntilIdle()
        collector.cancel()

        assertEquals(listOf<SettingsEvent>(SettingsEvent.NavigateToDuressPin), events)
        // The row looks the same whether a duress PIN is set or not: no field of the state names it
        val fields = SettingsUiState::class.java.declaredFields.map { it.name.lowercase() }
        assertTrue("SettingsUiState has a duress field: $fields", fields.none { "duress" in it })
    }

    @Test
    fun `should re-read biometric availability and lock timeout on resume`() = runTest {
        // Given the user leaves for the system settings and enrols a fingerprint
        whenever(getBiometricAvailabilityUseCase())
            .thenReturn(GetBiometricAvailabilityUseCase.Result.NOT_ENROLLED)
        val vm = viewModel()
        advanceUntilIdle()
        assertEquals(
            GetBiometricAvailabilityUseCase.Result.NOT_ENROLLED,
            vm.uiState.first().biometricAvailability,
        )

        whenever(getBiometricAvailabilityUseCase())
            .thenReturn(GetBiometricAvailabilityUseCase.Result.AVAILABLE)
        whenever(getAppLockTimeoutUseCase()).thenReturn(AppLockTimeout.THIRTY_SECONDS)

        // When the tab comes back to the foreground
        vm.refreshSecurityState()
        advanceUntilIdle()

        // Then
        val state = vm.uiState.first()
        assertEquals(GetBiometricAvailabilityUseCase.Result.AVAILABLE, state.biometricAvailability)
        assertEquals(AppLockTimeout.THIRTY_SECONDS, state.lockTimeout)
    }

    @Test
    fun `should never route Settings writes through the onboarding scratch store`() = runTest {
        // Given a full pass over every persisting action on the screen
        whenever(updateDisplayNameUseCase(any())).thenReturn(UpdateDisplayNameUseCase.Result.Success)
        whenever(setAppLockTimeoutUseCase(any())).thenReturn(SetAppLockTimeoutUseCase.Result.Success)
        whenever(setBiometricsEnabledUseCase(any())).thenReturn(SetBiometricsEnabledUseCase.Result.Success)
        val vm = viewModel()
        advanceUntilIdle()

        // When
        vm.onEditDisplayNameClicked()
        vm.onDisplayNameDraftChanged("Renamed")
        vm.onDisplayNameSaveClicked()
        vm.onLockTimeoutSelected(AppLockTimeout.FIVE_MINUTES)
        vm.onBiometricAuthenticationSucceeded(cipher)
        advanceUntilIdle()

        // Then each one reached the repository-backed use case. This is the regression guard
        // for the easy mistake of reaching for SaveUserProfileUseCase / EnableBiometricsUseCase,
        // which write to OnboardingRepositoryImpl's in-memory store and vanish on process death.
        verify(updateDisplayNameUseCase).invoke(any())
        verify(setAppLockTimeoutUseCase).invoke(any())
        verify(setBiometricsEnabledUseCase).invoke(eq(SetBiometricsEnabledUseCase.Params(enabled = true)))
    }

    // privacy

    @Test
    fun `should show nothing missing by default`() = runTest {
        val vm = viewModel()
        advanceUntilIdle()

        assertFalse(vm.uiState.first().isClosedAppDeliveryMissing)
    }

    @Test
    fun `should show the stored incognito keyboard setting and media quality`() = runTest {
        whenever(getIncognitoKeyboardEnabledUseCase()).thenReturn(true)
        whenever(getMediaQualityUseCase()).thenReturn(MediaQuality.HD)

        val vm = viewModel()
        advanceUntilIdle()

        val state = vm.uiState.first()
        assertTrue(state.isIncognitoKeyboardEnabled)
        assertEquals(MediaQuality.HD, state.mediaQuality)
    }

    @Test
    fun `should show that no closed-app delivery exists, and read it again on resume`() = runTest {
        // Given
        whenever(getBackgroundDeliverySettingUseCase()).thenReturn(BackgroundDeliverySetting(deliveryPossible = false, googlePush = GooglePush.ABSENT, batteryRestricted = false))
        val vm = viewModel()
        advanceUntilIdle()
        assertTrue(vm.uiState.first().isClosedAppDeliveryMissing)
        assertEquals(GooglePush.ABSENT, vm.uiState.first().googlePush)

        // When - a push app is installed while Settings is behind another app
        whenever(getBackgroundDeliverySettingUseCase()).thenReturn(BackgroundDeliverySetting(deliveryPossible = true, googlePush = GooglePush.ABSENT, batteryRestricted = false))
        vm.refreshNotificationAccess()
        advanceUntilIdle()

        // Then
        assertFalse(vm.uiState.first().isClosedAppDeliveryMissing)
    }

    @Test
    fun `should say how to allow notifications when they are off`() = runTest {
        // Given
        whenever(getNotificationAccessUseCase()).thenReturn(NotificationAccess(notificationsEnabled = false, fullScreenIntentBlocked = false))
        val vm = viewModel()
        advanceUntilIdle()
        val events = mutableListOf<SettingsEvent>()
        val collector = launch { vm.events.toList(events) }
        advanceUntilIdle()

        // When
        vm.onAllowNotificationsClicked()
        advanceUntilIdle()
        collector.cancel()

        // Then
        assertFalse(vm.uiState.first().notificationsEnabled)
        assertEquals(listOf(SettingsEvent.OpenNotificationSettings), events)
    }

    @Test
    fun `should open the notification switches for calls on the lock screen once a ring was hidden`() = runTest {
        val opened = listOf(false, true).map { hidden ->
            whenever(getNotificationAccessUseCase()).thenReturn(NotificationAccess(notificationsEnabled = true, fullScreenIntentBlocked = false, lockScreenCallsBlocked = true, ringHidden = hidden))
            val vm = viewModel()
            advanceUntilIdle()
            val event = async { vm.events.first() }
            runCurrent()
            vm.onAllowLockScreenCallsClicked()
            event.await()
        }

        assertEquals(listOf(SettingsEvent.OpenOverlaySettings, SettingsEvent.OpenNotificationSettings), opened)
    }

    @Test
    fun `should read notification access again when the screen resumes`() = runTest {
        // Given - notifications were off, and the user allowed them in Android settings
        whenever(getNotificationAccessUseCase()).thenReturn(NotificationAccess(notificationsEnabled = false, fullScreenIntentBlocked = false))
        val vm = viewModel()
        advanceUntilIdle()
        whenever(getNotificationAccessUseCase()).thenReturn(NotificationAccess(notificationsEnabled = true, fullScreenIntentBlocked = false))

        // When
        vm.refreshNotificationAccess()
        advanceUntilIdle()

        // Then
        assertTrue(vm.uiState.first().notificationsEnabled)
    }

    @Test
    fun `should offer the full-screen setting when rings cannot take the full screen`() = runTest {
        // Given
        whenever(getNotificationAccessUseCase()).thenReturn(NotificationAccess(notificationsEnabled = true, fullScreenIntentBlocked = true))
        val vm = viewModel()
        advanceUntilIdle()
        val events = mutableListOf<SettingsEvent>()
        val collector = launch { vm.events.toList(events) }
        advanceUntilIdle()

        // When
        vm.onAllowFullScreenIntentClicked()
        advanceUntilIdle()
        collector.cancel()

        // Then
        assertTrue(vm.uiState.first().showFullScreenIntentOffer)
        assertEquals(listOf(SettingsEvent.OpenFullScreenIntentSettings), events)
    }

    @Test
    fun `should say so when the Android settings screen does not open`() = runTest {
        // Given
        val vm = viewModel()
        advanceUntilIdle()

        // When
        vm.onSystemSettingsLaunchFailed()

        // Then
        assertTrue(vm.uiState.first().systemSettingsLaunchFailed)

        // And a fresh look at the screen clears it
        vm.refreshNotificationAccess()
        advanceUntilIdle()
        assertFalse(vm.uiState.first().systemSettingsLaunchFailed)
    }

    // incognito keyboard, screen lock

    @Test
    fun `should have the incognito keyboard off until the user turns it on`() = runTest {
        val vm = viewModel()
        advanceUntilIdle()

        assertFalse(vm.uiState.first().isIncognitoKeyboardEnabled)
    }

    @Test
    fun `should have screen security on before the user chooses`() = runTest {
        val vm = viewModel()
        advanceUntilIdle()

        assertTrue(vm.uiState.first().isScreenSecurityEnabled)
    }

    @Test
    fun `should store the screen security switch and move it at once`() = runTest {
        val vm = viewModel()
        advanceUntilIdle()

        vm.onScreenSecurityToggled(false)

        assertFalse(vm.uiState.value.isScreenSecurityEnabled)
        assertFalse(screenSecurityRepository.enabled.value)
    }

    @Test
    fun `should store the incognito keyboard switch and move it at once`() = runTest {
        val vm = viewModel()
        advanceUntilIdle()

        vm.onIncognitoKeyboardToggled(true)

        assertTrue(vm.uiState.value.isIncognitoKeyboardEnabled)
        verify(setIncognitoKeyboardEnabledUseCase).invoke(true)
    }

    // double tap

    @Test
    fun `should store the double tap choice, closing the sheet except on React where the emoji is still to pick`() = runTest {
        val vm = viewModel()
        advanceUntilIdle()
        vm.onDoubleTapClicked()

        vm.onDoubleTapSelected(DoubleTapChoice(DoubleTapKind.REACT, "👍"), closeModal = false)
        assertTrue(vm.uiState.value.showDoubleTapModal)
        vm.onDoubleTapSelected(DoubleTapChoice(DoubleTapKind.EDIT), closeModal = true)

        assertFalse(vm.uiState.value.showDoubleTapModal)
        assertEquals(DoubleTapKind.EDIT, vm.uiState.value.doubleTap.kind)
        verify(doubleTapRepository).setChoice(DoubleTapChoice(DoubleTapKind.EDIT))
    }

    @Test
    fun `picking a message text size stores it and keeps the sheet open until it is dismissed`() = runTest {
        val vm = viewModel()
        advanceUntilIdle()
        vm.onMessageTextSizeClicked()
        assertTrue(vm.uiState.value.showMessageTextSizeModal)

        vm.onMessageTextSizeSelected(MessageTextSize.EXTRA_LARGE)

        assertTrue(vm.uiState.value.showMessageTextSizeModal)
        assertEquals(MessageTextSize.EXTRA_LARGE, vm.uiState.value.messageTextSize)
        verify(messageTextSizeRepository).setSize(MessageTextSize.EXTRA_LARGE)

        vm.onMessageTextSizeModalDismissed()

        assertFalse(vm.uiState.value.showMessageTextSizeModal)
        assertEquals(MessageTextSize.EXTRA_LARGE, vm.uiState.value.messageTextSize)
    }

    // media quality (docs/protocols/attachments.md, "On the device")

    @Test
    fun `should show standard media quality until the user chooses HD`() = runTest {
        val vm = viewModel()
        advanceUntilIdle()

        assertEquals(MediaQuality.STANDARD, vm.uiState.first().mediaQuality)
        assertFalse(vm.uiState.first().showMediaQualityModal)
    }

    @Test
    fun `should raise the media quality modal, which counts as a modal for the blur`() = runTest {
        val vm = viewModel()
        advanceUntilIdle()

        vm.onMediaQualityClicked()

        assertTrue(vm.uiState.value.showMediaQualityModal)
        assertTrue(vm.uiState.value.isAnyModalVisible)
        vm.onMediaQualityModalDismissed()
        assertFalse(vm.uiState.value.showMediaQualityModal)
        assertFalse(vm.uiState.value.isAnyModalVisible)
    }

    @Test
    fun `should store the media quality the user picked, close the modal and show it at once`() = runTest {
        val vm = viewModel()
        advanceUntilIdle()
        vm.onMediaQualityClicked()

        vm.onMediaQualitySelected(MediaQuality.HD)

        assertEquals(MediaQuality.HD, vm.uiState.value.mediaQuality)
        assertFalse(vm.uiState.value.showMediaQualityModal)
        verify(setMediaQualityUseCase).invoke(MediaQuality.HD)
    }

    @Test
    fun `should warn in Security while the phone has no screen lock`() = runTest {
        whenever(hasSecureLockScreenUseCase()).thenReturn(false)
        val vm = viewModel()
        advanceUntilIdle()

        assertFalse(vm.uiState.first().hasSecureLockScreen)
        assertTrue("a warning, never a block", vm.uiState.first().hasContent)
    }

    @Test
    fun `should drop the no screen lock warning on resume once a lock is set`() = runTest {
        whenever(hasSecureLockScreenUseCase()).thenReturn(false)
        val vm = viewModel()
        advanceUntilIdle()
        whenever(hasSecureLockScreenUseCase()).thenReturn(true)

        vm.refreshSecurityState()
        advanceUntilIdle()

        assertTrue(vm.uiState.first().hasSecureLockScreen)
    }

    @Test
    fun `should open Android's security settings from the no screen lock row`() = runTest {
        whenever(hasSecureLockScreenUseCase()).thenReturn(false)
        val vm = viewModel()
        advanceUntilIdle()
        val events = mutableListOf<SettingsEvent>()
        val collector = launch { vm.events.toList(events) }
        advanceUntilIdle()

        vm.onSetScreenLockClicked()
        advanceUntilIdle()
        collector.cancel()

        assertEquals(listOf<SettingsEvent>(SettingsEvent.OpenSecuritySettings), events)
    }
}
