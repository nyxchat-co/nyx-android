package com.nyx.nyxchat.data.call

import com.nyx.nyxchat.domain.call.CallEffect
import com.nyx.nyxchat.domain.call.CallEvent
import com.nyx.nyxchat.domain.call.CallEventSink
import com.nyx.nyxchat.domain.call.CallHarness
import com.nyx.nyxchat.domain.call.CallIds
import com.nyx.nyxchat.domain.call.SdpUfrag
import com.nyx.nyxchat.domain.call.grant
import com.nyx.nyxchat.domain.call.model.CallMedia
import com.nyx.nyxchat.domain.call.model.CallPeer
import com.nyx.nyxchat.domain.call.model.CallPhase
import com.nyx.nyxchat.domain.call.model.CallSignal
import com.nyx.nyxchat.domain.call.model.IceCandidate
import com.nyx.nyxchat.domain.call.model.RenegotiationReason
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Two devices, each a real `CallManager` driving a [CallMediaEngine] over a fake link, calling
 * each other through a simulated relay. The two links connect once each holds the other's
 * current description, and report a new selected pair when an ICE restart moves both.
 *
 * The unit-level form of `docs/protocols/calls.md`: no description or `ice` batch that crosses the wire
 * holds anything but blanked relay candidates, and every description passes [OutboundSdpCheck].
 */
@OptIn(ExperimentalCoroutinesApi::class)
class CallMediaLoopTest {

    private val aSeesB = CallPeer("conv-a-b", ourDid = "did:peer:2.a", peerDid = "did:peer:2.b")
    private val bSeesA = CallPeer("conv-b-a", ourDid = "did:peer:2.b", peerDid = "did:peer:2.a")

    @Test
    fun `should reach ACTIVE on both devices with only relay candidates on the wire`() = loopTest {
        callUntilActive()

        assertEquals(CallPhase.ACTIVE, a.harness.state.phase)
        assertEquals(CallPhase.ACTIVE, b.harness.state.phase)
        assertWireIsRelayOnly()
        assertTrue("A sent no ice batch", wire.any { it.from == a && it.signal is CallSignal.Ice })
        assertEquals(1, a.log.count { it is CallEffect.VerifyRelayOnly })
        assertEquals(1, b.log.count { it is CallEffect.VerifyRelayOnly })
        assertEquals(listOf(0, 0), listOf(a.engine.strippedLocalNonRelay, b.engine.strippedLocalNonRelay))
    }

    @Test
    fun `should move a TURN refresh through new credentials and an ICE restart to a second guard`() = loopTest {
        callUntilActive()

        a.advance(CALLER_REFRESH_AT_MS + 1 - a.scope.testScheduler.currentTime)
        settle()

        assertEquals(1, a.log.count { it is CallEffect.UpdateIceServers })
        assertEquals(1, a.log.count { it is CallEffect.CreateRenegotiation && it.reason == RenegotiationReason.ICE_RESTART })
        assertEquals(2, a.log.count { it is CallEffect.VerifyRelayOnly })
        assertTrue("the retired username was not released", a.log.any { it is CallEffect.ReleaseIceServers })
        assertEquals(CallPhase.ACTIVE, a.harness.state.phase)
        assertEquals(CallPhase.ACTIVE, b.harness.state.phase)
        assertWireIsRelayOnly()
        assertEquals(listOf(0, 0), listOf(a.engine.strippedLocalNonRelay, b.engine.strippedLocalNonRelay))
    }

    // the loop

    private class Sent(val from: Device, val signal: CallSignal)

    private inner class Loop(val scope: TestScope) {
        val links = LinkPair()
        val a = Device(scope, "a", aSeesB, links)
        val b = Device(scope, "b", bSeesA, links)
        val wire = mutableListOf<Sent>()
        private var usernames = 0

        fun peerOf(device: Device): Device = if (device === a) b else a

        /** Our call to B, accepted 10 s later with audio, until nothing moves. */
        suspend fun callUntilActive() {
            check(a.harness.handle(CallEvent.StartCall(aSeesB, CallMedia.AUDIO)))
            settle()
            assertEquals(CallPhase.RINGING, b.harness.state.phase)
            a.advance(10_000)
            check(b.harness.handle(CallEvent.Accept(CallMedia.AUDIO)))
            settle()
        }

        /** Routes effects and lets virtual time pass in small steps, so gates, batches and timers run. */
        suspend fun settle(ms: Long = 6_000) {
            repeat((ms / STEP_MS).toInt()) {
                route(a)
                route(b)
                a.advance(STEP_MS)
            }
            route(a)
            route(b)
        }

        private suspend fun route(device: Device) {
            for (effect in device.harness.take()) {
                device.log += effect
                when (effect) {
                    is CallEffect.RequestIceServers -> device.harness.handle(CallEvent.IceServersGranted(effect.token, grant(username = "turn-user-${++usernames}")))
                    is CallEffect.SendSignal -> {
                        wire += Sent(device, effect.signal)
                        device.harness.handle(CallEvent.RelayAcked(effect.signal.callId, effect.signal.seq))
                        val peer = peerOf(device)
                        peer.harness.handle(CallEvent.SignalReceived(peer.view, effect.signal, 0))
                    }
                    else -> device.engine.accept(effect)
                }
            }
        }

        fun assertWireIsRelayOnly() {
            assertTrue("nothing crossed the wire", wire.isNotEmpty())
            wire.forEach { sent ->
                when (val signal = sent.signal) {
                    is CallSignal.Offer -> assertDescription(signal.sdp)
                    is CallSignal.Answer -> assertDescription(signal.sdp)
                    is CallSignal.Renegotiate -> assertDescription(signal.sdp)
                    is CallSignal.Ice -> signal.candidates.forEach(::assertCandidate)
                    else -> Unit
                }
            }
        }

        private fun assertDescription(sdp: String) {
            assertNull(OutboundSdpCheck.check(sdp))
            sdp.lines().filter { it.startsWith("a=candidate:") }.forEach { line -> assertCandidate(IceCandidate(line.removePrefix("a=").trimEnd('\r'), "0", 0)) }
        }

        private fun assertCandidate(candidate: IceCandidate) {
            val line = requireNotNull(RelayCandidates.parse(candidate.candidate)) { "unreadable candidate" }
            assertTrue("a ${line.type} candidate crossed the wire", line.isRelay)
            assertEquals("0.0.0.0", line.relatedAddress)
            assertEquals("0", line.relatedPort)
        }
    }

    private inner class Device(val scope: TestScope, val name: String, val view: CallPeer, links: LinkPair) {
        val harness = CallHarness(scope, ids = listOf(if (name == "a") CallIds.LOW_ID else CallIds.HIGH_ID))
        val factory = LoopLinkFactory(name, links)
        val engine = CallMediaEngine(factory, { CallEventSink { harness.handle(it) } }, StandardTestDispatcher(scope.testScheduler))
        val log = mutableListOf<CallEffect>()

        fun advance(ms: Long) {
            scope.advanceTimeBy(ms)
            scope.runCurrent()
        }
    }

    private fun loopTest(body: suspend Loop.() -> Unit) = runTest {
        val loop = Loop(this)
        try {
            loop.body()
        } finally {
            loop.a.engine.shutdown()
            loop.b.engine.shutdown()
        }
    }

    // the fake links

    /** The current link of each device; they connect once each holds the other's current description. */
    private class LinkPair {
        val current = HashMap<String, LoopLink>()
        private var connectedOn: String? = null

        fun changed() {
            val a = current["a"] ?: return
            val b = current["b"] ?: return
            val matched = a.localUfrag != null && a.localUfrag == b.remoteUfrag && b.localUfrag == a.remoteUfrag && b.localUfrag != null
            if (!matched) return
            val pair = "${a.localUfrag}/${b.localUfrag}"
            if (pair == connectedOn) return
            val first = connectedOn == null
            connectedOn = pair
            listOf(a, b).forEach { link -> if (first) link.events.onConnection(LinkState.CONNECTED) else link.events.onSelectedPairChanged() }
        }
    }

    private class LoopLinkFactory(private val device: String, private val pair: LinkPair) : PeerLinkFactory {
        override fun preload() = Unit

        override suspend fun create(config: RelayPeerConfig, events: PeerLinkEvents): PeerLink = LoopLink(device, events, pair).also { pair.current[device] = it }
    }

    /**
     * A link whose descriptions look like libwebrtc's under the relay policy: relay candidates
     * whose related address is the device's public address, which the engine must blank.
     */
    private class LoopLink(private val device: String, val events: PeerLinkEvents, private val pair: LinkPair) : PeerLink {
        private val relayBase = if (device == "a") "104.30.0" else "104.31.0"
        private val publicAddress = if (device == "a") "203.0.113.7" else "198.51.100.9"
        private var ufrags = 0
        private var candidates = 0
        private var local: String? = null
        private var previousLocal: String? = null
        private var answeredRemote: String? = null
        var localUfrag: String? = null
        var remoteUfrag: String? = null

        override suspend fun createOffer(iceRestart: Boolean): String {
            val ufrag = if (iceRestart || localUfrag == null) newUfrag() else localUfrag!!
            return description(ufrag)
        }

        override suspend fun createAnswer(): String {
            val ufrag = if (remoteUfrag != answeredRemote || localUfrag == null) newUfrag() else localUfrag!!
            answeredRemote = remoteUfrag
            return description(ufrag)
        }

        override suspend fun setLocalDescription(type: SdpType, sdp: String) {
            if (type == SdpType.ROLLBACK) {
                local = previousLocal
            } else {
                previousLocal = local
                local = sdp
            }
            localUfrag = local?.let(SdpUfrag::of)
            localUfrag?.let { events.onLocalCandidate(IceCandidate(relayLine(it), "0", 0)) }
            pair.changed()
        }

        override suspend fun setRemoteDescription(type: SdpType, sdp: String) {
            remoteUfrag = SdpUfrag.of(sdp)
            pair.changed()
        }

        override fun localDescription(): String? = local

        override suspend fun addRemoteCandidate(candidate: IceCandidate): Boolean = true

        override fun setConfiguration(config: RelayPeerConfig): Boolean = true

        override fun applyPlan(plan: MediaPlan) = Unit

        override fun setCameraEnabled(enabled: Boolean) = Unit

        override suspend fun stats(): List<StatEntry> = MediaFixtures.stats(localAddress = "$relayBase.1", remoteAddress = if (device == "a") "104.31.0.1" else "104.30.0.1")

        override fun close() {
            if (pair.current[device] === this) pair.current.remove(device)
        }

        private fun newUfrag(): String = "${device}uf${++ufrags}x"

        /** A description with the first relay candidate, as libwebrtc writes it before any filter. */
        private fun description(ufrag: String): String = MediaFixtures.description(ufrag = ufrag, candidates = listOf(relayLine(ufrag, index = 1).replace(" ufrag $ufrag", "")), audioConnection = "$relayBase.1")

        /** A raw relay candidate: its related address is the device's public address. */
        private fun relayLine(ufrag: String, index: Int = ++candidates + 1): String = "candidate:$index 1 udp 41885439 $relayBase.$index ${60_000 + index} typ relay raddr $publicAddress rport 50000 generation 0 ufrag $ufrag network-id 1 network-cost 10"
    }

    private companion object {
        const val STEP_MS = 50L

        /**
         * `ttl_s − 600` s after A's grant, which came at the start of the call. B's grant came
         * after its accept, 10 s later, so B's own refresh falls after the window this test watches.
         */
        const val CALLER_REFRESH_AT_MS = 3_000_000L
    }
}
