package com.nyx.nyxchat.ui

import androidx.compose.runtime.Composable
import androidx.lifecycle.SavedStateHandle
import com.nyx.nyxchat.domain.attachment.model.MediaQuality
import com.nyx.nyxchat.domain.call.CallController
import com.nyx.nyxchat.domain.call.CallLogRepository
import com.nyx.nyxchat.domain.call.CallLogRow
import com.nyx.nyxchat.domain.call.model.CallDirection
import com.nyx.nyxchat.domain.call.model.CallMedia
import com.nyx.nyxchat.domain.call.model.CallOutcome
import com.nyx.nyxchat.domain.call.usecase.DeleteCallsUseCase
import com.nyx.nyxchat.domain.call.usecase.ObserveCallLogUseCase
import com.nyx.nyxchat.domain.call.usecase.ObserveConversationCallsUseCase
import com.nyx.nyxchat.domain.chat.usecase.ObserveDoubleTapUseCase
import com.nyx.nyxchat.domain.chat.usecase.ObserveMessageTextSizeUseCase
import com.nyx.nyxchat.domain.chats.usecase.FilterConversationsUseCase
import com.nyx.nyxchat.domain.chats.usecase.GetConversationsUseCase
import com.nyx.nyxchat.domain.chats.usecase.SearchConversationsUseCase
import com.nyx.nyxchat.domain.conversation.usecase.SetConversationBlockedUseCase
import com.nyx.nyxchat.domain.devices.HistoryState
import com.nyx.nyxchat.domain.devices.PlatformCapabilities
import com.nyx.nyxchat.domain.language.usecase.GetAvailableLanguagesUseCase
import com.nyx.nyxchat.domain.model.ChatFilter
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.model.DoubleTapChoice
import com.nyx.nyxchat.domain.model.Language
import com.nyx.nyxchat.domain.model.MessageTextSize
import com.nyx.nyxchat.domain.notification.model.NotificationAccess
import com.nyx.nyxchat.domain.pay.PaywallGate
import com.nyx.nyxchat.domain.push.model.BackgroundDeliverySetting
import com.nyx.nyxchat.domain.push.model.GooglePush
import com.nyx.nyxchat.domain.repository.DoubleTapRepository
import com.nyx.nyxchat.domain.repository.MessageRepository
import com.nyx.nyxchat.domain.repository.MessageTextSizeRepository
import com.nyx.nyxchat.domain.security.AppLockTimeout
import com.nyx.nyxchat.domain.security.usecase.GetBiometricAvailabilityUseCase
import com.nyx.nyxchat.domain.tor.FakeMediatorRouteRepository
import com.nyx.nyxchat.domain.tor.usecase.ObservePrivacyLevelUseCase
import com.nyx.nyxchat.domain.tor.usecase.ObserveTorForAllUseCase
import com.nyx.nyxchat.domain.user.usecase.GetUserProfileUseCase
import com.nyx.nyxchat.testUser
import com.nyx.nyxchat.ui.calls.CallsScreen
import com.nyx.nyxchat.ui.calls.CallsViewModel
import com.nyx.nyxchat.ui.chat.ChatCallViewModel
import com.nyx.nyxchat.ui.chats.ChatMoveBannerViewModel
import com.nyx.nyxchat.ui.chats.ChatsScreen
import com.nyx.nyxchat.ui.chats.ChatsViewModel
import com.nyx.nyxchat.ui.chats.HistoryBannerViewModel
import com.nyx.nyxchat.ui.navigation.NavigationHandler
import com.nyx.nyxchat.ui.security.FakeScreenSecurityRepository
import com.nyx.nyxchat.ui.security.PinStepUpTestKit
import com.nyx.nyxchat.ui.selection.SelectionTestRig
import com.nyx.nyxchat.ui.selection.selectionConversation
import com.nyx.nyxchat.ui.settings.SettingsScreen
import com.nyx.nyxchat.ui.settings.SettingsViewModel
import com.nyx.nyxchat.ui.whistles.WhistlesScreen
import com.nyx.nyxchat.ui.whistles.WhistlesViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.mockito.kotlin.any
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever

/** The four tabs as the app composes them, over view models whose lists hold [rows] rows. */
internal object TabScreens {

    fun chats(rows: Int, filter: ChatFilter = ChatFilter.ALL): @Composable () -> Unit {
        val repository = mock<MessageRepository>()
        val unread = conversations(rows, ConversationType.DIRECT, "Friend").map { it.copy(unreadCount = 1) }
        whenever(repository.getConversations()).thenReturn(flowOf(unread))
        val rig = SelectionTestRig(Dispatchers.Unconfined)
        val filtering = FilterConversationsUseCase()
        val viewModel = runBlocking {
            ChatsViewModel(
                mock { onBlocking { invoke() } doReturn GetUserProfileUseCase.Result.NoUser },
                GetConversationsUseCase(repository),
                filtering,
                SearchConversationsUseCase(filtering),
                mock { onBlocking { invoke() } doReturn flowOf(emptyList()) },
                mock { onBlocking { invoke(any()) } doReturn flowOf(emptyList()) },
                mock { onBlocking { invoke(any()) } doReturn flowOf(emptyList()) },
                mock(),
                mock { onBlocking { invoke() } doReturn flowOf(emptyMap()) },
                mock { onBlocking { invoke() } doReturn flowOf(emptySet()) },
                mock<NavigationHandler>(),
                NewConversationRoutes(mock(), mock(), mock(), PaywallGate.Open),
                rig.matchHiddenCode,
                com.nyx.nyxchat.domain.hidden.HiddenReveal(),
                rig.factory,
                PlatformCapabilities,
            )
        }
        viewModel.onFilterSelected(filter)
        val banner = ChatMoveBannerViewModel(mock(), mock())
        val history = HistoryBannerViewModel(mock { on { state } doReturn MutableStateFlow<HistoryState?>(null) })
        return { ChatsScreen(viewModel = viewModel, moveBanner = banner, historyBanner = history) }
    }

    fun whistles(rows: Int): @Composable () -> Unit {
        val repository = mock<MessageRepository>()
        whenever(repository.getConversations()).thenReturn(flowOf(conversations(rows, ConversationType.WHISTLE, "Newsroom")))
        val viewModel = WhistlesViewModel(
            getConversationsUseCase = GetConversationsUseCase(repository),
            navigationHandler = mock(),
            newConversationRoutes = NewConversationRoutes(mock(), mock(), mock(), PaywallGate.Open),
            selectionFactory = SelectionTestRig(Dispatchers.Unconfined).factory,
        )
        return { WhistlesScreen(viewModel = viewModel) }
    }

    fun calls(rows: Int, onModal: (Boolean) -> Unit = {}): @Composable () -> Unit {
        val log = List(rows) { CallLogRow("call$it", "c", "Caller $it", CallDirection.INCOMING, CallMedia.AUDIO, CallOutcome.MISSED, 1L, null, canCall = true) }
        val repository = mock<CallLogRepository> { on { observeAll() } doReturn MutableStateFlow(log) }
        val viewModel = CallsViewModel(ObserveCallLogUseCase(repository), DeleteCallsUseCase(repository))
        val controller = mock<CallController> { on { available } doReturn MutableStateFlow(true) }
        val callViewModel = ChatCallViewModel(
            controller = dagger.Lazy { controller },
            observeTorForAll = ObserveTorForAllUseCase(FakeMediatorRouteRepository()),
            setBlocked = SetConversationBlockedUseCase(mock(), mock()),
            observeCalls = ObserveConversationCallsUseCase(mock()),
            mailboxDids = mock(),
            paywall = PaywallGate.Open,
        )
        return { CallsScreen(viewModel = viewModel, callViewModel = callViewModel, onModalStateChanged = onModal) }
    }

    fun settings(): @Composable () -> Unit {
        val viewModel = settingsViewModel()
        return { SettingsScreen(viewModel = viewModel, backupReminderRow = {}, appearanceRow = {}, subscriptionSection = {}, diagnosticsRows = {}) }
    }

    private fun conversations(count: Int, type: ConversationType, name: String): List<Conversation> = List(count) { selectionConversation("$name $it", type) }

    private fun settingsViewModel(): SettingsViewModel {
        val messageTextSize = mock<MessageTextSizeRepository> { on { size } doReturn MutableStateFlow(MessageTextSize.DEFAULT) }
        val doubleTap = mock<DoubleTapRepository> { on { choice } doReturn MutableStateFlow(DoubleTapChoice.DEFAULT) }
        return runBlocking {
            SettingsViewModel(
                getUserProfileUseCase = mock { onBlocking { invoke() } doReturn GetUserProfileUseCase.Result.Success(testUser("Mark Anderson")) },
                updateDisplayNameUseCase = mock(),
                setProfilePictureUseCase = mock(),
                profilePictures = mock { on { observeOwn() } doReturn flowOf(null) },
                getBiometricAvailabilityUseCase = mock { onBlocking { invoke() } doReturn GetBiometricAvailabilityUseCase.Result.AVAILABLE },
                setBiometricsEnabledUseCase = mock(),
                prepareBiometricEnrolCipherUseCase = mock(),
                enrollBiometricWrapUseCase = mock(),
                removeBiometricBlockUseCase = mock(),
                getAppLockTimeoutUseCase = mock { onBlocking { invoke() } doReturn AppLockTimeout.ONE_MINUTE },
                setAppLockTimeoutUseCase = mock(),
                getAvailableLanguagesUseCase = mock { onBlocking { invoke() } doReturn GetAvailableLanguagesUseCase.Result.Success(listOf(Language("en", "English", true))) },
                setLanguageUseCase = mock(),
                getBackgroundDeliverySettingUseCase = mock { onBlocking { invoke() } doReturn BackgroundDeliverySetting(deliveryPossible = true, googlePush = GooglePush.AVAILABLE, batteryRestricted = false) },
                getNotificationAccessUseCase = mock { onBlocking { invoke() } doReturn NotificationAccess(notificationsEnabled = true, fullScreenIntentBlocked = false) },
                getLinkPreviewEnabledUseCase = mock(),
                setLinkPreviewEnabledUseCase = mock(),
                getIncognitoKeyboardEnabledUseCase = mock(),
                setIncognitoKeyboardEnabledUseCase = mock(),
                observeScreenSecurityUseCase = com.nyx.nyxchat.domain.security.usecase.ObserveScreenSecurityUseCase(FakeScreenSecurityRepository()),
                setScreenSecurityUseCase = com.nyx.nyxchat.domain.security.usecase.SetScreenSecurityUseCase(FakeScreenSecurityRepository()),
                getMediaQualityUseCase = mock { onBlocking { invoke() } doReturn MediaQuality.STANDARD },
                setMediaQualityUseCase = mock(),
                getDefaultChatTimerUseCase = mock(),
                setDefaultChatTimerUseCase = mock(),
                observeDoubleTapUseCase = ObserveDoubleTapUseCase(doubleTap),
                observeMessageTextSizeUseCase = ObserveMessageTextSizeUseCase(messageTextSize),
                setMessageTextSizeUseCase = mock(),
                setDoubleTapUseCase = mock(),
                hasSecureLockScreenUseCase = mock(),
                presenceCheck = mock(),
                capabilities = PlatformCapabilities,
                observePrivacyLevelUseCase = ObservePrivacyLevelUseCase(FakeMediatorRouteRepository()),
                pinStepUp = PinStepUpTestKit().pinStepUp,
                savedStateHandle = SavedStateHandle(),
            )
        }
    }
}
