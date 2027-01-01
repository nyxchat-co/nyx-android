package com.nyx.nyxchat.data.call

import com.nyx.nyxchat.TestNyxChatApplication
import com.nyx.nyxchat.data.tor.FakeKeyValueStore
import com.nyx.nyxchat.data.tor.MediatorRouteStore
import com.nyx.nyxchat.domain.auth.AuthenticationStateManager
import com.nyx.nyxchat.domain.call.BOB
import com.nyx.nyxchat.domain.call.CallConstants
import com.nyx.nyxchat.domain.call.CallEvent
import com.nyx.nyxchat.domain.call.CallHandledSync
import com.nyx.nyxchat.domain.call.CallIds
import com.nyx.nyxchat.domain.call.CallQuality
import com.nyx.nyxchat.domain.call.FakeCallEnvironment
import com.nyx.nyxchat.domain.call.model.CallId
import com.nyx.nyxchat.domain.call.model.CallPeer
import com.nyx.nyxchat.domain.call.offer
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.doSuspendableAnswer
import org.mockito.kotlin.mock
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The word of a declined call, as the runtime sends it for the call machine. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class)
class CallRuntimeHandledTest {

    @Test
    fun `a decline is told, and the session is held for the word while the device is free, for so long at most`() = runTest {
        val told = mutableListOf<CallId>()
        val handled = object : CallHandledSync by CallHandledSync.None {
            override suspend fun declined(peer: CallPeer, callId: CallId, ageMs: Long) {
                told += callId
                awaitCancellation()
            }
        }
        val engagement = CallEngagement()
        val calls = CallRuntime(
            environment = FakeCallEnvironment(),
            clock = { testScheduler.currentTime },
            seen = mock(),
            engine = {
                mock<CallMediaEngine> {
                    on { accept(any()) } doReturn false
                    on { quality } doReturn MutableStateFlow(CallQuality.GOOD)
                }
            },
            sender = mock { onBlocking { send(any(), any(), any()) } doSuspendableAnswer { awaitCancellation() } },
            ice = mock(),
            log = mock { onBlocking { failInterrupted() } doReturn emptyList() },
            peers = mock(),
            surface = { mock() },
            engagement = engagement,
            auth = {
                mock<AuthenticationStateManager> {
                    on { isLocked } doReturn MutableStateFlow(false)
                    on { isAuthenticated } doReturn MutableStateFlow(true)
                }
            },
            control = mock { on { connection } doReturn MutableStateFlow(null) },
            routeStore = MediatorRouteStore(FakeKeyValueStore()),
            torWarmup = mock(),
            navia = mock(),
            mailboxes = { mock() },
            system = {
                mock<CallSystem> {
                    on { audio } doReturn emptyFlow()
                    on { systemMuted } doReturn emptyFlow()
                }
            },
            videoPictures = { mock() },
            deviceSignals = mock(),
            announcer = { mock() },
            handled = { handled },
            scope = backgroundScope,
        )
        calls.onSignal(BOB, offer(CallIds.MID_ID), 0)

        calls.handle(CallEvent.Decline)
        runCurrent()

        assertEquals(listOf(CallIds.MID_ID), told)
        assertTrue(engagement.holdsSession.value)
        assertFalse(engagement.isCallEngaged.value)
        assertFalse(engagement.oneToOneEngaged)

        advanceTimeBy(CallConstants.WORD_HOLD_MAX_MS + 1)

        assertFalse(engagement.holdsSession.value)
    }
}
