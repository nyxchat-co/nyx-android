package com.nyx.nyxchat.domain.websocket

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
import com.nyx.nyxchat.domain.model.Result
import com.nyx.nyxchat.domain.push.usecase.SyncPushRegistrationUseCase
import com.nyx.nyxchat.domain.repository.WebSocketRepository
import com.nyx.nyxchat.domain.sync.PrivacyLevelFollower
import com.nyx.nyxchat.domain.websocket.usecase.ConnectWebSocketUseCase
import com.nyx.nyxchat.domain.websocket.usecase.DisconnectWebSocketUseCase
import com.nyx.nyxchat.domain.websocket.usecase.ReadvertiseReceiveDidsUseCase
import com.nyx.nyxchat.domain.whistle.WhistleSession
import com.nyx.nyxchat.domain.whistle.handler.IncomingWhistleMessageHandler
import com.nyx.nyxchat.ui.notification.NotificationPermissionRequester
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.eq
import org.mockito.kotlin.inOrder
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Pins the order in which [WebSocketInitializer] starts and ends a socket session.
 *
 * WebSocketManager leaves a message that finds no handler unrecorded and unACKed, and it drops a
 * message whose connection disconnect() has retired. Both rules are only sound when every frame of
 * a live connection sees the full handler set: the handlers go in before connect() and come out
 * only after disconnect().
 *
 * Each handler is checked against the connect or disconnect call on its own, so the tests pin no
 * order among the handlers themselves. The ids registered and removed must be exactly
 * [HANDLER_IDS], each once, so a handler added later cannot slip past the ordering checks.
 *
 * A CancellationException out of either use case must end the auth collector rather than be
 * logged and swallowed like a failure.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class WebSocketInitializerSessionTest {

    private companion object {
        val HANDLER_IDS = listOf(
            "invitation_handler",
            "chat_message_handler",
            "group_message_handler",
            "whistle_message_handler",
            "delivered_receipt_handler",
            "attachment_message_handler",
            "fetch_status_handler",
            "control_frame_handler",
            "ratchet_init_handler",
        )
    }

    private val authStateManager: AuthenticationStateManager = mock()
    private val privacyLevel: PrivacyLevelFollower = mock()
    private val webSocketRepository: WebSocketRepository = mock()
    private val connectWebSocketUseCase: ConnectWebSocketUseCase = mock()
    private val disconnectWebSocketUseCase: DisconnectWebSocketUseCase = mock()
    private val isAuthenticated = MutableStateFlow(false)

    private val scopes = mutableListOf<CoroutineScope>()

    /** The names of the Lazy dependencies the initializer resolved, in order. */
    private val resolved = mutableListOf<String>()

    /** What the handlers and sweeps resolved: the whistle links are not one of them, they follow the session. */
    private val resolvedHandlers get() = resolved.filter { it != "whistleLinks" }

    private val whistleLinks: WhistleSession = mock()

    @Before
    fun setUp() = runTest {
        whenever(authStateManager.isSetupCompleted).thenReturn(MutableStateFlow(true))
        whenever(authStateManager.isAuthenticated).thenReturn(isAuthenticated)
        whenever(webSocketRepository.isConnected).thenReturn(MutableStateFlow(false))
        whenever(connectWebSocketUseCase.invoke()).thenReturn(Result.Success(Unit))
        whenever(disconnectWebSocketUseCase.invoke()).thenReturn(Result.Success(Unit))
    }

    @After
    fun tearDown() {
        scopes.forEach { it.cancel() }
    }

    @Test
    fun `should register every handler before it connects`() = runTest {
        // Given
        isAuthenticated.value = true

        // When
        startInitializer()

        // Then
        HANDLER_IDS.forEach { id ->
            val order = inOrder(webSocketRepository, connectWebSocketUseCase)
            order.verify(webSocketRepository).addMessageHandler(eq(id), any())
            order.verify(connectWebSocketUseCase).invoke()
        }
        val registered = argumentCaptor<String>()
        verify(webSocketRepository, times(HANDLER_IDS.size)).addMessageHandler(registered.capture(), any())
        assertEquals(HANDLER_IDS.sorted(), registered.allValues.sorted())
    }

    @Test
    fun `should replay the pending inbound frames after every handler is registered and before it connects`() = runTest {
        // Given
        isAuthenticated.value = true

        // When
        startInitializer()

        // Then - the replay runs the handlers over the frames a previous session left PENDING, so
        // it needs them all in, and it goes before the first frame of the new socket
        HANDLER_IDS.forEach { id ->
            val order = inOrder(webSocketRepository, connectWebSocketUseCase)
            order.verify(webSocketRepository).addMessageHandler(eq(id), any())
            order.verify(webSocketRepository).replayInbox()
            order.verify(connectWebSocketUseCase).invoke()
        }
        verify(webSocketRepository, times(1)).replayInbox()
    }

    @Test
    fun `should disconnect before it removes any handler`() = runTest {
        // Given a live session
        isAuthenticated.value = true
        startInitializer()

        // When the user is no longer authenticated
        isAuthenticated.value = false
        runCurrent()

        // Then every handler comes out, and only after the disconnect
        HANDLER_IDS.forEach { id ->
            val order = inOrder(disconnectWebSocketUseCase, webSocketRepository)
            order.verify(disconnectWebSocketUseCase).invoke()
            order.verify(webSocketRepository).removeMessageHandler(id)
        }
        val removed = argumentCaptor<String>()
        verify(webSocketRepository, times(HANDLER_IDS.size)).removeMessageHandler(removed.capture())
        assertEquals(HANDLER_IDS.sorted(), removed.allValues.sorted())
    }

    @Test
    fun `should end the auth collector when connecting is cancelled`() = runTest {
        // Given a connect that is cancelled
        whenever(connectWebSocketUseCase.invoke()).thenThrow(CancellationException("scope cancelled"))
        isAuthenticated.value = true
        startInitializer()

        // When the user is no longer authenticated
        isAuthenticated.value = false
        runCurrent()

        // Then the collector is gone: the cancellation was not swallowed as a failed connect
        verify(connectWebSocketUseCase).invoke()
        verify(disconnectWebSocketUseCase, never()).invoke()
    }

    @Test
    fun `should end the auth collector when disconnecting is cancelled`() = runTest {
        // Given a live session whose disconnect is cancelled
        whenever(disconnectWebSocketUseCase.invoke()).thenThrow(CancellationException("scope cancelled"))
        isAuthenticated.value = true
        startInitializer()
        isAuthenticated.value = false
        runCurrent()
        verify(disconnectWebSocketUseCase).invoke()

        // When the user signs in again
        isAuthenticated.value = true
        runCurrent()

        // Then the collector is gone: the cancellation was not swallowed as a failed disconnect
        verify(connectWebSocketUseCase, times(1)).invoke()
    }

    @Test
    fun `should resolve no handler and no sweep to start, or at the first unauthenticated state`() = runTest {
        // Given - the login screen: MainActivity builds the initializer before any PIN

        // When
        startInitializer()

        // Then - the handlers and sweeps, and the repositories and database behind them, are
        // not built
        verify(disconnectWebSocketUseCase).invoke()
        assertEquals(emptyList<String>(), resolved)
    }

    @Test
    fun `should build no whistle link before a session opened`() = runTest {
        // Given - the login screen: the initializer is built and told nobody is signed in
        startInitializer()

        // Then - nothing of the whistle side is built or ended, and Tor is not touched
        assertFalse("whistleLinks" in resolved)
    }

    @Test
    fun `should open the whistle links after the handlers and the replay, and before the socket connects`() = runTest {
        // When - a session starts
        isAuthenticated.value = true
        startInitializer()

        // Then
        val order = inOrder(webSocketRepository, whistleLinks, connectWebSocketUseCase)
        order.verify(webSocketRepository).replayInbox()
        order.verify(whistleLinks).onSessionOpen()
        order.verify(connectWebSocketUseCase).invoke()
    }

    @Test
    fun `should settle the level as a session opens, before the socket connects, and not while nobody is signed in`() = runTest {
        startInitializer()
        verify(privacyLevel, never()).settle()

        isAuthenticated.value = true
        runCurrent()

        val order = inOrder(webSocketRepository, privacyLevel, connectWebSocketUseCase)
        order.verify(webSocketRepository).replayInbox()
        order.verify(privacyLevel).settle()
        order.verify(connectWebSocketUseCase).invoke()
    }

    @Test
    fun `should connect although the level could not be settled`() = runTest {
        whenever(privacyLevel.settle()).thenThrow(IllegalStateException("broken"))

        isAuthenticated.value = true
        startInitializer()

        verify(connectWebSocketUseCase).invoke()
    }

    @Test
    fun `should end the whistle links and Tor before the main socket disconnects`() = runTest {
        // Given - a live session
        isAuthenticated.value = true
        startInitializer()

        // When - the user locks or logs out
        isAuthenticated.value = false
        runCurrent()

        // Then - origins are retired and the sockets closed before the handlers go
        val order = inOrder(whistleLinks, disconnectWebSocketUseCase, webSocketRepository)
        order.verify(whistleLinks).onSessionClosed()
        order.verify(disconnectWebSocketUseCase).invoke()
        order.verify(webSocketRepository, org.mockito.kotlin.atLeastOnce()).removeMessageHandler(any())
    }

    @Test
    fun `should resolve a handler only when a frame reaches it`() = runTest {
        // Given - a session, its handlers registered
        isAuthenticated.value = true
        startInitializer()
        val handlers = argumentCaptor<suspend (String) -> Unit>()
        val ids = argumentCaptor<String>()
        verify(webSocketRepository, times(HANDLER_IDS.size)).addMessageHandler(ids.capture(), handlers.capture())
        assertEquals("registering resolved a handler", emptyList<String>(), resolvedHandlers)

        // When - a frame reaches the chat handler
        handlers.allValues[ids.allValues.indexOf("chat_message_handler")].invoke("{}")

        // Then
        assertEquals(listOf("incomingChatMessageHandler"), resolvedHandlers)
    }

    @Test
    fun `should resolve the attachment handlers only when a frame reaches each`() = runTest {
        // Given - a session, its handlers registered
        isAuthenticated.value = true
        startInitializer()
        val handlers = argumentCaptor<suspend (String) -> Unit>()
        val ids = argumentCaptor<String>()
        verify(webSocketRepository, times(HANDLER_IDS.size)).addMessageHandler(ids.capture(), handlers.capture())
        assertEquals("registering resolved a handler", emptyList<String>(), resolvedHandlers)

        // When - a frame reaches the descriptor handler, then the fetch-status handler
        handlers.allValues[ids.allValues.indexOf("attachment_message_handler")].invoke("{}")
        handlers.allValues[ids.allValues.indexOf("fetch_status_handler")].invoke("{}")

        // Then - each was built by its own frame, and the transfer layer behind them by neither
        assertEquals(listOf("incomingAttachmentMessageHandler", "incomingFetchStatusHandler"), resolvedHandlers)
    }

    /** A Lazy that records its resolution under [name] each time it hands out [value]. */
    private fun <T : Any> recorded(name: String, value: T) = dagger.Lazy {
        resolved += name
        value
    }

    private fun TestScope.startInitializer(): WebSocketInitializer {
        // A child of the background scope, which runTest cancels before it drains the scheduler: the daily push pass never ends on its own
        val scope = CoroutineScope(StandardTestDispatcher(testScheduler) + SupervisorJob(backgroundScope.coroutineContext[Job]))
        scopes += scope
        val initializer = WebSocketInitializer(
            authStateManager = authStateManager,
            connectWebSocketUseCase = connectWebSocketUseCase,
            disconnectWebSocketUseCase = disconnectWebSocketUseCase,
            webSocketRepository = webSocketRepository,
            incomingInvitationHandler = recorded("incomingInvitationHandler", mock<IncomingInvitationHandler>()),
            incomingChatMessageHandler = recorded("incomingChatMessageHandler", mock<IncomingChatMessageHandler>()),
            incomingGroupMessageHandler = recorded("incomingGroupMessageHandler", mock<IncomingGroupMessageHandler>()),
            incomingWhistleMessageHandler = recorded("incomingWhistleMessageHandler", mock<IncomingWhistleMessageHandler>()),
            incomingDeliveredReceiptHandler = recorded("incomingDeliveredReceiptHandler", mock<IncomingDeliveredReceiptHandler>()),
            incomingAttachmentMessageHandler = recorded("incomingAttachmentMessageHandler", mock<IncomingAttachmentMessageHandler>()),
            incomingFetchStatusHandler = recorded("incomingFetchStatusHandler", mock<IncomingFetchStatusHandler>()),
            incomingControlFrameHandler = recorded("incomingControlFrameHandler", mock<IncomingControlFrameHandler>()),
            retryFailedMessagesUseCase = recorded("retryFailedMessagesUseCase", mock<RetryFailedMessagesUseCase>()),
            retryPendingGroupFramesUseCase = recorded("retryPendingGroupFramesUseCase", mock<RetryPendingGroupFramesUseCase>()),
            flushControlOutboxUseCase = recorded("flushControlOutboxUseCase", mock<FlushControlOutboxUseCase>()),
            resumeUnconfirmedInviteAcceptsUseCase = recorded("resumeUnconfirmedInviteAcceptsUseCase", mock<ResumeUnconfirmedInviteAcceptsUseCase>()),
            whistleLinks = recorded("whistleLinks", whistleLinks),
            readvertiseReceiveDidsUseCase = recorded("readvertiseReceiveDidsUseCase", mock<ReadvertiseReceiveDidsUseCase>()),
            ratchetSessions = dagger.Lazy { mock<com.nyx.nyxchat.domain.ratchet.RatchetSessions>() },
            syncPushRegistrationUseCase = recorded("syncPushRegistrationUseCase", mock<SyncPushRegistrationUseCase>()),
            paySession = dagger.Lazy { com.nyx.nyxchat.domain.pay.PaySession { } },
            freeMonth = dagger.Lazy { com.nyx.nyxchat.domain.pay.FreeMonth.None },
            notificationPermissionPrompter = NotificationPermissionRequester(),
            privacyLevel = dagger.Lazy { privacyLevel },
            coroutineScope = scope,
        )
        // Let the collectors subscribe and act on the initial state
        runCurrent()
        return initializer
    }
}
