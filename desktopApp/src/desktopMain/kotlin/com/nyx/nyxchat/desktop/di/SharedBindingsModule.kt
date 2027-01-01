package com.nyx.nyxchat.desktop.di

import com.nyx.nyxchat.data.sync.OwnDeviceCallWords
import com.nyx.nyxchat.domain.call.CallHandledSync
import com.nyx.nyxchat.domain.tor.LevelChange
import com.nyx.nyxchat.domain.whistle.MailboxLinkState
import com.nyx.nyxchat.data.whistle.MailboxLinks
import com.nyx.nyxchat.domain.whistle.MailboxRetries
import com.nyx.nyxchat.domain.message.usecase.RetryFailedMessagesUseCase
import com.nyx.nyxchat.data.pay.RoomActiveChats
import com.nyx.nyxchat.data.repository.DidRebindReceiver
import com.nyx.nyxchat.data.whistle.AccountSession
import com.nyx.nyxchat.domain.invite.handler.InvitationPrompter
import com.nyx.nyxchat.domain.pay.ActiveChats
import com.nyx.nyxchat.domain.pay.PayEngine
import com.nyx.nyxchat.domain.pay.PaySession
import com.nyx.nyxchat.domain.rebind.DidRebind
import com.nyx.nyxchat.domain.whistle.WhistleSession
import com.nyx.nyxchat.ui.modal.GlobalModalManager
import com.nyx.nyxchat.data.attachments.control.BlobControl
import com.nyx.nyxchat.data.attachments.control.BlobGrants
import com.nyx.nyxchat.data.attachments.transfer.LinkedAccount
import com.nyx.nyxchat.data.attachments.transfer.MailboxChats
import com.nyx.nyxchat.data.attachments.transfer.OutgoingAttachments
import com.nyx.nyxchat.data.attachments.transfer.RoomLinkedAccount
import com.nyx.nyxchat.data.attachments.transfer.RoomMailboxChats
import com.nyx.nyxchat.data.attachments.transfer.RoomOutgoingAttachments
import com.nyx.nyxchat.data.attachments.transfer.TorWhistleBlobLanes
import com.nyx.nyxchat.data.attachments.transfer.WhistleBlobLanes
import com.nyx.nyxchat.data.backup.RestoreMarker
import com.nyx.nyxchat.data.backup.RestoredHistory
import com.nyx.nyxchat.data.backup.UserRestoreMarker
import com.nyx.nyxchat.data.backup.UserRestoredHistory
import com.nyx.nyxchat.data.call.CallLogRepositoryImpl
import com.nyx.nyxchat.data.control.NaviaControlWire
import com.nyx.nyxchat.data.crypto.KeyVault
import com.nyx.nyxchat.data.devices.AccountDeleteSync
import com.nyx.nyxchat.data.devices.LeftSync
import com.nyx.nyxchat.data.devices.ListsDeviceWithdrawal
import com.nyx.nyxchat.data.devices.ContactRows
import com.nyx.nyxchat.data.devices.DeviceDirectory
import com.nyx.nyxchat.data.devices.DeviceLists
import com.nyx.nyxchat.data.devices.Introductions
import com.nyx.nyxchat.data.devices.LeaveAccount
import com.nyx.nyxchat.data.devices.LinkFrameTaker
import com.nyx.nyxchat.data.devices.LinkSyncItems
import com.nyx.nyxchat.data.devices.LinkedRootMove
import com.nyx.nyxchat.data.devices.NaviaLinkTransport
import com.nyx.nyxchat.data.devices.LeaveWhenClosed
import com.nyx.nyxchat.data.devices.DeviceClosings
import com.nyx.nyxchat.data.devices.MediatorDidCloser
import com.nyx.nyxchat.data.devices.NaviaCloser
import com.nyx.nyxchat.data.devices.NaviaListSigner
import com.nyx.nyxchat.data.devices.NewContactRingsImpl
import com.nyx.nyxchat.data.devices.OutboxSyncQueue
import com.nyx.nyxchat.data.devices.OwnDeviceLists
import com.nyx.nyxchat.data.devices.OwnRootChats
import com.nyx.nyxchat.data.devices.RatchetSpareSessions
import com.nyx.nyxchat.data.devices.NewMailboxWait
import com.nyx.nyxchat.data.devices.RoomDeviceBook
import com.nyx.nyxchat.data.devices.RoomDeviceReceiveDids
import com.nyx.nyxchat.data.devices.RoomChatSetups
import com.nyx.nyxchat.data.devices.RoomLinkedDevices
import com.nyx.nyxchat.data.devices.RoomRelinkMarks
import com.nyx.nyxchat.data.devices.DefaultNetworkChanges
import com.nyx.nyxchat.data.devices.StoredHistoryArrival
import com.nyx.nyxchat.data.devices.StoredMainDeviceLevel
import com.nyx.nyxchat.data.devices.UserMainReplacedGuard
import com.nyx.nyxchat.data.directory.DirectoryTransport
import com.nyx.nyxchat.data.directory.TorDirectoryTransport
import com.nyx.nyxchat.data.gcall.GroupCallRepositoryImpl
import com.nyx.nyxchat.data.local.preferences.AutoDownloadPreferences
import com.nyx.nyxchat.data.local.preferences.UserAutoDownloadPreferences
import com.nyx.nyxchat.data.pay.AnchoredDirectoryKeys
import com.nyx.nyxchat.data.pay.CodeEntitlementSource
import com.nyx.nyxchat.data.pay.MediatorFundTransport
import com.nyx.nyxchat.data.pay.MediatorPayKeysSource
import com.nyx.nyxchat.data.pay.MediatorSessionEnforce
import com.nyx.nyxchat.data.pay.NaviaPayCrypto
import com.nyx.nyxchat.data.pay.OwnPayDevices
import com.nyx.nyxchat.data.pay.PayFacts
import com.nyx.nyxchat.data.pay.PayIssuerTransport
import com.nyx.nyxchat.data.pay.PayStatePrefs
import com.nyx.nyxchat.data.pay.PayUiPrefs
import com.nyx.nyxchat.data.pay.RoomPayWallet
import com.nyx.nyxchat.data.pay.play.PlayEntitlementSource
import com.nyx.nyxchat.data.prekey.InviteKeyDirectory
import com.nyx.nyxchat.data.prekey.InviteSlotDirectory
import com.nyx.nyxchat.data.prekey.MediatorInviteKeys
import com.nyx.nyxchat.data.prekey.MediatorInviteSlots
import com.nyx.nyxchat.data.ratchet.RatchetCryptoProvider
import com.nyx.nyxchat.data.ratchet.RatchetEngineCleanup
import com.nyx.nyxchat.data.ratchet.RatchetPeerDirectory
import com.nyx.nyxchat.data.ratchet.RatchetSessionsImpl
import com.nyx.nyxchat.data.ratchet.RoomRatchetPeerDirectory
import com.nyx.nyxchat.data.ratchet.SessionRatchetCryptoProvider
import com.nyx.nyxchat.data.receipts.DeliveredReceiptBatcher
import com.nyx.nyxchat.data.reminder.ReminderRepositoryImpl
import com.nyx.nyxchat.data.repository.AccountSupersededRepositoryImpl
import com.nyx.nyxchat.data.repository.ContactRepositoryImpl
import com.nyx.nyxchat.data.repository.ContactVerificationRepositoryImpl
import com.nyx.nyxchat.data.repository.ControlOutboxRepositoryImpl
import com.nyx.nyxchat.data.repository.ConversationMediaRepositoryImpl
import com.nyx.nyxchat.data.repository.DefaultChatTimerRepositoryImpl
import com.nyx.nyxchat.data.repository.DeviceEpochRepositoryImpl
import com.nyx.nyxchat.data.repository.DidRebindSender
import com.nyx.nyxchat.data.repository.DoubleTapRepositoryImpl
import com.nyx.nyxchat.data.repository.ForwardAttachmentRepositoryImpl
import com.nyx.nyxchat.data.repository.GroupCatchUp
import com.nyx.nyxchat.data.repository.GroupRepositoryImpl
import com.nyx.nyxchat.data.repository.IncognitoKeyboardSettingRepositoryImpl
import com.nyx.nyxchat.data.repository.IncomingAttachmentRepositoryImpl
import com.nyx.nyxchat.data.repository.InviteRepositoryImpl
import com.nyx.nyxchat.data.repository.LinkPreviewSettingRepositoryImpl
import com.nyx.nyxchat.data.repository.MediaQualityRepositoryImpl
import com.nyx.nyxchat.data.repository.MediatorDidRepositoryImpl
import com.nyx.nyxchat.data.repository.MediatorEndpointRepositoryImpl
import com.nyx.nyxchat.data.repository.MediatorRoutingRepositoryImpl
import com.nyx.nyxchat.data.repository.MessageControlRepositoryImpl
import com.nyx.nyxchat.data.repository.MessageDeletionRepositoryImpl
import com.nyx.nyxchat.data.repository.MessageLifetimeRepositoryImpl
import com.nyx.nyxchat.data.repository.MessagePinRepositoryImpl
import com.nyx.nyxchat.data.repository.MessageReactionRepositoryImpl
import com.nyx.nyxchat.data.repository.MessageRepositoryImpl
import com.nyx.nyxchat.data.repository.MessageTextSizeRepositoryImpl
import com.nyx.nyxchat.data.repository.NaviaRepositoryImpl
import com.nyx.nyxchat.data.repository.OrgDirectoryRepositoryImpl
import com.nyx.nyxchat.data.repository.PendingGroupFrames
import com.nyx.nyxchat.data.repository.PlaybackSpeedRepositoryImpl
import com.nyx.nyxchat.data.repository.ProfilePictureRepositoryImpl
import com.nyx.nyxchat.data.repository.RecentContactsRepositoryImpl
import com.nyx.nyxchat.data.repository.ScreenSecurityRepositoryImpl
import com.nyx.nyxchat.data.repository.SecurityRepositoryImpl
import com.nyx.nyxchat.data.repository.ThemeModeRepositoryImpl
import com.nyx.nyxchat.data.repository.WebSocketRepositoryImpl
import com.nyx.nyxchat.data.repository.WhistleAttachmentsRepositoryImpl
import com.nyx.nyxchat.data.repository.WhistleRepositoryImpl
import com.nyx.nyxchat.data.repository.WhistleVoiceWarningRepositoryImpl
import com.nyx.nyxchat.data.security.HiddenCodeRepositoryImpl
import com.nyx.nyxchat.data.sync.ContactSource
import com.nyx.nyxchat.data.sync.MailboxSyncRoutes
import com.nyx.nyxchat.data.sync.OtherSyncItems
import com.nyx.nyxchat.data.sync.RoomSyncStore
import com.nyx.nyxchat.data.sync.StaleListRelay
import com.nyx.nyxchat.data.sync.SyncApplier
import com.nyx.nyxchat.data.sync.SyncOutbox
import com.nyx.nyxchat.data.sync.SyncRoutes
import com.nyx.nyxchat.data.sync.SyncStore
import com.nyx.nyxchat.data.tor.MediatorRouteRepositoryImpl
import com.nyx.nyxchat.data.tor.MediatorRouteStore
import com.nyx.nyxchat.data.tor.TorRepositoryImpl
import com.nyx.nyxchat.data.wake.MailboxDialer
import com.nyx.nyxchat.data.websocket.InboundDeliveries
import com.nyx.nyxchat.data.websocket.WebSocketManager
import com.nyx.nyxchat.data.websocket.control.AccountCloseChannelImpl
import com.nyx.nyxchat.data.whistle.AccountWire
import com.nyx.nyxchat.data.whistle.MailboxChatPins
import com.nyx.nyxchat.data.whistle.MailboxLinkDialer
import com.nyx.nyxchat.data.whistle.MailboxRegistry
import com.nyx.nyxchat.data.whistle.ReceiveDidFactoryImpl
import com.nyx.nyxchat.data.whistle.TorWhistleSocketFactory
import com.nyx.nyxchat.data.whistle.WhistleControl
import com.nyx.nyxchat.data.whistle.WhistleLinks
import com.nyx.nyxchat.data.whistle.WhistleSocketFactory
import com.nyx.nyxchat.data.whistle.WhistleWire
import com.nyx.nyxchat.domain.account.AccountCloseChannel
import com.nyx.nyxchat.domain.attachment.WhistleVoiceWarningRepository
import com.nyx.nyxchat.domain.attachment.repository.ConversationMediaRepository
import com.nyx.nyxchat.domain.attachment.repository.ForwardAttachmentRepository
import com.nyx.nyxchat.domain.attachment.repository.IncomingAttachmentRepository
import com.nyx.nyxchat.domain.attachment.repository.MediaQualityRepository
import com.nyx.nyxchat.domain.attachment.repository.PlaybackSpeedRepository
import com.nyx.nyxchat.domain.attachment.repository.WhistleAttachmentsRepository
import com.nyx.nyxchat.data.gcall.GroupCallAnnouncerImpl
import com.nyx.nyxchat.domain.auth.AppLockCleanup
import com.nyx.nyxchat.domain.call.CallLogRepository
import com.nyx.nyxchat.domain.control.ControlWire
import com.nyx.nyxchat.domain.control.PeerFrameFollower
import com.nyx.nyxchat.domain.devices.ChatSetups
import com.nyx.nyxchat.domain.devices.AccountDeleteNotice
import com.nyx.nyxchat.domain.devices.DeviceWithdrawal
import com.nyx.nyxchat.domain.devices.LeftNotice
import com.nyx.nyxchat.domain.devices.AccountLinkEnvironment
import com.nyx.nyxchat.domain.devices.AccountRootOps
import com.nyx.nyxchat.domain.devices.DeviceBook
import com.nyx.nyxchat.domain.devices.MailboxWaits
import com.nyx.nyxchat.domain.devices.DeviceLeaver
import com.nyx.nyxchat.domain.devices.LinkPairUpkeep
import com.nyx.nyxchat.data.devices.PreferencePendingLink
import com.nyx.nyxchat.domain.devices.PendingLinkStore
import com.nyx.nyxchat.domain.devices.RootRequests
import com.nyx.nyxchat.domain.devices.UnlinkRetry
import com.nyx.nyxchat.domain.devices.DeviceReceiveDids
import com.nyx.nyxchat.data.devices.MonotonicLinkClock
import com.nyx.nyxchat.data.devices.PreferenceJoinMarker
import com.nyx.nyxchat.domain.devices.JoinMarker
import com.nyx.nyxchat.domain.devices.LinkClock
import com.nyx.nyxchat.domain.devices.LinkEnvironment
import com.nyx.nyxchat.domain.devices.LinkFrameHandler
import com.nyx.nyxchat.domain.devices.LinkTransport
import com.nyx.nyxchat.domain.devices.LinkedDevices
import com.nyx.nyxchat.domain.devices.HistoryArrival
import com.nyx.nyxchat.domain.devices.HistoryDebt
import com.nyx.nyxchat.domain.devices.LateAnnouncements
import com.nyx.nyxchat.domain.devices.MainDeviceLevel
import com.nyx.nyxchat.domain.devices.RelinkAtMaximum
import com.nyx.nyxchat.domain.devices.RelinkHold
import com.nyx.nyxchat.domain.devices.RelinkMarks
import com.nyx.nyxchat.domain.devices.RelinkOnRaise
import com.nyx.nyxchat.domain.devices.NetworkChanges
import com.nyx.nyxchat.domain.devices.OwedHistory
import com.nyx.nyxchat.domain.devices.LinkedRootMover
import com.nyx.nyxchat.domain.devices.ClosedRefusal
import com.nyx.nyxchat.domain.devices.Closer
import com.nyx.nyxchat.domain.devices.ClosingBook
import com.nyx.nyxchat.domain.devices.DidCloser
import com.nyx.nyxchat.domain.devices.ListSigner
import com.nyx.nyxchat.domain.devices.MainReplacedGuard
import com.nyx.nyxchat.domain.devices.NewContactRings
import com.nyx.nyxchat.domain.devices.PeerDevices
import com.nyx.nyxchat.domain.devices.RootChats
import com.nyx.nyxchat.domain.devices.RootOps
import com.nyx.nyxchat.domain.devices.SpareSessions
import com.nyx.nyxchat.domain.devices.SyncQueue
import com.nyx.nyxchat.domain.gcall.GroupCallRepository
import com.nyx.nyxchat.domain.group.GroupCatchUpSchedule
import com.nyx.nyxchat.domain.group.PendingGroupFrameBuffer
import com.nyx.nyxchat.domain.hidden.HiddenCodeTagger
import com.nyx.nyxchat.domain.hidden.HiddenReveal
import com.nyx.nyxchat.domain.hidden.repository.HiddenCodeRepository
import com.nyx.nyxchat.domain.invite.repository.InviteRepository
import com.nyx.nyxchat.domain.keyboard.IncognitoKeyboardSettingRepository
import com.nyx.nyxchat.domain.linkpreview.LinkPreviewSettingRepository
import com.nyx.nyxchat.domain.message.DeliveredReceiptQueue
import com.nyx.nyxchat.domain.message.schedule.ScheduledMessageRepository
import com.nyx.nyxchat.domain.notification.NotificationPermissionPrompter
import com.nyx.nyxchat.domain.pay.DeferredPayFunding
import com.nyx.nyxchat.domain.pay.EntitlementSource
import com.nyx.nyxchat.domain.pay.FundTransport
import com.nyx.nyxchat.domain.pay.IssueTransport
import com.nyx.nyxchat.domain.pay.PayCrypto
import com.nyx.nyxchat.domain.pay.PayDevices
import com.nyx.nyxchat.domain.pay.PayDirectoryKeys
import com.nyx.nyxchat.domain.pay.PayFunding
import com.nyx.nyxchat.domain.pay.PayKeysSource
import com.nyx.nyxchat.domain.pay.PayStateStore
import com.nyx.nyxchat.domain.pay.PayUiState
import com.nyx.nyxchat.domain.pay.PayWallet
import com.nyx.nyxchat.domain.pay.PaywallGate
import com.nyx.nyxchat.domain.pay.SessionEnforce
import com.nyx.nyxchat.domain.pay.SubscriptionFacts
import com.nyx.nyxchat.domain.pay.SubscriptionGate
import com.nyx.nyxchat.domain.ratchet.RatchetSessions
import com.nyx.nyxchat.domain.rebind.ChatMoves
import com.nyx.nyxchat.domain.rebind.GroupMoveLeave
import com.nyx.nyxchat.domain.rebind.RebindLists
import com.nyx.nyxchat.domain.rebind.RebindProgressSource
import com.nyx.nyxchat.domain.reminder.ReminderRepository
import com.nyx.nyxchat.domain.repository.AccountSupersededRepository
import com.nyx.nyxchat.domain.repository.ContactRepository
import com.nyx.nyxchat.domain.repository.ContactVerificationRepository
import com.nyx.nyxchat.domain.repository.ControlOutboxRepository
import com.nyx.nyxchat.domain.repository.DefaultChatTimerRepository
import com.nyx.nyxchat.domain.repository.DeviceEpochRepository
import com.nyx.nyxchat.domain.repository.DeviceListsRepository
import com.nyx.nyxchat.domain.repository.DoubleTapRepository
import com.nyx.nyxchat.domain.repository.GroupRepository
import com.nyx.nyxchat.domain.repository.MediatorDidRepository
import com.nyx.nyxchat.domain.repository.MediatorEndpointRepository
import com.nyx.nyxchat.domain.repository.MediatorRoutingRepository
import com.nyx.nyxchat.domain.repository.MessageControlRepository
import com.nyx.nyxchat.domain.repository.MessageDeletionRepository
import com.nyx.nyxchat.domain.repository.MessageLifetimeRepository
import com.nyx.nyxchat.domain.repository.MessagePinRepository
import com.nyx.nyxchat.domain.repository.MessageReactionRepository
import com.nyx.nyxchat.domain.repository.MessageRepository
import com.nyx.nyxchat.domain.repository.MessageTextSizeRepository
import com.nyx.nyxchat.domain.repository.NaviaRepository
import com.nyx.nyxchat.domain.repository.RecentContactsRepository
import com.nyx.nyxchat.domain.repository.ScreenSecurityRepository
import com.nyx.nyxchat.domain.repository.SecurityRepository
import com.nyx.nyxchat.domain.repository.ThemeModeRepository
import com.nyx.nyxchat.domain.repository.WebSocketRepository
import com.nyx.nyxchat.domain.sync.PrivacyLevelFollower
import com.nyx.nyxchat.domain.sync.SentSync
import com.nyx.nyxchat.domain.sync.StaleListHandler
import com.nyx.nyxchat.domain.sync.SyncFrameApplier
import com.nyx.nyxchat.domain.tor.MaxAnonymityMode
import com.nyx.nyxchat.domain.tor.repository.MediatorRouteRepository
import com.nyx.nyxchat.domain.tor.repository.TorRepository
import com.nyx.nyxchat.domain.tor.usecase.SetPrivacyLevelUseCase
import com.nyx.nyxchat.domain.user.ProfilePictureRepository
import com.nyx.nyxchat.domain.websocket.MainSocketSettler
import com.nyx.nyxchat.domain.websocket.usecase.SettleMainSocketUseCase
import com.nyx.nyxchat.domain.whistle.MailboxChatPin
import com.nyx.nyxchat.domain.whistle.MailboxDids
import com.nyx.nyxchat.domain.whistle.MailboxOutbox
import com.nyx.nyxchat.domain.whistle.ReceiveDidFactory
import com.nyx.nyxchat.domain.whistle.WhistleDids
import com.nyx.nyxchat.domain.whistle.WhistleTransport
import com.nyx.nyxchat.domain.whistle.repository.OrgDirectoryRepository
import com.nyx.nyxchat.domain.whistle.repository.WhistleRepository
import com.nyx.nyxchat.domain.whistle.usecase.FlushMailboxOutboxUseCase
import com.nyx.nyxchat.ui.navigation.NavigationHandler
import com.nyx.nyxchat.ui.navigation.NavigationHandlerImpl
import com.nyx.nyxchat.ui.notification.NotificationPermissionRequester
import com.nyx.nyxchat.ui.error.QrErrorProvider
import com.nyx.nyxchat.ui.error.QrErrorProviderImpl
import dagger.Binds
import dagger.Module
import dagger.multibindings.IntoSet

/** The bindings of the phone's graph whose implementations are shared sources. */
@Module
interface SharedBindingsModule {
    @Binds fun blobGrants(impl: BlobControl): BlobGrants

    @Binds fun mailboxChats(impl: RoomMailboxChats): MailboxChats

    @Binds fun linkedAccount(impl: RoomLinkedAccount): LinkedAccount

    @Binds fun outgoingAttachments(impl: RoomOutgoingAttachments): OutgoingAttachments

    @Binds fun whistleBlobLanes(impl: TorWhistleBlobLanes): WhistleBlobLanes

    @Binds fun restoreMarker(impl: UserRestoreMarker): RestoreMarker

    @Binds fun autoDownloadPreferences(impl: UserAutoDownloadPreferences): AutoDownloadPreferences

    @Binds fun inviteKeyDirectory(impl: MediatorInviteKeys): InviteKeyDirectory

    @Binds fun inviteSlotDirectory(impl: MediatorInviteSlots): InviteSlotDirectory

    @Binds fun ratchetCryptoProvider(impl: SessionRatchetCryptoProvider): RatchetCryptoProvider

    @Binds fun ratchetPeerDirectory(impl: RoomRatchetPeerDirectory): RatchetPeerDirectory

    @Binds fun syncRoutes(impl: MailboxSyncRoutes): SyncRoutes

    @Binds fun syncStore(impl: RoomSyncStore): SyncStore

    @Binds fun lateAnnouncements(impl: Introductions): LateAnnouncements

    @Binds fun inboundDeliveries(impl: WebSocketManager): InboundDeliveries

    @Binds fun whistleSocketFactory(impl: TorWhistleSocketFactory): WhistleSocketFactory

    @Binds fun whistleWire(impl: AccountWire): WhistleWire

    @Binds fun whistleAttachmentsRepository(impl: WhistleAttachmentsRepositoryImpl): WhistleAttachmentsRepository

    @Binds fun controlWire(impl: NaviaControlWire): ControlWire

    @Binds fun peerFrameFollower(impl: ControlOutboxRepositoryImpl): PeerFrameFollower

    @Binds fun mainReplacedGuard(impl: UserMainReplacedGuard): MainReplacedGuard

    @Binds fun newContactRings(impl: NewContactRingsImpl): NewContactRings

    @Binds fun peerDevices(impl: DeviceDirectory): PeerDevices

    @Binds fun hiddenCodeTagger(impl: KeyVault): HiddenCodeTagger

    @Binds fun payFunding(impl: DeferredPayFunding): PayFunding

    @Binds fun payUiState(impl: PayUiPrefs): PayUiState

    @Binds fun sessionEnforce(impl: MediatorSessionEnforce): SessionEnforce

    @Binds fun subscriptionFacts(impl: PayFacts): SubscriptionFacts

    @Binds fun ratchetSessions(impl: RatchetSessionsImpl): RatchetSessions

    @Binds fun groupMoveLeave(impl: DidRebindSender): GroupMoveLeave

    @Binds fun chatMoves(impl: DidRebindSender): ChatMoves

    @Binds fun accountSupersededRepository(impl: AccountSupersededRepositoryImpl): AccountSupersededRepository

    @Binds fun contactRepository(impl: ContactRepositoryImpl): ContactRepository

    @Binds fun contactVerificationRepository(impl: ContactVerificationRepositoryImpl): ContactVerificationRepository

    @Binds fun contactSource(impl: ContactRows): ContactSource

    @Binds fun deviceEpochRepository(impl: DeviceEpochRepositoryImpl): DeviceEpochRepository

    @Binds fun mediatorDidRepository(impl: MediatorDidRepositoryImpl): MediatorDidRepository

    @Binds fun mediatorEndpointRepository(impl: MediatorEndpointRepositoryImpl): MediatorEndpointRepository

    @Binds fun receiveDidFactory(impl: ReceiveDidFactoryImpl): ReceiveDidFactory

    @Binds fun whistleSession(impl: AccountSession): WhistleSession

    @Binds fun paySession(impl: PayEngine): PaySession

    @Binds fun didRebind(impl: DidRebindReceiver): DidRebind

    @Binds fun invitationPrompter(impl: GlobalModalManager): InvitationPrompter

    @Binds fun orgDirectoryRepository(impl: OrgDirectoryRepositoryImpl): OrgDirectoryRepository

    @Binds fun callLogRepository(impl: CallLogRepositoryImpl): CallLogRepository

    @Binds fun deviceBook(impl: RoomDeviceBook): DeviceBook

    @Binds fun mailboxWaits(impl: NewMailboxWait): MailboxWaits

    @Binds fun linkedDevices(impl: RoomLinkedDevices): LinkedDevices

    @Binds fun chatSetups(impl: RoomChatSetups): ChatSetups

    @Binds fun historyArrival(impl: StoredHistoryArrival): HistoryArrival

    @Binds fun historyDebt(impl: OwedHistory): HistoryDebt

    @Binds fun networkChanges(impl: DefaultNetworkChanges): NetworkChanges

    @Binds fun mainDeviceLevel(impl: StoredMainDeviceLevel): MainDeviceLevel

    @Binds fun relinkMarks(impl: RoomRelinkMarks): RelinkMarks

    @Binds fun relinkOnRaise(impl: RelinkAtMaximum): RelinkOnRaise

    @Binds fun relinkHold(impl: RelinkAtMaximum): RelinkHold

    @Binds fun rootOps(impl: AccountRootOps): RootOps

    @Binds fun syncQueue(impl: OutboxSyncQueue): SyncQueue

    @Binds fun hiddenCodeRepository(impl: HiddenCodeRepositoryImpl): HiddenCodeRepository

    @Binds fun inviteRepository(impl: InviteRepositoryImpl): InviteRepository

    @Binds fun deliveredReceiptQueue(impl: DeliveredReceiptBatcher): DeliveredReceiptQueue

    @Binds fun notificationPermissionPrompter(impl: NotificationPermissionRequester): NotificationPermissionPrompter

    @Binds fun paywallGate(impl: SubscriptionGate): PaywallGate

    @Binds fun controlOutboxRepository(impl: ControlOutboxRepositoryImpl): ControlOutboxRepository

    @Binds fun defaultChatTimerRepository(impl: DefaultChatTimerRepositoryImpl): DefaultChatTimerRepository

    @Binds fun groupRepository(impl: GroupRepositoryImpl): GroupRepository

    @Binds fun groupCatchUpSchedule(impl: GroupCatchUp): GroupCatchUpSchedule

    @Binds fun messageDeletionRepository(impl: MessageDeletionRepositoryImpl): MessageDeletionRepository

    @Binds fun messageRepository(impl: MessageRepositoryImpl): MessageRepository

    @Binds fun naviaRepository(impl: NaviaRepositoryImpl): NaviaRepository

    @Binds fun recentContactsRepository(impl: RecentContactsRepositoryImpl): RecentContactsRepository

    @Binds fun securityRepository(impl: SecurityRepositoryImpl): SecurityRepository

    @Binds fun webSocketRepository(impl: WebSocketRepositoryImpl): WebSocketRepository

    @Binds fun sentSync(impl: SyncOutbox): SentSync

    @Binds fun callHandledSync(impl: OwnDeviceCallWords): CallHandledSync

    @Binds fun levelChange(impl: SetPrivacyLevelUseCase): LevelChange

    @Binds fun mediatorRouteRepository(impl: MediatorRouteRepositoryImpl): MediatorRouteRepository

    @Binds fun profilePictureRepository(impl: ProfilePictureRepositoryImpl): ProfilePictureRepository

    @Binds fun mailboxDids(impl: MailboxRegistry): MailboxDids

    @Binds fun whistleRepository(impl: WhistleRepositoryImpl): WhistleRepository

    @Binds fun navigationHandler(impl: NavigationHandlerImpl): NavigationHandler

    @Binds @IntoSet fun ratchetEngineCleanupIntoAppLockCleanup(impl: RatchetEngineCleanup): AppLockCleanup

    @Binds @IntoSet fun groupCallAnnouncerImplIntoAppLockCleanup(impl: GroupCallAnnouncerImpl): AppLockCleanup

    @Binds @IntoSet fun hiddenCodeRepositoryImplIntoAppLockCleanup(impl: HiddenCodeRepositoryImpl): AppLockCleanup

    @Binds @IntoSet fun hiddenRevealIntoAppLockCleanup(impl: HiddenReveal): AppLockCleanup

    @Binds @IntoSet fun deliveredReceiptBatcherIntoAppLockCleanup(impl: DeliveredReceiptBatcher): AppLockCleanup

    @Binds @IntoSet fun introductionsIntoAppLockCleanup(impl: Introductions): AppLockCleanup

    @Binds @IntoSet fun staleListRelayIntoAppLockCleanup(impl: StaleListRelay): AppLockCleanup

    @Binds @IntoSet fun rootRequestsIntoAppLockCleanup(impl: RootRequests): AppLockCleanup

    @Binds fun restoredHistory(impl: UserRestoredHistory): RestoredHistory

    @Binds fun directoryTransport(impl: TorDirectoryTransport): DirectoryTransport

    @Binds fun whistleControl(impl: WhistleLinks): WhistleControl

    @Binds fun whistleDids(impl: WhistleLinks): WhistleDids

    @Binds fun incomingAttachmentRepository(impl: IncomingAttachmentRepositoryImpl): IncomingAttachmentRepository

    @Binds fun groupCallRepository(impl: GroupCallRepositoryImpl): GroupCallRepository

    @Binds fun pendingGroupFrameBuffer(impl: PendingGroupFrames): PendingGroupFrameBuffer

    @Binds fun payDirectoryKeys(impl: AnchoredDirectoryKeys): PayDirectoryKeys

    @Binds fun payStateStore(impl: PayStatePrefs): PayStateStore

    @Binds fun payWallet(impl: RoomPayWallet): PayWallet

    @Binds fun activeChats(impl: RoomActiveChats): ActiveChats

    @Binds fun rebindLists(impl: OwnDeviceLists): RebindLists

    @Binds fun deviceListsRepository(impl: DeviceLists): DeviceListsRepository

    @Binds fun mediatorRoutingRepository(impl: MediatorRoutingRepositoryImpl): MediatorRoutingRepository

    @Binds fun messageControlRepository(impl: MessageControlRepositoryImpl): MessageControlRepository

    @Binds fun privacyLevelFollower(impl: SetPrivacyLevelUseCase): PrivacyLevelFollower

    @Binds fun staleListHandler(impl: StaleListRelay): StaleListHandler

    @Binds fun syncFrameApplier(impl: SyncApplier): SyncFrameApplier

    @Binds fun maxAnonymityMode(impl: MediatorRouteStore): MaxAnonymityMode

    @Binds fun mainSocketSettler(impl: SettleMainSocketUseCase): MainSocketSettler

    @Binds fun mailboxOutbox(impl: FlushMailboxOutboxUseCase): MailboxOutbox

    @Binds fun mailboxRetries(impl: RetryFailedMessagesUseCase): MailboxRetries

    @Binds fun mailboxLinkState(impl: MailboxLinks): MailboxLinkState

    @Binds fun linkFrameHandler(impl: LinkFrameTaker): LinkFrameHandler

    @Binds fun fundTransport(impl: MediatorFundTransport): FundTransport

    @Binds fun issueTransport(impl: PayIssuerTransport): IssueTransport

    @Binds fun payCrypto(impl: NaviaPayCrypto): PayCrypto

    @Binds fun payDevices(impl: OwnPayDevices): PayDevices

    @Binds fun payKeysSource(impl: MediatorPayKeysSource): PayKeysSource

    @Binds @IntoSet fun codeEntitlementSourceIntoEntitlementSource(impl: CodeEntitlementSource): EntitlementSource

    @Binds @IntoSet fun playEntitlementSourceIntoEntitlementSource(impl: PlayEntitlementSource): EntitlementSource

    @Binds fun otherSyncItems(impl: LinkSyncItems): OtherSyncItems

    @Binds fun linkTransport(impl: NaviaLinkTransport): LinkTransport

    @Binds fun joinMarker(impl: PreferenceJoinMarker): JoinMarker

    @Binds fun pendingLinkStore(impl: PreferencePendingLink): PendingLinkStore

    @Binds fun linkClock(impl: MonotonicLinkClock): LinkClock

    @Binds fun linkedRootMover(impl: LinkedRootMove): LinkedRootMover

    @Binds fun listSigner(impl: NaviaListSigner): ListSigner

    @Binds fun closer(impl: NaviaCloser): Closer

    @Binds fun closedRefusal(impl: LeaveWhenClosed): ClosedRefusal

    @Binds fun closingBook(impl: DeviceClosings): ClosingBook

    @Binds fun didCloser(impl: MediatorDidCloser): DidCloser

    @Binds fun rootChats(impl: OwnRootChats): RootChats

    @Binds fun spareSessions(impl: RatchetSpareSessions): SpareSessions

    @Binds fun linkEnvironment(impl: AccountLinkEnvironment): LinkEnvironment

    @Binds fun deviceLeaver(impl: LeaveAccount): DeviceLeaver

    @Binds fun unlinkRetry(impl: LinkPairUpkeep): UnlinkRetry

    @Binds fun accountCloseChannel(impl: AccountCloseChannelImpl): AccountCloseChannel

    @Binds fun accountDeleteNotice(impl: AccountDeleteSync): AccountDeleteNotice

    @Binds fun leftNotice(impl: LeftSync): LeftNotice

    @Binds fun deviceWithdrawal(impl: ListsDeviceWithdrawal): DeviceWithdrawal

    @Binds fun deviceReceiveDids(impl: RoomDeviceReceiveDids): DeviceReceiveDids

    @Binds fun messagePins(impl: MessagePinRepositoryImpl): MessagePinRepository

    @Binds fun messageReactions(impl: MessageReactionRepositoryImpl): MessageReactionRepository

    @Binds fun scheduledMessages(impl: MessageRepositoryImpl): ScheduledMessageRepository

    @Binds fun forwardAttachments(impl: ForwardAttachmentRepositoryImpl): ForwardAttachmentRepository

    @Binds fun playbackSpeed(impl: PlaybackSpeedRepositoryImpl): PlaybackSpeedRepository

    @Binds fun linkPreviewSetting(impl: LinkPreviewSettingRepositoryImpl): LinkPreviewSettingRepository

    @Binds fun incognitoKeyboard(impl: IncognitoKeyboardSettingRepositoryImpl): IncognitoKeyboardSettingRepository

    @Binds fun doubleTap(impl: DoubleTapRepositoryImpl): DoubleTapRepository

    @Binds fun whistleVoiceWarning(impl: WhistleVoiceWarningRepositoryImpl): WhistleVoiceWarningRepository

    @Binds fun reminders(impl: ReminderRepositoryImpl): ReminderRepository

    @Binds fun whistleTransport(impl: WhistleLinks): WhistleTransport

    @Binds fun mailboxDialer(impl: MailboxLinkDialer): MailboxDialer

    @Binds fun mailboxChatPin(impl: MailboxChatPins): MailboxChatPin

    @Binds fun mediaQuality(impl: MediaQualityRepositoryImpl): MediaQualityRepository

    @Binds fun conversationMedia(impl: ConversationMediaRepositoryImpl): ConversationMediaRepository

    @Binds fun messageLifetime(impl: MessageLifetimeRepositoryImpl): MessageLifetimeRepository

    @Binds fun themeMode(impl: ThemeModeRepositoryImpl): ThemeModeRepository

    @Binds fun screenSecurity(impl: ScreenSecurityRepositoryImpl): ScreenSecurityRepository

    @Binds fun messageTextSize(impl: MessageTextSizeRepositoryImpl): MessageTextSizeRepository

    @Binds fun torRepository(impl: TorRepositoryImpl): TorRepository

    @Binds fun rebindProgress(impl: DidRebindSender): RebindProgressSource

    @Binds fun qrErrors(impl: QrErrorProviderImpl): QrErrorProvider
}
