package com.nyx.nyxchat.data.call

import com.nyx.nyxchat.TestNyxChatApplication
import com.nyx.nyxchat.data.tor.FakeKeyValueStore
import com.nyx.nyxchat.data.tor.MediatorRouteStore
import com.nyx.nyxchat.domain.auth.AuthenticationStateManager
import com.nyx.nyxchat.domain.call.BOB
import com.nyx.nyxchat.domain.call.CAROL
import com.nyx.nyxchat.domain.call.CallEvent
import com.nyx.nyxchat.domain.call.CallIds
import com.nyx.nyxchat.domain.call.CallQuality
import com.nyx.nyxchat.domain.call.CallRoute
import com.nyx.nyxchat.domain.call.FakeCallEnvironment
import com.nyx.nyxchat.domain.call.model.CallMedia
import com.nyx.nyxchat.domain.call.model.CallPhase
import com.nyx.nyxchat.domain.call.offer
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.doSuspendableAnswer
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** What the microphone switch keeps: through a write of the other controls, and from one call to the next. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class)
class NextCallMicrophoneTest {

    @Test
    fun `a mute tapped while a route change is being written survives it`() = runTest {
        // Given routes that are read while the new controls are built, which is when the tap comes
        val audio = MutableStateFlow(CallAudio())
        val calls = runtime(engine(), this, audio)
        runCurrent()

        // When
        audio.value = mock {
            on { routes } doAnswer {
                calls.setMuted(true)
                setOf(CallRoute.SPEAKER)
            }
        }
        runCurrent()

        // Then
        assertEquals(true, calls.controls.value.muted)
        assertEquals(setOf(CallRoute.SPEAKER), calls.controls.value.routes)
    }

    @Test
    fun `a second caller's call starts unmuted, answered from the strip or rung after the first, and glare keeps the mute`() {
        val answer = CallEvent.EndAndAnswerWaiting(CallIds.OTHER_ID, warned = false)
        for ((event, phase) in listOf(answer to CallPhase.ACCEPTING, CallEvent.HangUp to CallPhase.RINGING)) {
            runTest {
                // Given a muted call and a second caller
                val engine = engine()
                val calls = runtime(engine, this)
                calls.onSignal(BOB, offer(CallIds.MID_ID), 0)
                calls.handle(CallEvent.Accept(CallMedia.AUDIO))
                calls.onSignal(CAROL, offer(CallIds.OTHER_ID), 0)
                calls.setMuted(true)
                runCurrent()
                verify(engine, never()).resetMicrophone()

                // When
                calls.handle(event)
                runCurrent()

                // Then
                assertEquals(phase, calls.state.value.phase)
                assertEquals(CallIds.OTHER_ID, calls.state.value.call?.callId)
                assertEquals("$event", false, calls.controls.value.muted)
                verify(engine).resetMicrophone()
            }
        }
        runTest {
            // Given our own call, muted while it rings there
            val engine = engine()
            val calls = runtime(engine, this)
            calls.handle(CallEvent.StartCall(BOB, CallMedia.AUDIO))
            calls.setMuted(true)
            runCurrent()

            // When their call to us wins
            calls.onSignal(BOB, offer(CallIds.id("00000000-0000-4000-8000-000000000001")), 0)
            runCurrent()

            // Then
            assertEquals(CallPhase.ACCEPTING, calls.state.value.phase)
            assertEquals(true, calls.controls.value.muted)
            verify(engine, never()).resetMicrophone()
        }
    }

    private fun engine(): CallMediaEngine = mock {
        on { accept(any()) } doReturn false
        on { quality } doReturn MutableStateFlow(CallQuality.GOOD)
    }

    private fun runtime(engine: CallMediaEngine, test: TestScope, routes: Flow<CallAudio> = emptyFlow()) = CallRuntime(
        environment = FakeCallEnvironment(),
        clock = { test.testScheduler.currentTime },
        seen = mock(),
        engine = { engine },
        sender = mock { onBlocking { send(any(), any()) } doSuspendableAnswer { awaitCancellation() } },
        ice = mock { onBlocking { request(any()) } doSuspendableAnswer { awaitCancellation() } },
        log = mock { onBlocking { failInterrupted() } doReturn emptyList() },
        peers = mock(),
        surface = { mock() },
        engagement = CallEngagement(),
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
                on { audio } doReturn routes
                on { systemMuted } doReturn emptyFlow()
            }
        },
        videoPictures = { mock() },
        deviceSignals = mock(),
        announcer = { mock() },
        dismisser = com.nyx.nyxchat.domain.call.RingDismisser.None,
        scope = test.backgroundScope,
    )
}
