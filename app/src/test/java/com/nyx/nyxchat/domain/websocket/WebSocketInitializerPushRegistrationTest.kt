package com.nyx.nyxchat.domain.websocket

import com.nyx.nyxchat.constants.AppConstants
import com.nyx.nyxchat.data.push.BackgroundDeliveryAvailability
import com.nyx.nyxchat.data.push.BackgroundDeliverySwitchSignal
import com.nyx.nyxchat.data.push.DevicePushKeySlot
import com.nyx.nyxchat.data.push.DevicePushKeys
import com.nyx.nyxchat.data.push.FakeUnifiedPushGateway
import com.nyx.nyxchat.data.push.JcaPushKeystore
import com.nyx.nyxchat.data.push.PlayServicesStatus
import com.nyx.nyxchat.data.push.PushControl
import com.nyx.nyxchat.data.push.PushStateStore
import com.nyx.nyxchat.data.push.PushTokenClient
import com.nyx.nyxchat.data.push.PushTokens
import com.nyx.nyxchat.data.push.PushTransportKind
import com.nyx.nyxchat.data.push.PushWakeType
import com.nyx.nyxchat.data.push.WebPushKeys
import com.nyx.nyxchat.data.push.newPushRegistrar
import com.nyx.nyxchat.domain.attachment.handler.IncomingAttachmentMessageHandler
import com.nyx.nyxchat.domain.attachment.handler.IncomingFetchStatusHandler
import com.nyx.nyxchat.domain.auth.AuthenticationStateManager
import com.nyx.nyxchat.domain.chat.handler.IncomingChatMessageHandler
import com.nyx.nyxchat.domain.control.handler.IncomingControlFrameHandler
import com.nyx.nyxchat.domain.control.usecase.FlushControlOutboxUseCase
import com.nyx.nyxchat.domain.group.handler.IncomingGroupMessageHandler
import com.nyx.nyxchat.domain.group.usecase.RetryPendingGroupFramesUseCase
import com.nyx.nyxchat.domain.invite.handler.IncomingInvitationHandler
import com.nyx.nyxchat.domain.invite.usecase.ResumeUnconfirmedInviteAcceptsUseCase
import com.nyx.nyxchat.domain.message.handler.IncomingDeliveredReceiptHandler
import com.nyx.nyxchat.domain.message.usecase.RetryFailedMessagesUseCase
import com.nyx.nyxchat.domain.notification.WakeNotifier
import com.nyx.nyxchat.domain.notification.model.NotificationKind
import com.nyx.nyxchat.domain.push.usecase.SyncPushRegistrationUseCase
import com.nyx.nyxchat.domain.repository.WebSocketRepository
import com.nyx.nyxchat.domain.tor.model.PrivacyLevel
import com.nyx.nyxchat.domain.websocket.model.ControlResult
import com.nyx.nyxchat.domain.websocket.usecase.ConnectWebSocketUseCase
import com.nyx.nyxchat.domain.websocket.usecase.DisconnectWebSocketUseCase
import com.nyx.nyxchat.domain.websocket.usecase.ReadvertiseReceiveDidsUseCase
import com.nyx.nyxchat.domain.whistle.WhistleSession
import com.nyx.nyxchat.domain.whistle.handler.IncomingWhistleMessageHandler
import com.nyx.nyxchat.ui.notification.NotificationPermissionRequester
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.mockito.kotlin.doSuspendableAnswer
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/**
 * Pins when [WebSocketInitializer] brings the push registration up to date
 * (`docs/protocols/push.md`, "Registration"): once an authenticated connection has held for 1 s, and
 * again each time the user allows notifications while one is up. The registrar registers `message`
 * only while a message wake can show, and on API 33+ the PIN's permission dialog is usually still
 * open when the connection's own pass runs, so without the second trigger a new install would wait
 * for its next connection to register at all. A grant does not cancel a pass in flight: the
 * registrar sends one push frame at a time.
 *
 * The initializer's scope runs on the test scheduler, so the settle delay is virtual time. The user
 * stays logged out, so only `isConnected` drives the passes. The last test runs the real registrar
 * on a fake control channel and checks what it sends.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class WebSocketInitializerPushRegistrationTest {

    @get:Rule
    val folder = TemporaryFolder()

    private val authStateManager: AuthenticationStateManager = mock()
    private val webSocketRepository: WebSocketRepository = mock()
    private val syncPushRegistration: SyncPushRegistrationUseCase = mock()
    private val connected = MutableStateFlow(false)
    private val requester = NotificationPermissionRequester()

    private val scopes = mutableListOf<CoroutineScope>()

    @Before
    fun setUp() {
        whenever(authStateManager.isSetupCompleted).thenReturn(MutableStateFlow(false))
        whenever(authStateManager.isAuthenticated).thenReturn(MutableStateFlow(false))
        whenever(authStateManager.chatsReopened).thenReturn(MutableSharedFlow())
        whenever(webSocketRepository.isConnected).thenReturn(connected)
    }

    @After
    fun tearDown() {
        scopes.forEach { it.cancel() }
    }

    @Test
    fun `the refresh of a registration on a socket that stays up falls well inside the mediator's 30 day purge`() {
        val dayMs = 24L * 60 * 60 * 1_000
        // The registrar renews at 7 days; the daily pass can be late by its jitter, and a pass can fail once
        val worstWaitMs = com.nyx.nyxchat.data.push.PushRegistrar.REFRESH_DAYS * dayMs +
            2 * (AppConstants.Mediator.READVERTISE_INTERVAL_MS + AppConstants.Mediator.READVERTISE_JITTER_MS)
        org.junit.Assert.assertTrue(worstWaitMs < 30 * dayMs - 7 * dayMs)
    }

    @Test
    fun `should bring the push registration up to date once the connection has held for 1 s`() = runTest {
        // Given
        startInitializer()

        // When
        connected.value = true
        runCurrent()

        // Then
        advanceTimeBy(999)
        verify(syncPushRegistration, never()).invoke()
        advanceTimeBy(2)
        verify(syncPushRegistration, times(1)).invoke()
    }

    @Test
    fun `should bring it up to date again when notifications are allowed, without a new connection`() = runTest {
        // Given - the connection's own pass has run
        startInitializer()
        connected.value = true
        runCurrent()
        advanceTimeBy(1_001)
        verify(syncPushRegistration, times(1)).invoke()

        // When - the user denies, then allows, on the same connection
        requester.onResult(false)
        runCurrent()
        verify(syncPushRegistration, times(1)).invoke()
        requester.onResult(true)
        runCurrent()

        // Then - at once, with no settle delay
        verify(syncPushRegistration, times(2)).invoke()
    }

    @Test
    fun `should not bring it up to date for a grant while no connection is authenticated`() = runTest {
        // Given
        startInitializer()

        // When
        requester.onResult(true)
        runCurrent()
        advanceTimeBy(10_000)

        // Then - the next authenticated connection brings it up to date instead
        verify(syncPushRegistration, never()).invoke()
    }

    @Test
    fun `should not cancel a pass in flight when notifications are allowed`() = runTest {
        // Given - the connection's pass waits on the mediator's answer
        val answer = CompletableDeferred<Unit>()
        var passes = 0
        var cancelled = 0
        whenever(syncPushRegistration.invoke()).doSuspendableAnswer {
            if (++passes == 1) {
                try {
                    answer.await()
                } catch (e: CancellationException) {
                    cancelled++
                    throw e
                }
            }
        }
        startInitializer()
        connected.value = true
        runCurrent()
        advanceTimeBy(1_001)

        // When
        requester.onResult(true)
        runCurrent()

        // Then - the grant's pass runs beside it; the registrar's own lock puts its frame second
        assertEquals(2, passes)
        assertEquals(0, cancelled)
        answer.complete(Unit)
        runCurrent()
        assertEquals(0, cancelled)
    }

    @Test
    fun `should register message wakes once notifications are allowed after the connection's pass`() = runTest {
        // Given - the real registrar; the dialog is still open when the connection's pass runs, so
        // a message wake cannot show yet and nothing is registered
        val push = Push(StandardTestDispatcher(testScheduler), File(folder.root, "no_backup"))
        startInitializer(sync = SyncPushRegistrationUseCase(push.registrar))
        connected.value = true
        runCurrent()
        advanceTimeBy(1_001)
        assertEquals(emptyList<String>(), push.sent)

        // When - the user taps Allow
        push.messageWakesCanShow = true
        requester.onResult(true)
        runCurrent()

        // Then - registered on the same connection
        assertEquals(listOf(PUSH_REGISTER), push.sent)
    }

    @Test
    fun `should bring it up to date once a day while the same connection stays up`() = runTest {
        // Given - a connection that holds for weeks, as all chats over Tor keep one
        startInitializer()
        connected.value = true
        runCurrent()
        advanceTimeBy(1_001)
        verify(syncPushRegistration, times(1)).invoke()

        // When - a day passes, with the jitter of the daily re-advertise at its longest
        advanceTimeBy(AppConstants.Mediator.READVERTISE_INTERVAL_MS - 1_000)
        verify(syncPushRegistration, times(1)).invoke()
        advanceTimeBy(AppConstants.Mediator.READVERTISE_JITTER_MS + 1_000)

        // Then - one more pass, and another a day after that
        verify(syncPushRegistration, times(2)).invoke()
        advanceTimeBy(AppConstants.Mediator.READVERTISE_INTERVAL_MS + AppConstants.Mediator.READVERTISE_JITTER_MS)
        verify(syncPushRegistration, times(3)).invoke()
        // The daily loop never ends on its own; the test's end would wait for it for ever
        scopes.forEach { it.cancel() }
    }

    @Test
    fun `should renew a UnifiedPush registration in the daily pass, as it renews a Google one`() = runTest {
        // Given - the real registrar with UnifiedPush selected and registered on day 0, on a connection that stays up
        val push = Push(StandardTestDispatcher(testScheduler), File(folder.root, "no_backup"), unifiedPush = true)
        startInitializer(sync = SyncPushRegistrationUseCase(push.registrar))
        connected.value = true
        runCurrent()
        advanceTimeBy(1_001)
        assertEquals("a current registration sends nothing", emptyList<String>(), push.sent)

        // When - the registration is a week old by the time the daily pass runs
        push.today = 8
        advanceTimeBy(AppConstants.Mediator.READVERTISE_INTERVAL_MS + AppConstants.Mediator.READVERTISE_JITTER_MS)

        // Then - it is renewed for the transport that is selected
        assertEquals(listOf(PUSH_REGISTER), push.sent)
        assertEquals(listOf("unifiedpush"), push.platforms)
        scopes.forEach { it.cancel() }
    }

    @Test
    fun `should stop the daily passes when the connection ends, and start them again with the next one`() = runTest {
        startInitializer()
        connected.value = true
        runCurrent()
        advanceTimeBy(1_001)

        connected.value = false
        runCurrent()
        advanceTimeBy(3 * AppConstants.Mediator.READVERTISE_INTERVAL_MS)
        verify(syncPushRegistration, times(1)).invoke()

        connected.value = true
        runCurrent()
        advanceTimeBy(1_001)
        verify(syncPushRegistration, times(2)).invoke()
        scopes.forEach { it.cancel() }
    }

    /** The real push registrar on a connection that lists `push/1` and ACKs every frame. */
    private class Push(dispatcher: CoroutineDispatcher, noBackupDir: File, unifiedPush: Boolean = false) {
        val sent = mutableListOf<String>()
        val platforms = mutableListOf<String>()
        var messageWakesCanShow = false
        var today = 0L

        private val keystore = JcaPushKeystore()
        private val store = PushStateStore(keystore) { noBackupDir }
        private val gateway = FakeUnifiedPushGateway()

        init {
            if (unifiedPush) {
                // A UnifiedPush registration made on day 0 and current: the endpoint, its keys, the key in slot A
                gateway.installed = listOf("org.ntfy")
                gateway.saved = "org.ntfy"
                keystore.importDeviceKey(DevicePushKeySlot.A.alias, ByteArray(32) { 9 })
                store.update {
                    it.copy(
                        transport = PushTransportKind.UNIFIED_PUSH,
                        token = "https://push.example/up/abc",
                        webPush = WebPushKeys("B" + "p".repeat(86), "a".repeat(22)),
                        vapid = "B" + "v".repeat(86),
                        currentKey = DevicePushKeySlot.A,
                        approvedDistributor = "org.ntfy",
                        approvedDistributorCert = gateway.certificate("org.ntfy"),
                        registeredDay = 0,
                        registeredWakes = setOf(PushWakeType.MESSAGE),
                    )
                }
                messageWakesCanShow = true
            }
        }

        val registrar = newPushRegistrar(
            control = object : PushControl {
                override fun listsPush() = true

                override fun listsUnifiedPush() = unifiedPush

                override fun listsCall() = false

                override fun vapidKey(): String? = if (unifiedPush) "B" + "v".repeat(86) else null

                override suspend fun send(type: String, members: JSONObject, id: String, unifiedPush: Boolean): ControlResult {
                    sent += type
                    platforms += members.optString("platform")
                    return ControlResult.Acked
                }
            },
            store = store,
            keys = DevicePushKeys(keystore),
            tokens = PushTokens(
                object : PushTokenClient {
                    override suspend fun deleteToken() = Unit

                    override suspend fun fetchToken() = "token"

                    override suspend fun deleteInstallation() = Unit
                },
                store,
                dispatcher,
            ) { noBackupDir },
            availability = BackgroundDeliveryAvailability(firebaseConfigured = true) { PlayServicesStatus.READY },
            wakeNotifier = object : WakeNotifier {
                override fun notifyWake(kinds: Set<NotificationKind>) = Unit

                override fun canShowMessageWakes() = messageWakesCanShow

                override fun canShowRing() = true
            },
            switchSignal = BackgroundDeliverySwitchSignal(),
            ioDispatcher = dispatcher,
            scope = CoroutineScope(dispatcher + SupervisorJob()),
            today = { today },
            level = { if (unifiedPush) PrivacyLevel.TOR else PrivacyLevel.STANDARD },
            gateway = gateway,
        )
    }

    private fun TestScope.startInitializer(sync: SyncPushRegistrationUseCase = syncPushRegistration): WebSocketInitializer {
        // A child of the background scope, which runTest cancels before it drains the scheduler: the daily push pass never ends on its own
        val scope = CoroutineScope(StandardTestDispatcher(testScheduler) + SupervisorJob(backgroundScope.coroutineContext[Job]))
        scopes += scope
        val initializer = WebSocketInitializer(
            authStateManager = authStateManager,
            connectWebSocketUseCase = mock<ConnectWebSocketUseCase>(),
            disconnectWebSocketUseCase = mock<DisconnectWebSocketUseCase>(),
            webSocketRepository = webSocketRepository,
            incomingInvitationHandler = dagger.Lazy { mock<IncomingInvitationHandler>() },
            incomingChatMessageHandler = dagger.Lazy { mock<IncomingChatMessageHandler>() },
            incomingGroupMessageHandler = dagger.Lazy { mock<IncomingGroupMessageHandler>() },
            incomingWhistleMessageHandler = dagger.Lazy { mock<IncomingWhistleMessageHandler>() },
            incomingDeliveredReceiptHandler = dagger.Lazy { mock<IncomingDeliveredReceiptHandler>() },
            incomingAttachmentMessageHandler = dagger.Lazy { mock<IncomingAttachmentMessageHandler>() },
            incomingFetchStatusHandler = dagger.Lazy { mock<IncomingFetchStatusHandler>() },
            incomingControlFrameHandler = dagger.Lazy { mock<IncomingControlFrameHandler>() },
            retryFailedMessagesUseCase = dagger.Lazy { mock<RetryFailedMessagesUseCase>() },
            retryPendingGroupFramesUseCase = dagger.Lazy { mock<RetryPendingGroupFramesUseCase>() },
            flushControlOutboxUseCase = dagger.Lazy { mock<FlushControlOutboxUseCase>() },
            resumeUnconfirmedInviteAcceptsUseCase = dagger.Lazy { mock<ResumeUnconfirmedInviteAcceptsUseCase>() },
            whistleLinks = dagger.Lazy { mock<WhistleSession>() },
            readvertiseReceiveDidsUseCase = dagger.Lazy { mock<ReadvertiseReceiveDidsUseCase>() },
            ratchetSessions = dagger.Lazy { mock<com.nyx.nyxchat.domain.ratchet.RatchetSessions>() },
            syncPushRegistrationUseCase = dagger.Lazy { sync },
            paySession = dagger.Lazy { com.nyx.nyxchat.domain.pay.PaySession { } },
            freeMonth = dagger.Lazy { com.nyx.nyxchat.domain.pay.FreeMonth.None },
            notificationPermissionPrompter = requester,
            coroutineScope = scope,
        )
        // Let the collectors subscribe and see the initial state
        runCurrent()
        return initializer
    }

    private companion object {
        const val PUSH_REGISTER = "https://didcomm.org/navia/1.0/push-register"
    }
}
