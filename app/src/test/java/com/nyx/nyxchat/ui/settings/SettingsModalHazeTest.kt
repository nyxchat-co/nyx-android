package com.nyx.nyxchat.ui.settings

import androidx.lifecycle.SavedStateHandle
import com.nyx.nyxchat.TestNyxChatApplication
import com.nyx.nyxchat.domain.attachment.model.MediaQuality
import com.nyx.nyxchat.domain.attachment.usecase.GetMediaQualityUseCase
import com.nyx.nyxchat.domain.attachment.usecase.SetMediaQualityUseCase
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
import com.nyx.nyxchat.domain.user.usecase.GetUserProfileUseCase
import com.nyx.nyxchat.domain.user.usecase.UpdateDisplayNameUseCase
import com.nyx.nyxchat.testUser
import com.nyx.nyxchat.ui.ComposeSemanticsHost
import com.nyx.nyxchat.ui.security.FakeScreenSecurityRepository
import com.nyx.nyxchat.ui.security.PinStepUpTestKit
import com.nyx.nyxchat.ui.theme.MyApplicationTheme
import dev.chrisbanes.haze.HazeState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The blur behind every modal the Settings tab raises: the language list, the lock timeout and
 * the "no biometrics enrolled" prompt. `SettingsScreen` is composed over its real ViewModel, and
 * each modal's backdrop (`hazeEffect`) registers an area on the state the host hands the screen,
 * so a modal that is not given the state leaves the area count at zero, as the language list did.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class)
class SettingsModalHazeTest {

    private val getUserProfileUseCase: GetUserProfileUseCase = mock()
    private val getBiometricAvailabilityUseCase: GetBiometricAvailabilityUseCase = mock()
    private val getAppLockTimeoutUseCase: GetAppLockTimeoutUseCase = mock()
    private val getAvailableLanguagesUseCase: GetAvailableLanguagesUseCase = mock()
    private val getBackgroundDeliverySettingUseCase: GetBackgroundDeliverySettingUseCase = mock()
    private val getNotificationAccessUseCase: GetNotificationAccessUseCase = mock()
    private val getMediaQualityUseCase: GetMediaQualityUseCase = mock()

    private fun viewModel(
        availability: GetBiometricAvailabilityUseCase.Result = GetBiometricAvailabilityUseCase.Result.AVAILABLE,
    ): SettingsViewModel {
        runBlocking {
            whenever(getUserProfileUseCase()).thenReturn(
                GetUserProfileUseCase.Result.Success(
                    testUser("Mark Anderson"),
                ),
            )
            whenever(getBiometricAvailabilityUseCase()).thenReturn(availability)
            whenever(getAppLockTimeoutUseCase()).thenReturn(AppLockTimeout.ONE_MINUTE)
            whenever(getAvailableLanguagesUseCase()).thenReturn(
                GetAvailableLanguagesUseCase.Result.Success(
                    listOf(Language(code = "en", displayName = "English", isSelected = true)),
                ),
            )
            whenever(getBackgroundDeliverySettingUseCase()).thenReturn(
                BackgroundDeliverySetting(deliveryPossible = true, googlePush = GooglePush.AVAILABLE, batteryRestricted = false),
            )
            whenever(getNotificationAccessUseCase()).thenReturn(
                NotificationAccess(notificationsEnabled = true, fullScreenIntentBlocked = false),
            )
            whenever(getMediaQualityUseCase()).thenReturn(MediaQuality.STANDARD)
        }
        val messageTextSizeRepository = mock<MessageTextSizeRepository> { on { size } doReturn MutableStateFlow(MessageTextSize.DEFAULT) }
        val doubleTap = mock<DoubleTapRepository> { on { choice } doReturn MutableStateFlow(DoubleTapChoice.DEFAULT) }
        return SettingsViewModel(
            getUserProfileUseCase = getUserProfileUseCase,
            updateDisplayNameUseCase = mock<UpdateDisplayNameUseCase>(),
            setProfilePictureUseCase = mock(),
            profilePictures = mock { on { observeOwn() } doReturn flowOf(null) },
            getBiometricAvailabilityUseCase = getBiometricAvailabilityUseCase,
            setBiometricsEnabledUseCase = mock<SetBiometricsEnabledUseCase>(),
            prepareBiometricEnrolCipherUseCase = mock(),
            enrollBiometricWrapUseCase = mock(),
            removeBiometricBlockUseCase = mock(),
            getAppLockTimeoutUseCase = getAppLockTimeoutUseCase,
            setAppLockTimeoutUseCase = mock<SetAppLockTimeoutUseCase>(),
            getAvailableLanguagesUseCase = getAvailableLanguagesUseCase,
            setLanguageUseCase = mock<SetLanguageUseCase>(),
            getBackgroundDeliverySettingUseCase = getBackgroundDeliverySettingUseCase,
            getNotificationAccessUseCase = getNotificationAccessUseCase,
            getLinkPreviewEnabledUseCase = mock<GetLinkPreviewEnabledUseCase>(),
            setLinkPreviewEnabledUseCase = mock<SetLinkPreviewEnabledUseCase>(),
            getIncognitoKeyboardEnabledUseCase = mock<GetIncognitoKeyboardEnabledUseCase>(),
            setIncognitoKeyboardEnabledUseCase = mock<SetIncognitoKeyboardEnabledUseCase>(),
            observeScreenSecurityUseCase = ObserveScreenSecurityUseCase(FakeScreenSecurityRepository()),
            setScreenSecurityUseCase = SetScreenSecurityUseCase(FakeScreenSecurityRepository()),
            getMediaQualityUseCase = getMediaQualityUseCase,
            setMediaQualityUseCase = mock<SetMediaQualityUseCase>(),
            getDefaultChatTimerUseCase = mock(),
            setDefaultChatTimerUseCase = mock(),
            observeDoubleTapUseCase = ObserveDoubleTapUseCase(doubleTap),
            observeMessageTextSizeUseCase = ObserveMessageTextSizeUseCase(messageTextSizeRepository),
            setMessageTextSizeUseCase = SetMessageTextSizeUseCase(messageTextSizeRepository),
            setDoubleTapUseCase = SetDoubleTapUseCase(doubleTap),
            hasSecureLockScreenUseCase = mock<HasSecureLockScreenUseCase>(),
            presenceCheck = mock(),
            capabilities = PlatformCapabilities,
            observePrivacyLevelUseCase = ObservePrivacyLevelUseCase(FakeMediatorRouteRepository()),
            pinStepUp = PinStepUpTestKit().pinStepUp,
            savedStateHandle = SavedStateHandle(),
        )
    }

    @Test
    fun `should blur behind the language modal, and drop the blur when it closes`() {
        val vm = viewModel()
        val modal = HazeState()
        ComposeSemanticsHost {
            MyApplicationTheme { SettingsScreen(viewModel = vm, modalHazeState = modal, backupReminderRow = {}, appearanceRow = {}, subscriptionSection = {}, diagnosticsRows = {}) }
        }.use { host ->
            assertEquals("nothing is open yet", 0, modal.areas.size)

            vm.onLanguageClicked()
            host.settle()
            assertEquals("the language modal's backdrop", 1, modal.areas.size)

            vm.onLanguageModalDismissed()
            host.settle()
            assertEquals("closed", 0, modal.areas.size)
        }
    }

    @Test
    fun `should blur behind the lock timeout modal`() {
        val vm = viewModel()
        val modal = HazeState()
        ComposeSemanticsHost {
            MyApplicationTheme { SettingsScreen(viewModel = vm, modalHazeState = modal, backupReminderRow = {}, appearanceRow = {}, subscriptionSection = {}, diagnosticsRows = {}) }
        }.use { host ->
            vm.onLockTimeoutClicked()
            host.settle()

            assertEquals(1, modal.areas.size)
        }
    }

    @Test
    fun `should blur behind the media quality modal, and drop the blur when a level is picked`() {
        val vm = viewModel()
        val modal = HazeState()
        ComposeSemanticsHost {
            MyApplicationTheme { SettingsScreen(viewModel = vm, modalHazeState = modal, backupReminderRow = {}, appearanceRow = {}, subscriptionSection = {}, diagnosticsRows = {}) }
        }.use { host ->
            vm.onMediaQualityClicked()
            host.settle()
            assertEquals(1, modal.areas.size)

            vm.onMediaQualitySelected(MediaQuality.HD)
            host.settle()

            assertEquals("closed", 0, modal.areas.size)
            // The Chats section shows the level as the row's value
            assertTrue(host.hasText("HD"))
        }
    }

    @Test
    fun `should blur behind the biometric enrolment prompt`() {
        val vm = viewModel(availability = GetBiometricAvailabilityUseCase.Result.NOT_ENROLLED)
        val modal = HazeState()
        ComposeSemanticsHost {
            MyApplicationTheme { SettingsScreen(viewModel = vm, modalHazeState = modal, backupReminderRow = {}, appearanceRow = {}, subscriptionSection = {}, diagnosticsRows = {}) }
        }.use { host ->
            vm.onBiometricToggled(true)
            host.settle()

            assertEquals(1, modal.areas.size)
        }
    }
}
