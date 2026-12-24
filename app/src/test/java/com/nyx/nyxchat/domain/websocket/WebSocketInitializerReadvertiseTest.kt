package com.nyx.nyxchat.domain.websocket

import android.util.Log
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
import com.nyx.nyxchat.domain.repository.WebSocketRepository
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
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.doSuspendableAnswer
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog

/**
 * Pins how [WebSocketInitializer] drives [ReadvertiseReceiveDidsUseCase]: its passes for one
 * connection ([ReadvertiseReceiveDidsUseCase.readvertiseUntilCancelled]) start 500 ms after each
 * authenticated connect and are abandoned when the connection flaps, and a failure is logged and
 * swallowed so the next connect still starts them.
 *
 * The initializer's scope runs on the test scheduler, so the settle delay is virtual time. The
 * user stays logged out, so the connect path stays idle and only `isConnected` drives the pass.
 * Robolectric records the log lines, which is how the backstop's log is asserted.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class WebSocketInitializerReadvertiseTest {

    private val authStateManager: AuthenticationStateManager = mock()
    private val webSocketRepository: WebSocketRepository = mock()
    private val readvertiseReceiveDidsUseCase: ReadvertiseReceiveDidsUseCase = mock()
    private val connected = MutableStateFlow(false)

    private val scopes = mutableListOf<CoroutineScope>()

    @Before
    fun setUp() = runTest {
        whenever(authStateManager.isSetupCompleted).thenReturn(MutableStateFlow(false))
        whenever(authStateManager.isAuthenticated).thenReturn(MutableStateFlow(false))
        whenever(authStateManager.chatsReopened).thenReturn(MutableSharedFlow())
        whenever(webSocketRepository.isConnected).thenReturn(connected)
        whenever(readvertiseReceiveDidsUseCase.readvertiseUntilCancelled()).thenReturn(Unit)
    }

    @After
    fun tearDown() {
        scopes.forEach { it.cancel() }
    }

    @Test
    fun `should re-advertise once the connection has held for 500 ms`() = runTest {
        // Given
        startInitializer()

        // When the connection authenticates
        connected.value = true
        runCurrent()

        // Then nothing runs before the settle delay, and exactly one pass runs after it
        advanceTimeBy(499)
        verify(readvertiseReceiveDidsUseCase, never()).readvertiseUntilCancelled()
        advanceTimeBy(2)
        verify(readvertiseReceiveDidsUseCase, times(1)).readvertiseUntilCancelled()
    }

    @Test
    fun `should not re-advertise while the connection is not authenticated`() = runTest {
        // Given
        startInitializer()

        // When a long time passes on a connection that never authenticates
        advanceTimeBy(10_000)

        // Then
        verify(readvertiseReceiveDidsUseCase, never()).readvertiseUntilCancelled()
    }

    @Test
    fun `should drop a pending re-advertise when the connection falls before the settle delay`() = runTest {
        // Given a connection that authenticates
        startInitializer()
        connected.value = true
        runCurrent()

        // When it drops again inside the settle window
        advanceTimeBy(300)
        connected.value = false
        runCurrent()
        advanceTimeBy(1_000)

        // Then no pass starts against a socket that is already gone
        verify(readvertiseReceiveDidsUseCase, never()).readvertiseUntilCancelled()
    }

    @Test
    fun `should cancel an in-flight pass when the connection flaps`() = runTest {
        // Given a pass that is still waiting on the mediator
        var cancelledPasses = 0
        whenever(readvertiseReceiveDidsUseCase.readvertiseUntilCancelled()).doSuspendableAnswer {
            try {
                awaitCancellation()
            } catch (e: CancellationException) {
                cancelledPasses++
                throw e
            }
        }
        startInitializer()
        connected.value = true
        runCurrent()
        advanceTimeBy(501)
        verify(readvertiseReceiveDidsUseCase, times(1)).readvertiseUntilCancelled()

        // When the connection drops
        connected.value = false
        runCurrent()

        // Then the pass is abandoned rather than left waiting on a dead socket
        assertEquals(1, cancelledPasses)

        // And the next connect runs a fresh one
        connected.value = true
        runCurrent()
        advanceTimeBy(501)
        verify(readvertiseReceiveDidsUseCase, times(2)).readvertiseUntilCancelled()
    }

    @Test
    fun `should run a fresh pass on every reconnect`() = runTest {
        // Given
        startInitializer()

        // When the connection comes up, drops and comes up again
        connected.value = true
        runCurrent()
        advanceTimeBy(501)
        connected.value = false
        runCurrent()
        connected.value = true
        runCurrent()
        advanceTimeBy(501)

        // Then
        verify(readvertiseReceiveDidsUseCase, times(2)).readvertiseUntilCancelled()
    }

    @Test
    fun `should log and swallow a pass that throws and keep observing`() = runTest {
        // Given a pass that throws
        whenever(readvertiseReceiveDidsUseCase.readvertiseUntilCancelled()).thenThrow(IllegalStateException("store unavailable"))
        startInitializer()

        // When the connection authenticates
        connected.value = true
        runCurrent()
        advanceTimeBy(501)

        // Then the failure is logged by type only, with no throwable attached
        val errors = ShadowLog.getLogsForTag(TAG).filter { it.type == Log.ERROR }
        assertTrue(
            "Expected the backstop to log the failed pass, got $errors",
            errors.any { it.msg == "Could not re-advertise receive DIDs: IllegalStateException" && it.throwable == null },
        )

        // And the observer survives it: the next connect runs another pass
        connected.value = false
        runCurrent()
        connected.value = true
        runCurrent()
        advanceTimeBy(501)
        verify(readvertiseReceiveDidsUseCase, times(2)).readvertiseUntilCancelled()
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
            retryFailedMessagesUseCase = dagger.Lazy { mock<RetryFailedMessagesUseCase>() },
            retryPendingGroupFramesUseCase = dagger.Lazy { mock<RetryPendingGroupFramesUseCase>() },
            flushControlOutboxUseCase = dagger.Lazy { mock<FlushControlOutboxUseCase>() },
            resumeUnconfirmedInviteAcceptsUseCase = dagger.Lazy { mock<ResumeUnconfirmedInviteAcceptsUseCase>() },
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

    private companion object {
        const val TAG = "WebSocketInitializer"
    }
}
