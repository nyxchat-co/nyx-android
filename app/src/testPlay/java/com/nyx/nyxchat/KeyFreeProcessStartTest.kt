package com.nyx.nyxchat

import android.Manifest
import android.app.Notification
import android.app.NotificationManager
import android.net.ConnectivityManager
import android.os.Bundle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import com.google.firebase.messaging.RemoteMessage
import com.nyx.nyxchat.data.crypto.DatabaseEncryptionHelper
import com.nyx.nyxchat.data.crypto.SessionOpenHelperFactory
import com.nyx.nyxchat.data.directory.MediatorOriginConfig
import com.nyx.nyxchat.data.local.database.dao.InboxJournalDao
import com.nyx.nyxchat.data.local.preferences.AutoDownloadPreferences
import com.nyx.nyxchat.data.navia.NaviaManager
import com.nyx.nyxchat.data.push.DevicePushKeySlot
import com.nyx.nyxchat.data.push.DevicePushKeys
import com.nyx.nyxchat.data.push.JcaPushKeystore
import com.nyx.nyxchat.data.push.NyxMessagingService
import com.nyx.nyxchat.data.push.PushEndpointSignal
import com.nyx.nyxchat.data.push.PushStateStore
import com.nyx.nyxchat.data.push.PushWakeHandler
import com.nyx.nyxchat.data.push.PushWakeType
import com.nyx.nyxchat.data.push.noRing
import com.nyx.nyxchat.data.receipts.DeliveredReceiptBatcher
import com.nyx.nyxchat.data.receipts.ForegroundForever
import com.nyx.nyxchat.data.repository.NaviaRepositoryImpl
import com.nyx.nyxchat.data.repository.WebSocketRepositoryImpl
import com.nyx.nyxchat.data.storage.AndroidAppDirs
import com.nyx.nyxchat.data.storage.AndroidAtomicBytes
import com.nyx.nyxchat.data.tor.FakeTorEngine
import com.nyx.nyxchat.data.tor.OnionFixtures
import com.nyx.nyxchat.data.tor.TorBridgeStore
import com.nyx.nyxchat.data.tor.TorDirectories
import com.nyx.nyxchat.data.tor.TorHttp
import com.nyx.nyxchat.data.tor.TorStatus
import com.nyx.nyxchat.data.tor.torControllerOf
import com.nyx.nyxchat.data.wake.WakeHits
import com.nyx.nyxchat.data.wake.WakeKey
import com.nyx.nyxchat.data.wake.WakeLogClient
import com.nyx.nyxchat.data.wake.WakeLogFollower
import com.nyx.nyxchat.data.wake.WakeLogPage
import com.nyx.nyxchat.data.wake.WakeLogPass
import com.nyx.nyxchat.data.wake.WakeLogReader
import com.nyx.nyxchat.data.wake.WakeTagStore
import com.nyx.nyxchat.data.wake.WakeTags
import com.nyx.nyxchat.data.wake.sync
import com.nyx.nyxchat.data.websocket.AckTracker
import com.nyx.nyxchat.data.websocket.WebSocketLivenessMonitor
import com.nyx.nyxchat.data.websocket.WebSocketManager
import com.nyx.nyxchat.data.websocket.control.ControlCorrelator
import com.nyx.nyxchat.data.whistle.MailboxLinks
import com.nyx.nyxchat.domain.attachment.handler.IncomingAttachmentMessageHandler
import com.nyx.nyxchat.domain.attachment.handler.IncomingFetchStatusHandler
import com.nyx.nyxchat.domain.attachment.repository.AttachmentTransferRepository
import com.nyx.nyxchat.domain.auth.AuthenticationStateManager
import com.nyx.nyxchat.domain.auth.DatabaseLock
import com.nyx.nyxchat.domain.auth.KeyGate
import com.nyx.nyxchat.domain.auth.NoEngagedCallHook
import com.nyx.nyxchat.domain.backup.BackupWorkHold
import com.nyx.nyxchat.domain.chat.handler.IncomingChatMessageHandler
import com.nyx.nyxchat.domain.control.handler.IncomingControlFrameHandler
import com.nyx.nyxchat.domain.control.usecase.FlushControlOutboxUseCase
import com.nyx.nyxchat.domain.group.handler.IncomingGroupMessageHandler
import com.nyx.nyxchat.domain.group.usecase.AcceptGroupInviteUseCase
import com.nyx.nyxchat.domain.group.usecase.CreateGroupUseCase
import com.nyx.nyxchat.domain.group.usecase.GetPendingGroupInvitesUseCase
import com.nyx.nyxchat.domain.group.usecase.RejectGroupInviteUseCase
import com.nyx.nyxchat.domain.group.usecase.RetryPendingGroupFramesUseCase
import com.nyx.nyxchat.domain.invite.handler.IncomingInvitationHandler
import com.nyx.nyxchat.domain.invite.usecase.AcceptInvitationUseCase
import com.nyx.nyxchat.domain.invite.usecase.DismissPendingInvitationUseCase
import com.nyx.nyxchat.domain.invite.usecase.GenerateInviteQrCodeWithRetryUseCase
import com.nyx.nyxchat.domain.invite.usecase.ObservePendingInvitationsUseCase
import com.nyx.nyxchat.domain.invite.usecase.ResumeUnconfirmedInviteAcceptsUseCase
import com.nyx.nyxchat.domain.message.handler.IncomingDeliveredReceiptHandler
import com.nyx.nyxchat.domain.message.usecase.RetryFailedMessagesUseCase
import com.nyx.nyxchat.domain.notification.usecase.ClearIncomingNotificationsUseCase
import com.nyx.nyxchat.domain.notification.usecase.RequestNotificationPermissionUseCase
import com.nyx.nyxchat.domain.push.usecase.RemovePushRegistrationUseCase
import com.nyx.nyxchat.domain.push.usecase.SyncPushRegistrationUseCase
import com.nyx.nyxchat.domain.security.AppLockAlarm
import com.nyx.nyxchat.domain.security.AppLockPolicy
import com.nyx.nyxchat.domain.security.AppLockTimeout
import com.nyx.nyxchat.domain.security.PresenceCheck
import com.nyx.nyxchat.domain.security.usecase.GetAppLockTimeoutUseCase
import com.nyx.nyxchat.domain.usecase.navia.NaviaInitializer
import com.nyx.nyxchat.domain.websocket.WebSocketInitializer
import com.nyx.nyxchat.domain.websocket.usecase.ConnectWebSocketUseCase
import com.nyx.nyxchat.domain.websocket.usecase.DisconnectWebSocketUseCase
import com.nyx.nyxchat.domain.websocket.usecase.MainSocketDemand
import com.nyx.nyxchat.domain.websocket.usecase.ReadvertiseReceiveDidsUseCase
import com.nyx.nyxchat.domain.whistle.ReceiveDidFactory
import com.nyx.nyxchat.domain.whistle.WhistleSession
import com.nyx.nyxchat.domain.whistle.handler.IncomingWhistleMessageHandler
import com.nyx.nyxchat.ui.modal.GlobalModalManager
import com.nyx.nyxchat.ui.navigation.NavigationHandler
import com.nyx.nyxchat.ui.notification.AppLanguageStrings
import com.nyx.nyxchat.ui.notification.NotificationChannelRegistry
import com.nyx.nyxchat.ui.notification.NotificationIntents
import com.nyx.nyxchat.ui.notification.NotificationPermissionRequester
import com.nyx.nyxchat.ui.notification.SystemIncomingNotifier
import com.nyx.nyxchat.ui.security.AppLockObserver
import com.nyx.nyxchat.util.MainDispatcherRule
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.MockedConstruction
import org.mockito.Mockito
import org.mockito.kotlin.any
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowNetwork
import uniffi.navia_core.DidComInterface
import java.io.File
import java.util.Base64
import javax.inject.Provider

/**
 * A process start with no PIN is key-free (`docs/protocols/push.md`): the real key sites, the
 * real session classes and the real pre-PIN classes, wired by hand on one [KeyGate], derive no key,
 * open no Navia and build no database, however the process lifecycle and the network move.
 *
 * It stands in for the instrumented R6 check of the design for today's entry points: the process
 * start, the login screen (MainActivity's WebSocketInitializer, MainNavigation's GlobalModalManager),
 * the two process-lifecycle observers, and the push service, `NyxMessagingService`, as FCM starts
 * it for a wake in a process nobody unlocked. The three counters of the gate are the evidence ("the
 * database file stayed closed" is not). Every dependency that reaches the database in production
 * is a Lazy here that, when resolved, derives the database passphrase the way building
 * `AppDatabase` does, so a resolution shows in the counters as well as in [resolved]; this also
 * covers a Lazy resolved in an `init` block, which the static graph scan cannot see.
 *
 * A call screen adds its own start test on the same counters. Robolectric has
 * no AndroidKeyStore, so a derivation the gate lets through stops at the Keystore; the real
 * derivation and the encrypted open stay on the device checks.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class)
class KeyFreeProcessStartTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val keyGate = KeyGate()
    private val databaseEncryption = DatabaseEncryptionHelper(keyGate, SessionOpenHelperFactory(keyGate))

    /** The Lazy dependencies of the pre-PIN classes that were resolved, by name. */
    private val resolved = mutableListOf<String>()

    private val owner: LifecycleOwner = mock()
    private val scopes = mutableListOf<CoroutineScope>()
    private val observers = mutableListOf<androidx.lifecycle.LifecycleObserver>()
    private lateinit var construction: MockedConstruction<DidComInterface>

    @Before
    fun setUp() {
        construction = Mockito.mockConstruction(DidComInterface::class.java)
    }

    @After
    fun tearDown() {
        construction.close()
        scopes.forEach { it.cancel() }
        observers.forEach { ProcessLifecycleOwner.get().lifecycle.removeObserver(it) }
    }

    @Test
    fun `a process start with no PIN derives no key, opens no Navia and builds no database`() = runTest {
        // Given - what a process start, the login screen and MainActivity build, wired by hand
        val socketScope = CoroutineScope(StandardTestDispatcher(testScheduler) + SupervisorJob()).also { scopes += it }
        val naviaManager = naviaManager()
        lateinit var repository: WebSocketRepositoryImpl
        val session = session(naviaManager, Provider { DisconnectWebSocketUseCase(repository, receiptQueue()) })
        val appLock = appLockObserver(session)
        val webSocketManager = WebSocketManager(
            okHttpClient = mock(),
            userPreferences = mock(),
            naviaManager = naviaManager,
            mediatorDidRepository = mock(),
            inboxJournalDao = databaseBacked("InboxJournalDao", mock<InboxJournalDao>()),
            ackTracker = AckTracker(),
            controlCorrelator = ControlCorrelator(),
            lockDeadlineCheck = appLock,
            engagedCallHook = NoEngagedCallHook(),
            keyGate = keyGate,
            isInForeground = { true },
            coroutineScope = socketScope,
        )
        repository = WebSocketRepositoryImpl(webSocketManager, dagger.Lazy { mock<MailboxLinks>() })
        val monitor = WebSocketLivenessMonitor(
            context = RuntimeEnvironment.getApplication(),
            webSocketManager = dagger.Lazy {
                resolved += "WebSocketManager"
                webSocketManager
            },
            authStateManager = session,
        )

        // When - a returning user's process starts: the Application starts both observers, and
        // MainActivity and MainNavigation build theirs
        session.setSetupCompletedState(true)
        appLock.start()
        observers += appLock
        monitor.start()
        observers += monitor
        webSocketInitializer(session, repository, socketScope)
        globalModalManager(session)
        runCurrent()

        // ...and the app comes and goes while the network changes, still before any PIN
        val network = ShadowNetwork.newInstance(101)
        appLock.onStart(owner)
        monitor.onStart(owner)
        monitor.defaultNetworkCallback.onAvailable(network)
        monitor.defaultNetworkCallback.onBlockedStatusChanged(network, false)
        appLock.onStop(owner)
        monitor.onStop(owner)
        monitor.defaultNetworkCallback.onLost(network)
        advanceTimeBy(AppLockTimeout.ONE_MINUTE.millis * 2)
        appLock.onStart(owner)
        monitor.onStart(owner)
        advanceUntilIdle()

        // Then - the gate was never asked, so nothing even tried
        KeyGate.Site.entries.forEach { site -> assertEquals("$site checked before any PIN", 0, keyGate.checkCount(site)) }
        assertEquals(0, keyGate.refusalCount())
        assertEquals("resolved before any PIN", emptyList<String>(), resolved)
        assertTrue("a DidComInterface was constructed", construction.constructed().isEmpty())
        val platform = RuntimeEnvironment.getApplication().getSystemService(ConnectivityManager::class.java)
        assertTrue("a network callback was registered before any PIN", shadowOf(platform).networkCallbacks.isEmpty())
    }

    @Test
    fun `the first key use comes after the PIN, through an open gate`() = runTest {
        // Given - the login screen of a returning user
        val naviaManager = naviaManager()
        val session = session(naviaManager, Provider { mock<DisconnectWebSocketUseCase>() })
        session.setSetupCompletedState(true)
        runCurrent()
        assertEquals(0, keyGate.checkCount(KeyGate.Site.NAVIA_OPEN))

        // When - the PIN, whose unlock has loaded the keys into the gate
        keyGate.load(testKeys())
        session.onLoginSuccess()
        advanceUntilIdle()

        // Then - the session's Navia open went through the gate, once at the open and once for the
        // seed it reads, and nothing was refused
        assertEquals(2, keyGate.checkCount(KeyGate.Site.NAVIA_OPEN))
        assertEquals(0, keyGate.checkCount(KeyGate.Site.DATABASE_PASSPHRASE))
        assertEquals(0, keyGate.refusalCount())
        assertEquals(1, construction.constructed().size)
    }

    @Test
    fun `a push-started process derives no key, opens no Navia and builds no database as it handles wakes`() = runTest {
        // Given - the session of a returning user before any PIN, and the push service with what it
        // injects: the wake handler on the push state, the device push keys and the notifier
        val context = RuntimeEnvironment.getApplication()
        val session = session(naviaManager(), Provider { mock<DisconnectWebSocketUseCase>() })
        session.setSetupCompletedState(true)
        val strings = AppLanguageStrings(context)
        NotificationChannelRegistry(context, strings).register()
        shadowOf(context).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val keystore = JcaPushKeystore()
        val store = PushStateStore(keystore) { context.noBackupFilesDir }
        val deviceKey = ByteArray(32) { 3 }
        keystore.importDeviceKey(DevicePushKeySlot.A.alias, deviceKey)
        store.update { it.copy(currentKey = DevicePushKeySlot.A, registeredDay = 1, registeredWakes = setOf(PushWakeType.MESSAGE)) }
        val service = NyxMessagingService().apply {
            wakeHandler = PushWakeHandler(store, DevicePushKeys(keystore), SystemIncomingNotifier(context, NotificationIntents(context), strings), PushEndpointSignal(), noRing())
        }
        runCurrent()

        // When - FCM delivers a chat wake, a wake that opens under no key, dropped wakes and a token
        service.onMessageReceived(wake(JcaPushKeystore.sealWith(deviceKey, ByteArray(12), byteArrayOf(0x01, 0x01) + ByteArray(16))))
        service.onMessageReceived(wake(JcaPushKeystore.sealWith(ByteArray(32) { 4 }, ByteArray(12), byteArrayOf(0x01, 0x01) + ByteArray(16))))
        service.onDeletedMessages()
        service.onNewToken("token")
        advanceUntilIdle()

        // Then - the wakes were shown, and the gate was never asked
        val titles = context.getSystemService(NotificationManager::class.java).activeNotifications
            .map { it.notification.extras.getCharSequence(Notification.EXTRA_TITLE).toString() }
        assertEquals("a chat wake and an unreadable one share the one notification", listOf("New message"), titles)
        KeyGate.Site.entries.forEach { site -> assertEquals("$site checked by a push", 0, keyGate.checkCount(site)) }
        assertEquals(0, keyGate.refusalCount())
        assertTrue("a DidComInterface was constructed", construction.constructed().isEmpty())
        assertFalse(session.isAuthenticated.value)

        // And - no vault was read or made: the key vault file is not there, and no Keystore key of
        // the vault was asked for (a push-started process builds neither the vault nor its keys)
        assertFalse("a push made the key vault", File(context.noBackupFilesDir, "nyx_keyvault.bin").exists())
        assertTrue("the gate holds keys after a push", keyGate.isCleared)
    }

    @Test
    fun `a wake-log pass derives no key, opens no Navia and builds no database as it reads the log and notifies`() = runTest {
        // Given - the session of a returning user before any PIN, and the pass with what it injects: Tor,
        // the saved bridge choice, the log reader, the wake store and the notifier
        val context = RuntimeEnvironment.getApplication()
        val session = session(naviaManager(), Provider { mock<DisconnectWebSocketUseCase>() })
        session.setSetupCompletedState(true)
        val strings = AppLanguageStrings(context)
        NotificationChannelRegistry(context, strings).register()
        shadowOf(context).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val notifier = SystemIncomingNotifier(context, NotificationIntents(context), strings)
        val now = 20_000L * 86_400_000L
        val store = WakeTagStore(JcaPushKeystore(), { now }, AndroidAppDirs(context), ::AndroidAtomicBytes)
        val wakeKey = ByteArray(32) { 5 }
        store.sync(listOf(WakeKey(Base64.getUrlEncoder().withoutPadding().encodeToString(wakeKey))))
        val reader = object : WakeLogReader {
            override suspend fun page(day: Long, from: Long): WakeLogPage? = WakeLogPage(day, from, if (from == 0L) longArrayOf(WakeTags.tag(wakeKey, day, 0)) else longArrayOf())
        }
        val engine = FakeTorEngine()
        val tor = torControllerOf(engine, TorDirectories.under(context.noBackupFilesDir), OnionFixtures.hosts)
        val bridges = TorBridgeStore(
            object : AutoDownloadPreferences {
                override fun getString(key: String): String? = null

                override fun putString(key: String, value: String) = Unit
            },
        )
        val hits = WakeHits(store, notifier) { now }
        val follower = WakeLogFollower(tor, bridges, WakeLogClient(TorHttp(tor, OnionFixtures.hosts), OnionFixtures.hosts, mock()), hits, store) { now }
        val pass = WakeLogPass(tor, bridges, reader, hits, store, follower) { now }
        runCurrent()

        // When - the job runs
        val result = async { pass.run() }
        runCurrent()
        engine.emit(TorStatus.Ready)
        advanceUntilIdle()

        // Then - the hit was shown, and the gate was never asked
        assertTrue(result.await())
        val titles = context.getSystemService(NotificationManager::class.java).activeNotifications
            .map { it.notification.extras.getCharSequence(Notification.EXTRA_TITLE).toString() }
        assertEquals(listOf("New message"), titles)
        KeyGate.Site.entries.forEach { site -> assertEquals("$site checked by a wake pass", 0, keyGate.checkCount(site)) }
        assertEquals(0, keyGate.refusalCount())
        assertTrue("a DidComInterface was constructed", construction.constructed().isEmpty())
        assertFalse(session.isAuthenticated.value)
        assertFalse("a wake pass made the key vault", File(context.noBackupFilesDir, "nyx_keyvault.bin").exists())
        assertTrue("the gate holds keys after a wake pass", keyGate.isCleared)
    }

    // wiring

    /** An FCM data message carrying [sealed] as its `p`. */
    private fun wake(sealed: ByteArray) = RemoteMessage(
        Bundle().apply {
            putString("v", "1")
            putString("p", Base64.getUrlEncoder().withoutPadding().encodeToString(sealed))
        },
    )

    private fun TestScope.naviaManager() = NaviaManager(AndroidAppDirs(RuntimeEnvironment.getApplication()), StandardTestDispatcher(testScheduler), keyGate, MediatorOriginConfig("https://mediator.example.org"))

    private fun session(naviaManager: NaviaManager, disconnect: Provider<DisconnectWebSocketUseCase>) = AuthenticationStateManager(
        naviaInitializer = NaviaInitializer(NaviaRepositoryImpl(naviaManager, dagger.Lazy { mock<ReceiveDidFactory>() })),
        disconnectWebSocketUseCase = disconnect,
        removePushRegistration = Provider { mock<RemovePushRegistrationUseCase>() },
        requestNotificationPermission = mock { onBlocking { invoke(any()) } doReturn RequestNotificationPermissionUseCase.Result.NotNeeded },
        clearIncomingNotifications = mock<ClearIncomingNotificationsUseCase>(),
        engagedCallHook = NoEngagedCallHook(),
        appLockCleanups = Provider { emptySet() },
        attachmentTransfers = Provider { mock<AttachmentTransferRepository>() },
        keyGate = keyGate,
        databaseLock = mock<DatabaseLock>(),
        workHold = BackupWorkHold(),
        stayConnected = com.nyx.nyxchat.domain.wake.FakeStayConnectedRepository(),
        chooseInitialLevel = Provider { com.nyx.nyxchat.domain.tor.chosenLevel() },
        webSocketInitializer = { mock() },
    )

    private fun appLockObserver(session: AuthenticationStateManager) = AppLockObserver(
        authenticationStateManager = session,
        appLockPolicy = AppLockPolicy(),
        navigationHandler = mock<NavigationHandler>(),
        getAppLockTimeoutUseCase = mock<GetAppLockTimeoutUseCase> { onBlocking { invoke() } doReturn AppLockTimeout.ONE_MINUTE },
        lockAlarm = mock<AppLockAlarm>(),
        presenceCheck = mock<PresenceCheck>(),
    )

    /**
     * The real receipt queue over a message repository that fails the test when it is built: a
     * disconnect with no receipt owed must not reach the database (and the lock empties the queue
     * without reaching it either).
     */
    private fun receiptQueue() = DeliveredReceiptBatcher(
        messages = dagger.Lazy { throw AssertionError("A disconnect with no receipt owed built the message repository") },
        visibility = ForegroundForever,
        scope = CoroutineScope(SupervisorJob()).also { scopes += it },
        random = kotlin.random.Random.Default,
    )

    /** MainActivity's initializer, its handlers and sweeps behind database-backed Lazies. */
    private fun webSocketInitializer(session: AuthenticationStateManager, repository: WebSocketRepositoryImpl, scope: CoroutineScope) = WebSocketInitializer(
        authStateManager = session,
        connectWebSocketUseCase = ConnectWebSocketUseCase(repository, databaseBacked("MainSocketDemand", mock<MainSocketDemand>())),
        disconnectWebSocketUseCase = DisconnectWebSocketUseCase(repository, receiptQueue()),
        webSocketRepository = repository,
        incomingInvitationHandler = databaseBacked("IncomingInvitationHandler", mock<IncomingInvitationHandler>()),
        incomingChatMessageHandler = databaseBacked("IncomingChatMessageHandler", mock<IncomingChatMessageHandler>()),
        incomingGroupMessageHandler = databaseBacked("IncomingGroupMessageHandler", mock<IncomingGroupMessageHandler>()),
        incomingWhistleMessageHandler = databaseBacked("IncomingWhistleMessageHandler", mock<IncomingWhistleMessageHandler>()),
        incomingDeliveredReceiptHandler = databaseBacked("IncomingDeliveredReceiptHandler", mock<IncomingDeliveredReceiptHandler>()),
        incomingAttachmentMessageHandler = databaseBacked("IncomingAttachmentMessageHandler", mock<IncomingAttachmentMessageHandler>()),
        incomingFetchStatusHandler = databaseBacked("IncomingFetchStatusHandler", mock<IncomingFetchStatusHandler>()),
        incomingControlFrameHandler = databaseBacked("IncomingControlFrameHandler", mock<IncomingControlFrameHandler>()),
        retryFailedMessagesUseCase = databaseBacked("RetryFailedMessagesUseCase", mock<RetryFailedMessagesUseCase>()),
        retryPendingGroupFramesUseCase = databaseBacked("RetryPendingGroupFramesUseCase", mock<RetryPendingGroupFramesUseCase>()),
        flushControlOutboxUseCase = databaseBacked("FlushControlOutboxUseCase", mock<FlushControlOutboxUseCase>()),
        resumeUnconfirmedInviteAcceptsUseCase = databaseBacked("ResumeUnconfirmedInviteAcceptsUseCase", mock<ResumeUnconfirmedInviteAcceptsUseCase>()),
        whistleLinks = databaseBacked("whistleLinks", mock<WhistleSession>()),
        readvertiseReceiveDidsUseCase = databaseBacked("ReadvertiseReceiveDidsUseCase", mock<ReadvertiseReceiveDidsUseCase>()),
        ratchetSessions = databaseBacked("RatchetSessions", mock<com.nyx.nyxchat.domain.ratchet.RatchetSessions>()),
        syncPushRegistrationUseCase = databaseBacked("SyncPushRegistrationUseCase", mock<SyncPushRegistrationUseCase>()),
        paySession = dagger.Lazy { com.nyx.nyxchat.domain.pay.PaySession { } },
        freeMonth = dagger.Lazy { com.nyx.nyxchat.domain.pay.FreeMonth.None },
        notificationPermissionPrompter = NotificationPermissionRequester(),
        coroutineScope = scope,
    )

    /** MainNavigation's modal manager, its use cases behind database-backed Lazies. */
    private fun globalModalManager(session: AuthenticationStateManager) = GlobalModalManager(
        acceptInvitationUseCase = databaseBacked("AcceptInvitationUseCase", mock<AcceptInvitationUseCase>()),
        generateInviteQrCodeWithRetryUseCase = databaseBacked("GenerateInviteQrCodeWithRetryUseCase", mock<GenerateInviteQrCodeWithRetryUseCase>()),
        createGroupUseCase = databaseBacked("CreateGroupUseCase", mock<CreateGroupUseCase>()),
        acceptGroupInviteUseCase = databaseBacked("AcceptGroupInviteUseCase", mock<AcceptGroupInviteUseCase>()),
        rejectGroupInviteUseCase = databaseBacked("RejectGroupInviteUseCase", mock<RejectGroupInviteUseCase>()),
        getPendingGroupInvitesUseCase = databaseBacked(
            "GetPendingGroupInvitesUseCase",
            mock<GetPendingGroupInvitesUseCase> { on { invoke() } doReturn flowOf(emptyList()) },
        ),
        observePendingInvitationsUseCase = databaseBacked(
            "ObservePendingInvitationsUseCase",
            mock<ObservePendingInvitationsUseCase> { on { invoke() } doReturn flowOf(emptyList()) },
        ),
        dismissPendingInvitationUseCase = databaseBacked("DismissPendingInvitationUseCase", mock<DismissPendingInvitationUseCase>()),
        observeDistributorConsentUseCase = dagger.Lazy {
            mock<com.nyx.nyxchat.domain.push.usecase.ObserveDistributorConsentUseCase> { on { invoke() } doReturn MutableStateFlow(null) }
        },
        approveDistributorUseCase = dagger.Lazy { mock<com.nyx.nyxchat.domain.push.usecase.ApproveDistributorUseCase>() },
        declineDistributorUseCase = dagger.Lazy { mock<com.nyx.nyxchat.domain.push.usecase.DeclineDistributorUseCase>() },
        authenticationStateManager = session,
        navigationHandler = mock<NavigationHandler>(),
        bitmapDispatcher = StandardTestDispatcher(),
    )

    /**
     * A Lazy standing for a dependency that reaches the database: resolving it records [name] and
     * then derives the database passphrase, as building `AppDatabase` would, before handing out
     * [value]. Before a PIN that derivation is refused, and the refusal reaches the caller.
     */
    private fun <T : Any> databaseBacked(name: String, value: T) = dagger.Lazy {
        resolved += name
        databaseEncryption.getDatabasePassphrase()
        value
    }
}
