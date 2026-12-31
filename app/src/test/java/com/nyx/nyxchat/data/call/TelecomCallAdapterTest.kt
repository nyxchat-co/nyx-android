package com.nyx.nyxchat.data.call

import android.media.AudioManager
import android.telecom.DisconnectCause
import androidx.core.telecom.CallAttributesCompat
import androidx.core.telecom.CallControlScope
import androidx.core.telecom.CallsManager
import com.nyx.nyxchat.TestNyxChatApplication
import com.nyx.nyxchat.domain.call.CallEvent
import com.nyx.nyxchat.domain.call.CallIds
import com.nyx.nyxchat.domain.call.model.CallDirection
import com.nyx.nyxchat.domain.call.model.CallId
import com.nyx.nyxchat.domain.call.model.CallPhase
import com.nyx.nyxchat.domain.call.model.CallPresentation
import com.nyx.nyxchat.domain.call.model.CallState
import com.nyx.nyxchat.domain.call.model.CallView
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito
import org.mockito.kotlin.any
import org.mockito.kotlin.clearInvocations
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.doSuspendableAnswer
import org.mockito.kotlin.mock
import org.mockito.kotlin.verifyBlocking
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSystemClock
import java.time.Duration
import kotlin.coroutines.EmptyCoroutineContext

/** What the adapter asks of Telecom, and what it does when Telecom ends a call for a cellular one. */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class)
class TelecomCallAdapterTest {

    private class Added(val attributes: CallAttributesCompat, val onDisconnect: suspend (DisconnectCause) -> Unit)

    private val added = mutableListOf<Added>()

    /** Every call added and disconnected, in order. */
    private val order = mutableListOf<String>()

    private val telecom = Mockito.mockConstruction(CallsManager::class.java) { manager, _ ->
        whenever(manager.getAvailableStartingCallEndpoints()).thenReturn(flowOf(emptyList()))
        runBlocking {
            doSuspendableAnswer { call ->
                val number = added.size + 1
                added += Added(call.getArgument(0), call.getArgument(2))
                order += "add $number"
                val control: CallControlScope = mock {
                    on { currentCallEndpoint } doReturn emptyFlow()
                    on { availableEndpoints } doReturn emptyFlow()
                    on { isMuted } doReturn emptyFlow()
                    on { coroutineContext } doReturn EmptyCoroutineContext
                    onBlocking { disconnect(any()) }.then { order += "disconnect $number" }
                }
                call.getArgument<CallControlScope.() -> Unit>(5)(control)
                awaitCancellation()
            }.whenever(manager).addCall(any(), any(), any(), any(), any(), any())
        }
    }

    private val runtime: CallRuntime = mock()
    private val adapter = TelecomCallAdapter(RuntimeEnvironment.getApplication(), { runtime }, { mock() })

    @After
    fun tearDown() = telecom.close()

    private fun ringing(callId: CallId) = CallState(CallPhase.RINGING, call = CallView(callId, CallDirection.INCOMING, CallPresentation.NAMED, null, null, null, null, null, false))

    @Test
    fun `a call Telecom ends for another one hangs up, one-to-one or group`() {
        // Given
        var groupHungUp = false
        adapter.follow(ringing(CallIds.LOW_ID))
        adapter.followGroup("group-call", video = false, GroupCallHooks(hangUp = { groupHungUp = true }, held = {}))

        // Then - Telecom may not hold either, so an answered cellular call ends it
        assertEquals(listOf(0, 0), added.map { it.attributes.callCapabilities })

        // When
        runBlocking { added.first().onDisconnect(DisconnectCause(DisconnectCause.REMOTE)) }

        // Then
        verifyBlocking(runtime) { handle(CallEvent.SystemEnded) }
        assertEquals(false, groupHungUp)

        // When
        runBlocking { added.last().onDisconnect(DisconnectCause(DisconnectCause.REMOTE)) }

        // Then
        assertEquals(true, groupHungUp)

        // When the person refuses it, on a car or a headset
        adapter.follow(ringing(CallIds.MID_ID))
        ShadowSystemClock.advanceBy(Duration.ofSeconds(3))
        runBlocking { added.last().onDisconnect(DisconnectCause(DisconnectCause.REJECTED)) }

        // Then
        verifyBlocking(runtime) { handle(CallEvent.HangUp) }
    }

    @Test
    fun `a refusal is the person's only two seconds into the ring and with no other call on the phone`() {
        data class Case(val name: String, val afterMs: Long, val mode: Int, val persons: Boolean)
        val audio = RuntimeEnvironment.getApplication().getSystemService(AudioManager::class.java)
        val cases = listOf(
            Case("at once, as Telecom refuses a call by itself", 0, AudioManager.MODE_RINGTONE, false),
            Case("just under two seconds", 1_999, AudioManager.MODE_RINGTONE, false),
            Case("while the ring of this app is what rings", 2_000, AudioManager.MODE_RINGTONE, true),
            Case("with the phone quiet again", 2_000, AudioManager.MODE_NORMAL, true),
            Case("during a phone call", 5_000, AudioManager.MODE_IN_CALL, false),
            Case("during another app's call", 5_000, AudioManager.MODE_IN_COMMUNICATION, false),
            Case("while a call is screened", 5_000, AudioManager.MODE_CALL_SCREENING, false),
        )
        for (case in cases) {
            // Given
            clearInvocations(runtime)
            adapter.end()
            audio.mode = AudioManager.MODE_NORMAL
            adapter.follow(ringing(CallIds.LOW_ID))
            ShadowSystemClock.advanceBy(Duration.ofMillis(case.afterMs))
            audio.mode = case.mode

            // When
            runBlocking { added.last().onDisconnect(DisconnectCause(DisconnectCause.REJECTED)) }

            // Then
            verifyBlocking(runtime) { handle(if (case.persons) CallEvent.HangUp else CallEvent.SystemEnded) }
        }
    }

    @Test
    fun `a call that takes the place of another is added once that one left Telecom`() {
        adapter.follow(ringing(CallIds.LOW_ID))

        adapter.follow(ringing(CallIds.HIGH_ID))

        assertEquals(listOf("add 1", "disconnect 1", "add 2"), order)
    }
}
