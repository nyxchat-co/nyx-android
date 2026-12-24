package com.nyx.nyxchat.domain.websocket

import com.nyx.nyxchat.constants.AppConstants.WebSocket.SEND_CONFIRM_TIMEOUT_MS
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
import com.nyx.nyxchat.domain.push.usecase.SyncPushRegistrationUseCase
import com.nyx.nyxchat.domain.repository.ControlFlushSummary
import com.nyx.nyxchat.domain.repository.WebSocketRepository
import com.nyx.nyxchat.domain.websocket.usecase.ConnectWebSocketUseCase
import com.nyx.nyxchat.domain.websocket.usecase.DisconnectWebSocketUseCase
import com.nyx.nyxchat.domain.websocket.usecase.ReadvertiseReceiveDidsUseCase
import com.nyx.nyxchat.domain.whistle.WhistleSession
import com.nyx.nyxchat.domain.whistle.handler.IncomingWhistleMessageHandler
import com.nyx.nyxchat.ui.notification.NotificationPermissionRequester
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.doSuspendableAnswer
import org.mockito.kotlin.inOrder
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.stub
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Pins how [WebSocketInitializer] replays the outboxes once an authenticated connection has held
 * for its settle delay: queued group rosters, then the messages left in FAILED, with unconfirmed
 * invite accepts resumed alongside them.
 *
 * Rosters go before messages because every roster still missing silently drops other members'
 * messages at the member who lacks it: an unknown group DID routes nowhere, and the frame is ACKed
 * and lost. An unconfirmed accept starts at once, since its scanner may already show the chat as
 * live, but beside the rosters: it waits up to 10 s for the mediator's confirmation, and must not
 * hold them back.
 *
 * The initializer's scope runs on the test scheduler, so the 2 s settle delay is virtual time. The
 * user stays logged out, so the connect path stays idle and only `isConnected` drives the sweep.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class WebSocketInitializerOutboxSweepTest {

    private val authStateManager: AuthenticationStateManager = mock()
    private val webSocketRepository: WebSocketRepository = mock()
    private val retryPendingGroupFramesUseCase: RetryPendingGroupFramesUseCase = mock()
    private val flushControlOutboxUseCase: FlushControlOutboxUseCase = mock()
    private val retryFailedMessagesUseCase: RetryFailedMessagesUseCase = mock()
    private val readvertiseReceiveDidsUseCase: ReadvertiseReceiveDidsUseCase = mock()
    private val resumeUnconfirmedInviteAcceptsUseCase: ResumeUnconfirmedInviteAcceptsUseCase = mock()
    private val connected = MutableStateFlow(false)

    private val scopes = mutableListOf<CoroutineScope>()

    @Before
    fun setUp() = runTest {
        whenever(authStateManager.isSetupCompleted).thenReturn(MutableStateFlow(false))
        whenever(authStateManager.isAuthenticated).thenReturn(MutableStateFlow(false))
        whenever(authStateManager.chatsReopened).thenReturn(MutableSharedFlow())
        whenever(webSocketRepository.isConnected).thenReturn(connected)
        whenever(retryPendingGroupFramesUseCase.invoke())
            .thenReturn(RetryPendingGroupFramesUseCase.Summary(attempted = 0, completed = 0, skipped = 0))
        whenever(flushControlOutboxUseCase.atConnect()).thenReturn(ControlFlushSummary(sent = 0, dropped = 0, owed = 0))
        whenever(retryFailedMessagesUseCase.invoke())
            .thenReturn(RetryFailedMessagesUseCase.Result(attempted = 0, resent = 0, skipped = 0))
        whenever(readvertiseReceiveDidsUseCase.readvertiseUntilCancelled()).thenReturn(Unit)
    }

    @After
    fun tearDown() {
        scopes.forEach { it.cancel() }
    }

    @Test
    fun `should replay queued rosters before the message outbox once the connection settles`() = runTest {
        // Given
        startInitializer()

        // When the connection authenticates and holds
        connected.value = true
        runCurrent()

        // Then nothing replays inside the settle delay
        advanceTimeBy(1_999)
        verify(resumeUnconfirmedInviteAcceptsUseCase, never()).resumeUntilCancelled()
        verify(retryPendingGroupFramesUseCase, never()).invoke()
        verify(retryFailedMessagesUseCase, never()).invoke()

        // And after it, rosters go ahead of messages, and unconfirmed accepts are resumed too
        advanceTimeBy(2)
        val order = inOrder(retryPendingGroupFramesUseCase, retryFailedMessagesUseCase)
        order.verify(retryPendingGroupFramesUseCase).invoke()
        order.verify(retryFailedMessagesUseCase).invoke()
        verify(resumeUnconfirmedInviteAcceptsUseCase).resumeUntilCancelled()
    }

    @Test
    fun `should send the owed control frames between the rosters and the messages`() = runTest {
        // Given
        startInitializer()

        // When the connection authenticates and holds past the settle delay
        connected.value = true
        runCurrent()
        advanceTimeBy(1_999)
        verify(flushControlOutboxUseCase, never()).atConnect()
        advanceTimeBy(2)

        // Then the chat timers owed to peers go after the rosters and ahead of the messages
        val order = inOrder(retryPendingGroupFramesUseCase, flushControlOutboxUseCase, retryFailedMessagesUseCase)
        order.verify(retryPendingGroupFramesUseCase).invoke()
        order.verify(flushControlOutboxUseCase).atConnect()
        order.verify(retryFailedMessagesUseCase).invoke()
    }

    @Test
    fun `should send the owed control frames again on every reconnect`() = runTest {
        // Given a connection that held and dropped
        startInitializer()
        connected.value = true
        runCurrent()
        advanceTimeBy(2_001)
        connected.value = false
        runCurrent()

        // When it comes back and holds
        connected.value = true
        runCurrent()
        advanceTimeBy(2_001)

        // Then the outbox is flushed once per connection
        verify(flushControlOutboxUseCase, times(2)).atConnect()
    }

    @Test
    fun `should not hold the roster and message replay back behind an unconfirmed accept`() = runTest {
        // Given an accept whose barrier ACK is slow to come back: a device thawing with a decode
        // backlog can take the whole confirmation budget
        resumeUnconfirmedInviteAcceptsUseCase.stub {
            onBlocking { resumeUntilCancelled() } doSuspendableAnswer { delay(SEND_CONFIRM_TIMEOUT_MS) }
        }
        startInitializer()

        // When the connection authenticates and holds past the settle delay
        connected.value = true
        runCurrent()
        advanceTimeBy(2_001)

        // Then rosters and messages go out while the accept is still waiting
        verify(resumeUnconfirmedInviteAcceptsUseCase).resumeUntilCancelled()
        verify(retryPendingGroupFramesUseCase).invoke()
        verify(retryFailedMessagesUseCase).invoke()
    }

    @Test
    fun `should cancel an in-flight accept resume when the connection drops`() = runTest {
        // Given an accept resume still waiting on the mediator when the connection goes away
        var interrupted = false
        resumeUnconfirmedInviteAcceptsUseCase.stub {
            onBlocking { resumeUntilCancelled() } doSuspendableAnswer {
                try {
                    awaitCancellation()
                } finally {
                    interrupted = true
                }
            }
        }
        startInitializer()
        connected.value = true
        runCurrent()
        advanceTimeBy(2_001)

        // When the connection drops mid-resume
        connected.value = false
        runCurrent()

        // Then it goes with the rest of the sweep rather than outliving the connection it was for
        assertTrue("The in-flight accept resume was cancelled", interrupted)
    }

    @Test
    fun `should watch for the foreground to replay what the outbox deferred, while the connection holds`() = runTest {
        // Given a watcher that runs until it is cancelled
        var started = 0
        var stopped = false
        retryFailedMessagesUseCase.stub {
            onBlocking { replayDeferredUntilCancelled() } doSuspendableAnswer {
                started++
                try {
                    awaitCancellation()
                } finally {
                    stopped = true
                }
            }
        }
        startInitializer()

        // When the connection authenticates and holds past the settle delay
        connected.value = true
        runCurrent()
        advanceTimeBy(2_001)

        // Then it watches beside the sweep
        verify(retryFailedMessagesUseCase).invoke()
        assertEquals(1, started)
        assertFalse(stopped)

        // And it goes with the connection (`docs/protocols/attachments.md`, "Lifetimes")
        connected.value = false
        runCurrent()
        assertTrue("The watcher outlived its connection", stopped)
    }

    @Test
    fun `should keep retrying accepts for as long as the connection holds`() = runTest {
        // Given an accept outbox that waits for unconfirmed accepts until it is cancelled
        var cancelled = false
        resumeUnconfirmedInviteAcceptsUseCase.stub {
            onBlocking { resumeUntilCancelled() } doSuspendableAnswer {
                try {
                    awaitCancellation()
                } finally {
                    cancelled = true
                }
            }
        }
        startInitializer()

        // When the connection authenticates and then holds for a long time
        connected.value = true
        runCurrent()
        advanceTimeBy(60 * 60 * 1_000L)

        // Then the outbox is still running: an accept that goes unconfirmed on this socket is not
        // left for a reconnect that may be hours away
        verify(resumeUnconfirmedInviteAcceptsUseCase).resumeUntilCancelled()
        assertFalse("The accept outbox stopped while the connection held", cancelled)
    }

    @Test
    fun `should resume unconfirmed invite accepts on every authenticated connect`() = runTest {
        // Given a connection that authenticates, holds, drops and authenticates again
        startInitializer()
        connected.value = true
        runCurrent()
        advanceTimeBy(2_001)
        connected.value = false
        runCurrent()

        // When
        connected.value = true
        runCurrent()
        advanceTimeBy(2_001)

        // Then an accept left unconfirmed by the drop gets another go on the new connection
        verify(resumeUnconfirmedInviteAcceptsUseCase, times(2)).resumeUntilCancelled()
    }

    @Test
    fun `should replay neither outbox while the connection is not authenticated`() = runTest {
        // Given
        startInitializer()

        // When a long time passes on a connection that never authenticates
        advanceTimeBy(10_000)

        // Then
        verify(resumeUnconfirmedInviteAcceptsUseCase, never()).resumeUntilCancelled()
        verify(retryPendingGroupFramesUseCase, never()).invoke()
        verify(retryFailedMessagesUseCase, never()).invoke()
    }

    @Test
    fun `should replay neither outbox when the connection falls inside the settle delay`() = runTest {
        // Given a connection that authenticates
        startInitializer()
        connected.value = true
        runCurrent()

        // When it drops again before the settle delay is over
        advanceTimeBy(1_000)
        connected.value = false
        runCurrent()
        advanceTimeBy(5_000)

        // Then no replay starts against a socket that is already gone
        verify(retryPendingGroupFramesUseCase, never()).invoke()
        verify(retryFailedMessagesUseCase, never()).invoke()
    }

    @Test
    fun `should cancel an in-flight message replay when the connection drops`() = runTest {
        // Given a message replay still running when the connection goes away
        var interrupted = false
        retryFailedMessagesUseCase.stub {
            onBlocking { invoke() } doSuspendableAnswer {
                try {
                    awaitCancellation()
                } finally {
                    interrupted = true
                }
            }
        }
        startInitializer()
        connected.value = true
        runCurrent()
        advanceTimeBy(2_001)

        // When the connection drops mid-replay
        connected.value = false
        runCurrent()

        // Then collectLatest cancels the replay, which is how a drop reaches the sweep's budget
        assertTrue("The in-flight replay was cancelled", interrupted)
    }

    private fun TestScope.startInitializer(): WebSocketInitializer {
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
            retryFailedMessagesUseCase = dagger.Lazy { retryFailedMessagesUseCase },
            retryPendingGroupFramesUseCase = dagger.Lazy { retryPendingGroupFramesUseCase },
            flushControlOutboxUseCase = dagger.Lazy { flushControlOutboxUseCase },
            resumeUnconfirmedInviteAcceptsUseCase = dagger.Lazy { resumeUnconfirmedInviteAcceptsUseCase },
            whistleLinks = dagger.Lazy { mock<WhistleSession>() },
            readvertiseReceiveDidsUseCase = dagger.Lazy { readvertiseReceiveDidsUseCase },
            ratchetSessions = dagger.Lazy { mock<com.nyx.nyxchat.domain.ratchet.RatchetSessions>() },
            syncPushRegistrationUseCase = dagger.Lazy { mock<SyncPushRegistrationUseCase>() },
            paySession = dagger.Lazy { com.nyx.nyxchat.domain.pay.PaySession { } },
            freeMonth = dagger.Lazy { com.nyx.nyxchat.domain.pay.FreeMonth.None },
            notificationPermissionPrompter = NotificationPermissionRequester(),
            coroutineScope = scope,
        )
        // Let the collectors subscribe and see the initial state
        runCurrent()
        return initializer
    }
}
