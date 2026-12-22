package com.nyx.nyxchat.data.call

import com.nyx.nyxchat.data.call.MediaFixtures.PEER_RELAY
import com.nyx.nyxchat.data.call.MediaFixtures.description
import com.nyx.nyxchat.domain.call.BOB
import com.nyx.nyxchat.domain.call.CallEffect
import com.nyx.nyxchat.domain.call.CallEvent
import com.nyx.nyxchat.domain.call.CallEventSink
import com.nyx.nyxchat.domain.call.CallHarness
import com.nyx.nyxchat.domain.call.CallIds
import com.nyx.nyxchat.domain.call.grant
import com.nyx.nyxchat.domain.call.model.CallEndReason
import com.nyx.nyxchat.domain.call.model.CallFailure
import com.nyx.nyxchat.domain.call.model.CallId
import com.nyx.nyxchat.domain.call.model.CallMedia
import com.nyx.nyxchat.domain.call.model.CallPhase
import com.nyx.nyxchat.domain.call.model.CallSignal
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The microphone records only on a connected call, and no ending leaves it open: a real `CallManager` drives a real
 * [CallMediaEngine] over [FakePeerLink], whose microphone records while its attached track is unmuted and keeps recording
 * after a close unless it was muted first, as the device's audio engine does.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class CallCaptureReleaseTest {

    private enum class Stage(val outgoing: Boolean) {
        AWAITING_GRANT(true),
        MAKING_OFFER(true),
        OFFER_STUCK(true),
        OFFERED(true),
        CALLER_CONNECTING(true),
        RINGING(false),
        ACCEPTED_AWAITING_GRANT(false),
        ANSWERING(false),
        ANSWER_SENT(false),
        CALLEE_CONNECTING(false),
        ACTIVE(true),
    }

    private enum class Ending { HANG_UP, TIMEOUT, PEER_ENDS, RELAY_FAILS, GRANT_REFUSED, SESSION_CLOSED }

    private val endings: Map<Stage, List<Ending>> = mapOf(
        Stage.AWAITING_GRANT to listOf(Ending.HANG_UP, Ending.TIMEOUT, Ending.GRANT_REFUSED, Ending.SESSION_CLOSED),
        Stage.MAKING_OFFER to listOf(Ending.HANG_UP, Ending.TIMEOUT, Ending.SESSION_CLOSED),
        Stage.OFFER_STUCK to listOf(Ending.HANG_UP, Ending.TIMEOUT, Ending.SESSION_CLOSED),
        Stage.OFFERED to listOf(Ending.HANG_UP, Ending.TIMEOUT, Ending.PEER_ENDS, Ending.RELAY_FAILS, Ending.SESSION_CLOSED),
        Stage.CALLER_CONNECTING to listOf(Ending.HANG_UP, Ending.TIMEOUT, Ending.PEER_ENDS, Ending.SESSION_CLOSED),
        Stage.RINGING to listOf(Ending.HANG_UP, Ending.TIMEOUT, Ending.PEER_ENDS),
        Stage.ACCEPTED_AWAITING_GRANT to listOf(Ending.HANG_UP, Ending.TIMEOUT, Ending.PEER_ENDS, Ending.GRANT_REFUSED, Ending.SESSION_CLOSED),
        Stage.ANSWERING to listOf(Ending.HANG_UP, Ending.TIMEOUT, Ending.PEER_ENDS, Ending.SESSION_CLOSED),
        Stage.ANSWER_SENT to listOf(Ending.HANG_UP, Ending.TIMEOUT, Ending.PEER_ENDS, Ending.RELAY_FAILS, Ending.SESSION_CLOSED),
        Stage.CALLEE_CONNECTING to listOf(Ending.HANG_UP, Ending.TIMEOUT, Ending.PEER_ENDS, Ending.SESSION_CLOSED),
        Stage.ACTIVE to listOf(Ending.HANG_UP, Ending.PEER_ENDS, Ending.SESSION_CLOSED),
    )

    @Test
    fun `should record only once connected and leave no microphone recording and no link open after every ending`() {
        val failures = mutableListOf<String>()
        // The desktop's native link attaches the microphone unmuted, Android's muted: the engine holds both muted until connected
        for (attachesUnmuted in listOf(false, true)) {
            for ((stage, stageEndings) in endings) {
                for (ending in stageEndings) {
                    runTest {
                        val device = Device(this)
                        device.factory.attachesUnmuted = attachesUnmuted
                        val case = "${if (attachesUnmuted) "unmuted" else "muted"} attach, $stage"
                        try {
                            device.reach(stage)
                            val recordingBefore = device.factory.links.any { it.capturing }
                            if (recordingBefore != (stage == Stage.ACTIVE)) failures += "$case: recording $recordingBefore before the end"
                            device.end(stage, ending)
                            val phase = device.harness.state.phase
                            val open = device.factory.links.count { it.closed == 0 }
                            val recording = device.factory.links.count { it.capturing }
                            if (phase != CallPhase.ENDED && phase != CallPhase.IDLE) failures += "$case/$ending: still $phase"
                            if (open > 0) failures += "$case/$ending: $open link(s) open"
                            if (recording > 0) failures += "$case/$ending: the microphone is still recording"
                        } finally {
                            device.engine.shutdown()
                        }
                    }
                }
            }
        }
        assertEquals("", failures.joinToString("\n"))
    }

    @Test
    fun `should follow a mute or a hold made before the call connects, and never record while it is not connected`() {
        // stage reached, what happens before the link connects, recording once connected
        val cases = listOf<Triple<String, suspend Device.() -> Unit, Boolean>>(
            Triple("muted while offered", {
                reach(Stage.OFFERED)
                microphone(false)
                harness.receive(CallSignal.Answer(callId, 1, 1, CallMedia.AUDIO, peerDescription()))
                pump()
            }, false),
            Triple("held while connecting", {
                reach(Stage.CALLER_CONNECTING)
                microphone(false)
            }, false),
            Triple("unmuted while disconnected", {
                reach(Stage.ACTIVE)
                microphone(false)
                link(LinkState.DISCONNECTED)
                microphone(true)
                check(!factory.last.capturing) { "recording while disconnected" }
            }, true),
        )
        for ((name, before, recordingOnceConnected) in cases) {
            runTest {
                val device = Device(this)
                try {
                    device.before()
                    assertEquals("$name: before connected", false, device.factory.last.capturing)
                    device.link(LinkState.CONNECTED)
                    assertEquals("$name: once connected", recordingOnceConnected, device.factory.last.capturing)
                } finally {
                    device.engine.shutdown()
                }
            }
        }
    }

    @Test
    fun `should start the next call unmuted after a muted one ended, without unmuting the link on its way down`() = runTest {
        val device = Device(this)
        try {
            // Given - a muted call
            device.reach(Stage.ACTIVE)
            device.microphone(false)
            val first = device.factory.last

            // When - the call ends and the reset reaches the engine ahead of the close, then a new call connects
            device.engine.resetMicrophone()
            device.pump()
            device.end(Stage.ACTIVE, Ending.HANG_UP)
            device.sent.clear()
            device.reach(Stage.ACTIVE)

            // Then
            assertEquals(listOf("mic(false)", "mic(false)"), first.calls.filter { it.startsWith("mic(") }.takeLast(2))
            assertEquals(true, device.factory.last.capturing)
        } finally {
            device.engine.shutdown()
        }
    }

    private class Device(val scope: TestScope) {
        val harness = CallHarness(scope, ids = listOf(CallIds.MID_ID, CallIds.OTHER_ID))
        val factory = FakePeerLinkFactory()
        val engine = CallMediaEngine(factory, { CallEventSink { harness.handle(it) } }, StandardTestDispatcher(scope.testScheduler))
        val sent = mutableListOf<CallSignal>()
        var grants = true
        var acks = true
        private var heldGrant: Long? = null
        val callId: CallId get() = sent.firstOrNull()?.callId ?: requireNotNull(harness.state.call).callId

        suspend fun reach(stage: Stage) {
            when (stage) {
                Stage.AWAITING_GRANT -> {
                    grants = false
                    call()
                }
                Stage.MAKING_OFFER -> call()
                Stage.OFFER_STUCK -> {
                    factory.prepare = { it.hang += "setLocal" }
                    call()
                }
                Stage.OFFERED -> {
                    call()
                    pump(GATE_MS)
                }
                Stage.CALLER_CONNECTING -> {
                    call()
                    pump(GATE_MS)
                    harness.receive(CallSignal.Answer(callId, 1, 1, CallMedia.AUDIO, peerDescription()))
                    pump()
                }
                Stage.RINGING -> ring()
                Stage.ACCEPTED_AWAITING_GRANT -> {
                    grants = false
                    ring()
                    accept()
                }
                Stage.ANSWERING -> {
                    ring()
                    accept()
                }
                Stage.ANSWER_SENT -> {
                    acks = false
                    ring()
                    accept()
                    pump(GATE_MS)
                }
                Stage.CALLEE_CONNECTING -> {
                    ring()
                    accept()
                    pump(GATE_MS)
                }
                Stage.ACTIVE -> {
                    reach(Stage.CALLER_CONNECTING)
                    factory.last.events.onConnection(LinkState.CONNECTED)
                    pump()
                    check(harness.state.phase == CallPhase.ACTIVE)
                }
            }
        }

        suspend fun end(stage: Stage, ending: Ending) {
            when (ending) {
                Ending.HANG_UP -> harness.handle(CallEvent.HangUp)
                Ending.TIMEOUT -> Unit
                Ending.PEER_ENDS -> harness.receive(CallSignal.End(callId, PEER_END_SEQ, peerEndReason(stage)))
                Ending.RELAY_FAILS -> {
                    val description = sent.last { it is CallSignal.Offer || it is CallSignal.Answer }
                    harness.handle(CallEvent.RelayFailed(callId, description.seq, CallFailure.REFUSED, mayHaveBeenQueued = true))
                }
                Ending.GRANT_REFUSED -> harness.handle(CallEvent.IceServersRefused(requireNotNull(heldGrant), CallFailure.UNAVAILABLE))
                Ending.SESSION_CLOSED -> harness.handle(CallEvent.SessionClosed)
            }
            // A link call that hangs holds the engine until its timeout fails it
            pump(if (ending == Ending.TIMEOUT) LONGEST_DEADLINE_MS else CallMediaEngine.LINK_CALL_TIMEOUT_MS + GATE_MS)
        }

        private suspend fun call() {
            check(harness.handle(CallEvent.StartCall(BOB, CallMedia.AUDIO)))
            pump()
        }

        private suspend fun ring() {
            check(harness.receive(CallSignal.Offer(CallIds.MID_ID, 1, CallMedia.AUDIO, peerDescription())))
            pump()
        }

        private suspend fun accept() {
            check(harness.handle(CallEvent.Accept(CallMedia.AUDIO)))
            pump()
        }

        /** Carries out the manager's effects, the media ones on the engine, and lets [ms] of virtual time pass in small steps. */
        suspend fun pump(ms: Long = 0) {
            route()
            var left = ms
            while (left > 0) {
                val step = minOf(STEP_MS, left)
                scope.advanceTimeBy(step)
                scope.runCurrent()
                route()
                left -= step
            }
        }

        private suspend fun route() {
            scope.runCurrent()
            while (true) {
                val effects = harness.take()
                if (effects.isEmpty()) return
                for (effect in effects) {
                    when (effect) {
                        is CallEffect.RequestIceServers -> if (grants) harness.handle(CallEvent.IceServersGranted(effect.token, grant())) else heldGrant = effect.token
                        is CallEffect.CheckPack -> harness.handle(CallEvent.PackChecked(effect.token, packed = true))
                        is CallEffect.SendSignal -> {
                            sent += effect.signal
                            if (acks) harness.handle(CallEvent.RelayAcked(effect.signal.callId, effect.signal.seq))
                            harness.handle(CallEvent.EffectFinished())
                        }
                        is CallEffect.ReleaseIceServers, is CallEffect.LogCall, is CallEffect.DropCallLog -> harness.handle(CallEvent.EffectFinished())
                        else -> engine.accept(effect)
                    }
                }
                scope.runCurrent()
            }
        }

        private fun peerEndReason(stage: Stage): CallEndReason = when {
            stage == Stage.ACTIVE -> CallEndReason.HANGUP
            stage.outgoing -> CallEndReason.DECLINED
            else -> CallEndReason.CANCELLED
        }

        /** The user's mute, or a hold, as `CallRuntime` hands it to the engine. */
        suspend fun microphone(enabled: Boolean) {
            engine.setMicrophoneEnabled(enabled)
            pump()
        }

        suspend fun link(state: LinkState) {
            factory.last.events.onConnection(state)
            pump()
        }

        fun peerDescription(): String = description(candidates = listOf(PEER_RELAY), audioConnection = "104.31.0.9")
    }

    private companion object {
        const val STEP_MS = 250L
        const val GATE_MS = 2_000L

        /** Past every pre-connect deadline: the 60 s ring and the accepting window after it. */
        const val LONGEST_DEADLINE_MS = 180_000L
        const val PEER_END_SEQ = 50L
    }
}
