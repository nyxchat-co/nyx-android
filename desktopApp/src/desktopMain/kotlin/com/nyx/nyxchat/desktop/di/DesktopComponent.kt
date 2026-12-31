package com.nyx.nyxchat.desktop.di

import com.nyx.nyxchat.ui.navigation.NavigationHandlerImpl
import com.nyx.nyxchat.data.attachments.AttachmentFileStore
import com.nyx.nyxchat.data.attachments.media.VoiceRecorder
import com.nyx.nyxchat.data.attachments.view.DesktopPictures
import com.nyx.nyxchat.data.local.preferences.UserPreferences
import com.nyx.nyxchat.data.websocket.WebSocketManager
import com.nyx.nyxchat.desktop.ports.DesktopLanguageRepository
import com.nyx.nyxchat.desktop.files.ComposerInbox
import com.nyx.nyxchat.desktop.files.DesktopAttachmentDrag
import com.nyx.nyxchat.desktop.media.DesktopVideo
import com.nyx.nyxchat.desktop.media.DesktopVoice
import com.nyx.nyxchat.desktop.media.DesktopVoicePlayback
import com.nyx.nyxchat.desktop.shell.CallHangup
import com.nyx.nyxchat.desktop.shell.ChatTimers
import com.nyx.nyxchat.desktop.shell.DesktopIncomingNotifier
import com.nyx.nyxchat.desktop.window.DesktopScreenShare
import com.nyx.nyxchat.desktop.network.DesktopNetwork
import com.nyx.nyxchat.desktop.shell.DesktopTray
import com.nyx.nyxchat.desktop.shell.ChatOrder
import com.nyx.nyxchat.desktop.shell.ShellCommands
import com.nyx.nyxchat.desktop.shell.WindowFocus
import com.nyx.nyxchat.desktop.storage.OpenFiles
import com.nyx.nyxchat.domain.pay.PaywallRequests
import com.nyx.nyxchat.domain.auth.AuthenticationStateManager
import com.nyx.nyxchat.domain.auth.KeyGate
import com.nyx.nyxchat.domain.websocket.WebSocketInitializer
import com.nyx.nyxchat.domain.auth.PinProtector
import com.nyx.nyxchat.domain.appearance.usecase.ObserveThemeModeUseCase
import com.nyx.nyxchat.domain.chat.usecase.ObserveMessageTextSizeUseCase
import com.nyx.nyxchat.domain.devices.DeviceBook
import com.nyx.nyxchat.domain.devices.FetchHistoryUseCase
import com.nyx.nyxchat.domain.devices.JoinProgress
import com.nyx.nyxchat.domain.devices.OwedHistory
import com.nyx.nyxchat.domain.message.usecase.RunMessageExpiryUseCase
import com.nyx.nyxchat.domain.security.usecase.ObserveScreenSecurityUseCase
import com.nyx.nyxchat.domain.call.CallController
import com.nyx.nyxchat.domain.gcall.GroupCallController
import com.nyx.nyxchat.domain.onboarding.usecase.GetStartDestinationUseCase
import com.nyx.nyxchat.domain.repository.UserRepository
import com.nyx.nyxchat.domain.security.DuressResponse
import com.nyx.nyxchat.domain.security.SessionLock
import com.nyx.nyxchat.domain.security.VaultDestroyer
import com.nyx.nyxchat.domain.transfer.DeviceWipe
import com.nyx.nyxchat.ui.attachmentviewer.ViewOnceCapture
import com.nyx.nyxchat.ui.call.CallDeviceSelector
import com.nyx.nyxchat.desktop.storage.DesktopSettings
import com.nyx.nyxchat.desktop.update.DesktopUpdateController
import com.nyx.nyxchat.ui.inapp.InAppNotifier
import com.nyx.nyxchat.ui.modal.GlobalModalManager
import com.nyx.nyxchat.domain.conversation.usecase.ObserveUnreadCountUseCase
import com.nyx.nyxchat.domain.websocket.usecase.ObserveUpdateRequiredUseCase
import dagger.Component
import javax.inject.Singleton

@Singleton
@Component(modules = [CallModule::class, DaoModule::class, DatabaseModule::class, DataModule::class, DispatcherModule::class, MediaModule::class, NetworkModule::class, PlatformModule::class, PortsModule::class, PreferencesModule::class, SharedBindingsModule::class, StorageModule::class, VaultModule::class, VoiceModule::class])
interface DesktopComponent {
    val languages: DesktopLanguageRepository

    val pinProtector: PinProtector

    val vaultDestroyer: VaultDestroyer

    val deviceWipe: DeviceWipe

    val duressResponse: DuressResponse

    val sessionLock: SessionLock

    val keyGate: KeyGate

    val calls: CallController

    val groupCalls: GroupCallController

    val joinProgress: JoinProgress

    val devices: DeviceBook

    val paywallRequests: PaywallRequests

    val callDevices: CallDeviceSelector

    val screenShare: DesktopScreenShare

    val startDestination: GetStartDestinationUseCase

    val authState: AuthenticationStateManager

    val users: UserRepository

    val tray: DesktopTray

    val network: DesktopNetwork

    val notifier: DesktopIncomingNotifier

    val windowFocus: WindowFocus

    val shellCommands: ShellCommands

    /** The one the view models send their navigation to. */
    val navigationHandler: NavigationHandlerImpl

    /** Built at start, as the phone's MainActivity does: it registers the inbound handlers and dials once a session opens. */
    val webSocketInitializer: WebSocketInitializer

    val webSocketManager: WebSocketManager

    val userPreferences: UserPreferences

    val attachmentFiles: AttachmentFileStore

    val voiceRecorder: VoiceRecorder

    val voicePlayback: DesktopVoicePlayback

    val video: DesktopVideo

    val fetchHistory: FetchHistoryUseCase

    val owedHistory: OwedHistory

    val callHangup: CallHangup

    val runMessageExpiry: RunMessageExpiryUseCase

    val observeThemeMode: ObserveThemeModeUseCase
    val observeUnreadCount: ObserveUnreadCountUseCase

    val observeMessageTextSize: ObserveMessageTextSizeUseCase

    val observeScreenSecurity: ObserveScreenSecurityUseCase

    val chatOrder: ChatOrder

    val composerInbox: ComposerInbox

    val attachmentDrag: DesktopAttachmentDrag

    val voice: DesktopVoice

    val inApp: InAppNotifier

    val desktopSettings: DesktopSettings

    val globalModals: GlobalModalManager

    val observeUpdateRequired: ObserveUpdateRequiredUseCase

    /** Fetches what the mediator announces and holds the soft update banner's state. */
    val desktopUpdates: DesktopUpdateController

    val pictures: DesktopPictures

    val chatTimers: ChatTimers

    val viewOnceCapture: ViewOnceCapture

    val openFiles: OpenFiles

    fun viewModelComponentFactory(): ViewModelComponent.Factory

    @Component.Factory
    interface Factory {
        fun create(storage: StorageModule): DesktopComponent
    }
}
