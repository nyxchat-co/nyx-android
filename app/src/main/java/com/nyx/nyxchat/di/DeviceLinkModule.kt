package com.nyx.nyxchat.di

import com.nyx.nyxchat.data.devices.AccountDeleteSync
import com.nyx.nyxchat.data.devices.DefaultNetworkChanges
import com.nyx.nyxchat.data.devices.DeviceClosings
import com.nyx.nyxchat.data.devices.Introductions
import com.nyx.nyxchat.data.devices.LeaveAccount
import com.nyx.nyxchat.data.devices.LeaveWhenClosed
import com.nyx.nyxchat.data.devices.LeftSync
import com.nyx.nyxchat.data.devices.LinkFrameTaker
import com.nyx.nyxchat.data.devices.LinkSyncItems
import com.nyx.nyxchat.data.devices.LinkedRootMove
import com.nyx.nyxchat.data.devices.ListsDeviceWithdrawal
import com.nyx.nyxchat.data.devices.MediatorDidCloser
import com.nyx.nyxchat.data.devices.MonotonicLinkClock
import com.nyx.nyxchat.data.devices.NaviaCloser
import com.nyx.nyxchat.data.devices.NaviaLinkTransport
import com.nyx.nyxchat.data.devices.NaviaListSigner
import com.nyx.nyxchat.data.devices.NewContactRingsImpl
import com.nyx.nyxchat.data.devices.NewMailboxWait
import com.nyx.nyxchat.data.devices.OutboxSyncQueue
import com.nyx.nyxchat.data.devices.OwnDeviceLists
import com.nyx.nyxchat.data.devices.OwnRootChats
import com.nyx.nyxchat.data.devices.PreferenceJoinMarker
import com.nyx.nyxchat.data.devices.PreferencePendingLink
import com.nyx.nyxchat.data.devices.RatchetSpareSessions
import com.nyx.nyxchat.data.devices.RoomChatSetups
import com.nyx.nyxchat.data.devices.RoomDeviceBook
import com.nyx.nyxchat.data.devices.RoomDeviceReceiveDids
import com.nyx.nyxchat.data.devices.RoomLinkedDevices
import com.nyx.nyxchat.data.devices.RoomRelinkMarks
import com.nyx.nyxchat.data.devices.RoomRemovalState
import com.nyx.nyxchat.data.devices.StoredHistoryArrival
import com.nyx.nyxchat.data.devices.StoredMainDeviceLevel
import com.nyx.nyxchat.data.devices.UserMainReplacedGuard
import com.nyx.nyxchat.data.sync.MailboxSyncRoutes
import com.nyx.nyxchat.data.sync.OtherSyncItems
import com.nyx.nyxchat.data.sync.StaleListRelay
import com.nyx.nyxchat.data.sync.SyncApplier
import com.nyx.nyxchat.data.sync.SyncRoutes
import com.nyx.nyxchat.domain.auth.AppLockCleanup
import com.nyx.nyxchat.domain.devices.AccountDeleteNotice
import com.nyx.nyxchat.domain.devices.AccountLinkEnvironment
import com.nyx.nyxchat.domain.devices.AccountRootOps
import com.nyx.nyxchat.domain.devices.AndroidLinkDevice
import com.nyx.nyxchat.domain.devices.ChatSetups
import com.nyx.nyxchat.domain.devices.ClosedRefusal
import com.nyx.nyxchat.domain.devices.Closer
import com.nyx.nyxchat.domain.devices.ClosingBook
import com.nyx.nyxchat.domain.devices.DeviceBook
import com.nyx.nyxchat.domain.devices.DeviceLeaver
import com.nyx.nyxchat.domain.devices.DeviceReceiveDids
import com.nyx.nyxchat.domain.devices.DeviceWithdrawal
import com.nyx.nyxchat.domain.devices.DidCloser
import com.nyx.nyxchat.domain.devices.HistoryArrival
import com.nyx.nyxchat.domain.devices.HistoryDebt
import com.nyx.nyxchat.domain.devices.JoinMarker
import com.nyx.nyxchat.domain.devices.LateAnnouncements
import com.nyx.nyxchat.domain.devices.LeftNotice
import com.nyx.nyxchat.domain.devices.LinkClock
import com.nyx.nyxchat.domain.devices.LinkDevice
import com.nyx.nyxchat.domain.devices.LinkEnvironment
import com.nyx.nyxchat.domain.devices.LinkFrameHandler
import com.nyx.nyxchat.domain.devices.LinkPairUpkeep
import com.nyx.nyxchat.domain.devices.LinkTransport
import com.nyx.nyxchat.domain.devices.LinkedDevices
import com.nyx.nyxchat.domain.devices.LinkedRootMover
import com.nyx.nyxchat.domain.devices.ListSigner
import com.nyx.nyxchat.domain.devices.MailboxWaits
import com.nyx.nyxchat.domain.devices.MainDeviceLevel
import com.nyx.nyxchat.domain.devices.MainReplacedGuard
import com.nyx.nyxchat.domain.devices.NetworkChanges
import com.nyx.nyxchat.domain.devices.NewContactRings
import com.nyx.nyxchat.domain.devices.OwedHistory
import com.nyx.nyxchat.domain.devices.PendingLinkStore
import com.nyx.nyxchat.domain.devices.RelinkAtMaximum
import com.nyx.nyxchat.domain.devices.RelinkHold
import com.nyx.nyxchat.domain.devices.RelinkMarks
import com.nyx.nyxchat.domain.devices.RelinkOnRaise
import com.nyx.nyxchat.domain.devices.RemovalState
import com.nyx.nyxchat.domain.devices.RootChats
import com.nyx.nyxchat.domain.devices.RootOps
import com.nyx.nyxchat.domain.devices.RootRequests
import com.nyx.nyxchat.domain.devices.SpareSessions
import com.nyx.nyxchat.domain.devices.SyncQueue
import com.nyx.nyxchat.domain.devices.UnlinkRetry
import com.nyx.nyxchat.domain.rebind.RebindLists
import com.nyx.nyxchat.domain.sync.PrivacyLevelFollower
import com.nyx.nyxchat.domain.sync.StaleListHandler
import com.nyx.nyxchat.domain.sync.SyncFrameApplier
import com.nyx.nyxchat.domain.tor.usecase.SetPrivacyLevelUseCase
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import dagger.multibindings.IntoSet
import javax.inject.Singleton

/** Bindings of the linking of devices: the pair's wire, the lists, the items that belong to linking and the DIDs a device receives on. */
@Module
@InstallIn(SingletonComponent::class)
abstract class DeviceLinkModule {

    @Binds
    abstract fun bindLinkDevice(impl: AndroidLinkDevice): LinkDevice

    @Binds
    @Singleton
    abstract fun bindLinkEnvironment(impl: AccountLinkEnvironment): LinkEnvironment

    @Binds
    @Singleton
    abstract fun bindLinkTransport(impl: NaviaLinkTransport): LinkTransport

    @Binds
    abstract fun bindJoinMarker(impl: PreferenceJoinMarker): JoinMarker

    @Binds
    abstract fun bindPendingLinkStore(impl: PreferencePendingLink): PendingLinkStore

    @Binds
    abstract fun bindLinkClock(impl: MonotonicLinkClock): LinkClock

    @Binds
    @Singleton
    abstract fun bindListSigner(impl: NaviaListSigner): ListSigner

    @Binds
    abstract fun bindCloser(impl: NaviaCloser): Closer

    @Binds
    abstract fun bindClosedRefusal(impl: LeaveWhenClosed): ClosedRefusal

    @Binds
    abstract fun bindClosingBook(impl: DeviceClosings): ClosingBook

    @Binds
    abstract fun bindDidCloser(impl: MediatorDidCloser): DidCloser

    @Binds
    @Singleton
    abstract fun bindRebindLists(impl: OwnDeviceLists): RebindLists

    @Binds
    @Singleton
    abstract fun bindMainReplacedGuard(impl: UserMainReplacedGuard): MainReplacedGuard

    @Binds
    @Singleton
    abstract fun bindLinkedRootMover(impl: LinkedRootMove): LinkedRootMover

    @Binds
    @Singleton
    abstract fun bindOtherSyncItems(impl: LinkSyncItems): OtherSyncItems

    @Binds
    @Singleton
    abstract fun bindLinkFrameHandler(impl: LinkFrameTaker): LinkFrameHandler

    @Binds
    @Singleton
    abstract fun bindRootOps(impl: AccountRootOps): RootOps

    @Binds
    @Singleton
    abstract fun bindHistoryArrival(impl: StoredHistoryArrival): HistoryArrival

    @Binds
    abstract fun bindHistoryDebt(impl: OwedHistory): HistoryDebt

    @Binds
    abstract fun bindNetworkChanges(impl: DefaultNetworkChanges): NetworkChanges

    @Binds
    @Singleton
    abstract fun bindMainDeviceLevel(impl: StoredMainDeviceLevel): MainDeviceLevel

    @Binds
    abstract fun bindRelinkMarks(impl: RoomRelinkMarks): RelinkMarks

    @Binds
    abstract fun bindRelinkOnRaise(impl: RelinkAtMaximum): RelinkOnRaise

    @Binds
    abstract fun bindRelinkHold(impl: RelinkAtMaximum): RelinkHold

    @Binds
    @Singleton
    abstract fun bindDeviceLeaver(impl: LeaveAccount): DeviceLeaver

    @Binds
    @Singleton
    abstract fun bindUnlinkRetry(impl: LinkPairUpkeep): UnlinkRetry

    @Binds
    @Singleton
    abstract fun bindAccountDeleteNotice(impl: AccountDeleteSync): AccountDeleteNotice

    @Binds
    @Singleton
    abstract fun bindLeftNotice(impl: LeftSync): LeftNotice

    @Binds
    @Singleton
    abstract fun bindDeviceReceiveDids(impl: RoomDeviceReceiveDids): DeviceReceiveDids

    @Binds
    @Singleton
    abstract fun bindSyncRoutes(impl: MailboxSyncRoutes): SyncRoutes

    @Binds
    @Singleton
    abstract fun bindSyncFrameApplier(impl: SyncApplier): SyncFrameApplier

    @Binds
    @Singleton
    abstract fun bindStaleListHandler(impl: StaleListRelay): StaleListHandler

    @Binds
    @Singleton
    abstract fun bindLinkedDevices(impl: RoomLinkedDevices): LinkedDevices

    @Binds
    @Singleton
    abstract fun bindChatSetups(impl: RoomChatSetups): ChatSetups

    @Binds
    @Singleton
    abstract fun bindPrivacyLevelFollower(impl: SetPrivacyLevelUseCase): PrivacyLevelFollower

    @Binds
    @Singleton
    abstract fun bindDeviceBook(impl: RoomDeviceBook): DeviceBook

    @Binds
    abstract fun bindMailboxWaits(impl: NewMailboxWait): MailboxWaits

    @Binds
    @IntoSet
    abstract fun bindIntroductionsLockCleanup(impl: Introductions): AppLockCleanup

    @Binds
    abstract fun bindLateAnnouncements(impl: Introductions): LateAnnouncements

    @Binds
    @IntoSet
    abstract fun bindStaleListRelayLockCleanup(impl: StaleListRelay): AppLockCleanup

    @Binds
    @IntoSet
    abstract fun bindRootRequestsLockCleanup(impl: RootRequests): AppLockCleanup

    @Binds
    @Singleton
    abstract fun bindSyncQueue(impl: OutboxSyncQueue): SyncQueue

    @Binds
    @Singleton
    abstract fun bindRootChats(impl: OwnRootChats): RootChats

    @Binds
    @Singleton
    abstract fun bindDeviceWithdrawal(impl: ListsDeviceWithdrawal): DeviceWithdrawal

    @Binds
    abstract fun bindRemovalState(impl: RoomRemovalState): RemovalState

    @Binds
    @Singleton
    abstract fun bindSpareSessions(impl: RatchetSpareSessions): SpareSessions

    @Binds
    @Singleton
    abstract fun bindNewContactRings(impl: NewContactRingsImpl): NewContactRings
}
