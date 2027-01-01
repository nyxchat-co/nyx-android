package com.nyx.nyxchat.data.call

import com.nyx.nyxchat.data.call.MediaFixtures.HOST
import com.nyx.nyxchat.data.call.MediaFixtures.PEER_RELAY
import com.nyx.nyxchat.data.call.MediaFixtures.RELAY_BLANKED
import com.nyx.nyxchat.data.call.MediaFixtures.RELAY_RAW
import com.nyx.nyxchat.data.call.MediaFixtures.SRFLX
import com.nyx.nyxchat.data.call.MediaFixtures.UFRAG
import com.nyx.nyxchat.data.call.MediaFixtures.description
import com.nyx.nyxchat.data.call.MediaFixtures.ice
import com.nyx.nyxchat.data.call.MediaFixtures.relay
import com.nyx.nyxchat.data.call.MediaFixtures.stats
import com.nyx.nyxchat.domain.call.BOB
import com.nyx.nyxchat.domain.call.CallEffect
import com.nyx.nyxchat.domain.call.CallEvent
import com.nyx.nyxchat.domain.call.CallEventSink
import com.nyx.nyxchat.domain.call.CallIds
import com.nyx.nyxchat.domain.call.grant
import com.nyx.nyxchat.domain.call.model.CallId
import com.nyx.nyxchat.domain.call.model.CallMedia
import com.nyx.nyxchat.domain.call.model.CallSignal
import com.nyx.nyxchat.domain.call.model.IceServer
import com.nyx.nyxchat.domain.call.model.IceServersGrant
import com.nyx.nyxchat.domain.call.model.RenegotiationReason
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The effect executor of the media engine against [FakePeerLink], on virtual time: the order of
 * the link calls, the filters on both sides, the half-trickle gate, the ICE batches, the
 * relay-only guard and the events it reports to the call manager.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class CallMediaEngineTest {

    private val callA: CallId = CallIds.MID_ID
    private val callB: CallId = CallIds.OTHER_ID

    private class Harness(val scope: TestScope) {
        val factory = FakePeerLinkFactory()
        val events = mutableListOf<CallEvent>()
        val engine = CallMediaEngine(factory, {
            CallEventSink {
                events += it
                true
            }
        }, StandardTestDispatcher(scope.testScheduler))

        val link: FakePeerLink get() = factory.last

        fun accept(effect: CallEffect) {
            assertTrue("not taken: $effect", engine.accept(effect))
            scope.runCurrent()
        }

        fun advance(ms: Long) {
            scope.advanceTimeBy(ms)
            scope.runCurrent()
        }

        inline fun <reified T : CallEvent> events(): List<T> = events.filterIsInstance<T>()
    }

    private fun engineTest(body: suspend Harness.() -> Unit) = runTest {
        val harness = Harness(this)
        try {
            harness.body()
        } finally {
            harness.engine.shutdown()
        }
    }

    private fun Harness.offerUntilSent(callId: CallId = callA, op: Long = 1) {
        accept(CallEffect.CreateOffer(callId, op, CallMedia.AUDIO, cameraEnabled = false, grant = grant()))
        advance(1_500)
    }

    private fun Harness.answerUntilSent(callId: CallId = callA, op: Long = 1, offer: String = description(candidates = listOf(PEER_RELAY), audioConnection = "104.31.0.9")) {
        accept(CallEffect.CreateAnswer(callId, op, offer, CallMedia.AUDIO, cameraEnabled = false, grant = grant()))
        advance(1_500)
    }

    @Test
    fun `should create nothing until a description effect arrives`() = engineTest {
        advance(10_000)

        assertEquals(0, factory.links.size)
        assertEquals(0, factory.preloads)
    }

    @Test
    fun `should take the media effects and leave the others`() = engineTest {
        assertFalse(engine.accept(CallEffect.SendSignal(BOB, CallSignal.Ringing(callA, 1))))
        assertFalse(engine.accept(CallEffect.RequestIceServers(1, BOB.ourDid)))
        assertFalse(engine.accept(CallEffect.NotifyMissedCall()))
        assertTrue(engine.accept(CallEffect.CloseMedia(callA)))
        assertTrue(engine.accept(CallEffect.VerifyRelayOnly(callA)))
    }

    @Test
    fun `should create, plan, offer and set the local description, then report it only after the gate`() = engineTest {
        factory.prepare = { it.offer = description(candidates = listOf(HOST, RELAY_RAW, SRFLX)) }

        accept(CallEffect.CreateOffer(callA, 7, CallMedia.VIDEO, cameraEnabled = true, grant = grant()))
        assertEquals(listOf("applyPlan(SEND_RECV,SEND_RECV)", "mic(false)", "camera(true)", "createOffer(false)", "setLocal(OFFER)"), link.calls)
        advance(1_499)
        assertEquals(emptyList<CallEvent>(), events)
        advance(1)

        assertEquals(listOf(CallEvent.LocalDescriptionReady(callA, 7, description(candidates = listOf(RELAY_BLANKED)))), events)
        assertEquals(2, engine.strippedLocalNonRelay)
    }

    @Test
    fun `should configure the link with the TURN URLs of the grant only`() = engineTest {
        val mixed = IceServersGrant(listOf(IceServer(listOf("stun:stun.example.net", "turn:turn.example.net:3478"), "user", "cred")), 3_600)

        accept(CallEffect.CreateOffer(callA, 1, CallMedia.AUDIO, cameraEnabled = false, grant = mixed))

        assertEquals(listOf(IceServer(listOf("turn:turn.example.net:3478"), "user", "cred")), link.config.servers)
    }

    @Test
    fun `should report the description at gathering complete when that comes first`() = engineTest {
        accept(CallEffect.CreateOffer(callA, 1, CallMedia.AUDIO, cameraEnabled = false, grant = grant()))
        advance(300)
        link.events.onGatheringComplete()
        runCurrentOn()

        assertEquals(listOf(1L), events<CallEvent.LocalDescriptionReady>().map { it.op })
        advance(5_000)
        assertEquals(1, events.size)
    }

    @Test
    fun `should filter the offer before setRemoteDescription and answer it`() = engineTest {
        val offer = description(candidates = listOf(HOST, PEER_RELAY.replace("raddr 0.0.0.0 rport 0", "raddr 198.51.100.4 rport 4000")), audioConnection = "104.31.0.9")

        accept(CallEffect.CreateAnswer(callA, 3, offer, CallMedia.VIDEO, cameraEnabled = false, grant = grant()))

        assertEquals(listOf("setRemote(OFFER)", "applyPlan(SEND_RECV,SEND_RECV)", "mic(false)", "camera(false)", "createAnswer", "setLocal(ANSWER)"), link.calls)
        assertEquals(listOf(description(candidates = listOf(PEER_RELAY), audioConnection = "104.31.0.9")), link.remoteDescriptions)
        advance(1_500)
        assertEquals(listOf(3L), events<CallEvent.LocalDescriptionReady>().map { it.op })
    }

    @Test
    fun `should hand the link no non-relay candidate and no real related address`() = engineTest {
        offerUntilSent()
        accept(CallEffect.ApplyAnswer(callA, description(candidates = listOf(SRFLX, RELAY_RAW))))
        accept(CallEffect.AddRemoteCandidates(callA, "peer", listOf(ice(HOST), ice(RELAY_RAW), ice("candidate:garbage")), complete = false))

        assertEquals(listOf(description(candidates = listOf(RELAY_BLANKED))), link.remoteDescriptions)
        assertEquals(listOf(ice(RELAY_BLANKED)), link.remoteCandidates)
    }

    @Test
    fun `should not hold remote candidates or a close behind the half-trickle wait`() = engineTest {
        accept(CallEffect.CreateAnswer(callA, 1, description(candidates = emptyList(), audioConnection = "0.0.0.0"), CallMedia.AUDIO, false, grant()))
        accept(CallEffect.AddRemoteCandidates(callA, UFRAG, listOf(ice(PEER_RELAY)), complete = false))
        assertEquals(listOf(ice(PEER_RELAY)), link.remoteCandidates)

        accept(CallEffect.CloseMedia(callA))
        assertEquals(1, link.closed)
        advance(5_000)

        assertEquals(emptyList<CallEvent>(), events)
    }

    @Test
    fun `should restart ICE only for an ICE restart renegotiation`() = engineTest {
        offerUntilSent()

        accept(CallEffect.CreateRenegotiation(callA, 2, RenegotiationReason.ICE_RESTART, CallMedia.AUDIO))
        advance(1_500)
        accept(CallEffect.CreateRenegotiation(callA, 3, RenegotiationReason.MEDIA, CallMedia.VIDEO))
        advance(1_500)

        assertEquals(listOf("createOffer(false)", "createOffer(true)", "createOffer(false)"), link.calls.filter { it.startsWith("createOffer") })
        assertEquals(listOf(1L, 2L, 3L), events<CallEvent.LocalDescriptionReady>().map { it.op })
    }

    @Test
    fun `should roll back first, and never report the rolled-back description`() = engineTest {
        offerUntilSent()
        accept(CallEffect.CreateRenegotiation(callA, 2, RenegotiationReason.MEDIA, CallMedia.AUDIO))
        advance(500)
        link.calls.clear()

        accept(CallEffect.AnswerRenegotiation(callA, 3, description(candidates = listOf(PEER_RELAY), audioConnection = "104.31.0.9"), CallMedia.AUDIO, rollback = true))
        advance(5_000)

        assertEquals(listOf("setLocal(ROLLBACK)", "setRemote(OFFER)", "applyPlan(SEND_RECV,RECV_ONLY)", "mic(false)", "createAnswer", "setLocal(ANSWER)"), link.calls)
        assertEquals(listOf(1L, 3L), events<CallEvent.LocalDescriptionReady>().map { it.op })
    }

    @Test
    fun `should set a relay-only configuration on new TURN credentials`() = engineTest {
        offerUntilSent()
        val refreshed = IceServersGrant(listOf(IceServer(listOf("stun:x.example.net", "turns:turn.example.net:443"), "user-2", "cred-2")), 3_600)

        accept(CallEffect.UpdateIceServers(callA, refreshed))

        assertEquals(listOf(IceServer(listOf("turns:turn.example.net:443"), "user-2", "cred-2")), link.configurations.single().servers)
        assertEquals(emptyList<CallEvent.MediaFailed>(), events<CallEvent.MediaFailed>())
    }

    @Test
    fun `should fail once on a grant with no TURN URL, and create no link`() = engineTest {
        accept(CallEffect.CreateOffer(callA, 1, CallMedia.AUDIO, false, IceServersGrant(listOf(IceServer(listOf("stun:s.example.net"), "u", "c")), 60)))
        advance(5_000)

        assertEquals(listOf(CallEvent.MediaFailed(callA)), events)
        assertEquals(0, factory.links.size)
    }

    @Test
    fun `should fail once on a refused configuration, and take no effect after it`() = engineTest {
        offerUntilSent()
        link.acceptConfiguration = false

        accept(CallEffect.UpdateIceServers(callA, grant(username = "user-2")))
        link.acceptConfiguration = true
        accept(CallEffect.UpdateIceServers(callA, grant(username = "user-3")))

        assertEquals(listOf(CallEvent.MediaFailed(callA)), events<CallEvent.MediaFailed>())
        assertEquals(1, link.configurations.size)
        assertEquals(1, link.closed)
    }

    @Test
    fun `should fail once on a refresh with no TURN URL, without touching the configuration`() = engineTest {
        offerUntilSent()

        accept(CallEffect.UpdateIceServers(callA, IceServersGrant(listOf(IceServer(listOf("stun:s.example.net"), "u", "c")), 60)))

        assertEquals(listOf(CallEvent.MediaFailed(callA)), events<CallEvent.MediaFailed>())
        assertEquals(0, link.configurations.size)
    }

    @Test
    fun `should fail once when a link call fails, and close the link`() = engineTest {
        factory.prepare = { it.fail += "setRemote" }

        accept(CallEffect.CreateAnswer(callA, 1, description(), CallMedia.AUDIO, false, grant()))
        accept(CallEffect.AddRemoteCandidates(callA, UFRAG, listOf(ice(PEER_RELAY)), complete = false))
        advance(5_000)

        assertEquals(listOf(CallEvent.MediaFailed(callA)), events)
        assertEquals(1, link.closed)
        assertEquals(emptyList<Any>(), link.remoteCandidates)
    }

    @Test
    fun `should fail once when the link cannot be created`() = engineTest {
        factory.failCreate = true

        accept(CallEffect.CreateOffer(callA, 1, CallMedia.AUDIO, false, grant()))
        advance(5_000)

        assertEquals(listOf(CallEvent.MediaFailed(callA)), events)
    }

    @Test
    fun `should fail a description that breaks the outbound check, and never report it`() = engineTest {
        factory.prepare = { it.offer = description(audioCodecs = listOf("111 opus/48000/2", "0 PCMU/8000")) }

        offerUntilSent()

        assertEquals(listOf(CallEvent.MediaFailed(callA)), events)
        assertEquals(1, link.closed)
    }

    @Test
    fun `should fail after a link call that never returns, and still close`() = engineTest {
        factory.prepare = { it.hang += "createAnswer" }

        accept(CallEffect.CreateAnswer(callA, 1, description(), CallMedia.AUDIO, false, grant()))
        assertTrue(engine.accept(CallEffect.CloseMedia(callA)))
        advance(CallMediaEngine.LINK_CALL_TIMEOUT_MS)

        assertEquals(listOf(CallEvent.MediaFailed(callA)), events)
        assertEquals(1, link.closed)
    }

    @Test
    fun `should pass the guard on a relayed pair and fail it on a local host`() = engineTest {
        offerUntilSent()
        accept(CallEffect.ApplyAnswer(callA, description(candidates = listOf(PEER_RELAY), audioConnection = "104.31.0.9")))
        link.stats = stats()

        accept(CallEffect.VerifyRelayOnly(callA))
        assertEquals(emptyList<CallEvent.MediaFailed>(), events<CallEvent.MediaFailed>())

        link.stats = stats(localType = "host", localAddress = "192.168.1.20")
        accept(CallEffect.VerifyRelayOnly(callA))
        assertEquals(listOf(CallEvent.MediaFailed(callA)), events<CallEvent.MediaFailed>())
    }

    @Test
    fun `should fail a local relay that is not one of our allocations`() = engineTest {
        offerUntilSent()
        link.stats = stats(localAddress = "104.30.9.9")

        accept(CallEffect.VerifyRelayOnly(callA))

        assertEquals(listOf(CallEvent.MediaFailed(callA)), events<CallEvent.MediaFailed>())
    }

    @Test
    fun `should look again 2 s after an unmatched remote prflx, and fail when it still matches nothing`() = engineTest {
        offerUntilSent()
        link.stats = stats(remoteType = "prflx", remoteAddress = "203.0.113.50")

        accept(CallEffect.VerifyRelayOnly(callA))
        advance(1_999)
        assertEquals(emptyList<CallEvent.MediaFailed>(), events<CallEvent.MediaFailed>())
        advance(1)

        assertEquals(listOf(CallEvent.MediaFailed(callA)), events<CallEvent.MediaFailed>())
        assertEquals(2, link.calls.count { it == "stats" })
    }

    @Test
    fun `should pass the second look once the peer's relay candidate has arrived`() = engineTest {
        offerUntilSent()
        link.stats = stats(remoteType = "prflx", remoteAddress = "104.31.0.9")

        accept(CallEffect.VerifyRelayOnly(callA))
        accept(CallEffect.AddRemoteCandidates(callA, "peer", listOf(ice(PEER_RELAY)), complete = false))
        advance(2_000)

        assertEquals(emptyList<CallEvent.MediaFailed>(), events<CallEvent.MediaFailed>())
    }

    @Test
    fun `should send later relay candidates in batches, and never a non-relay one`() = engineTest {
        offerUntilSent()

        link.events.onLocalCandidate(ice(HOST))
        link.events.onLocalCandidate(ice(RELAY_RAW))
        link.events.onLocalCandidate(ice(relay(1)))
        advance(250)

        assertEquals(listOf(CallEvent.LocalCandidates(callA, UFRAG, listOf(ice(relay(1))), complete = false)), events<CallEvent.LocalCandidates>())
        assertEquals(1, engine.strippedLocalNonRelay)
    }

    @Test
    fun `should send a candidate gathered during the wait after the description, unless it carried it`() = engineTest {
        accept(CallEffect.CreateOffer(callA, 1, CallMedia.AUDIO, false, grant()))
        link.events.onLocalCandidate(ice(RELAY_RAW))
        link.events.onLocalCandidate(ice(relay(2)))
        advance(1_500)
        advance(250)

        assertEquals(2, events.size)
        assertTrue(events[0] is CallEvent.LocalDescriptionReady)
        assertEquals(CallEvent.LocalCandidates(callA, UFRAG, listOf(ice(relay(2))), complete = false), events[1])
    }

    @Test
    fun `should report connected, disconnected and failed, and connected again on a new pair`() = engineTest {
        offerUntilSent()
        link.stats = stats()
        link.events.onSelectedPairChanged()
        link.events.onConnection(LinkState.CONNECTING)
        link.events.onConnection(LinkState.CONNECTED)
        link.events.onConnection(LinkState.DISCONNECTED)
        link.events.onConnection(LinkState.CONNECTED)
        link.events.onSelectedPairChanged()
        link.events.onConnection(LinkState.FAILED)
        runCurrentOn()

        assertEquals(
            listOf(CallEvent.IceConnected(callA), CallEvent.IceDisconnected(callA), CallEvent.IceConnected(callA), CallEvent.IceConnected(callA), CallEvent.IceFailed(callA)),
            events.filterNot { it is CallEvent.LocalDescriptionReady },
        )
        assertEquals(1, link.calls.count { it == "stats" })
    }

    @Test
    fun `should close once, and ignore effects and link events of a call it does not hold`() = engineTest {
        offerUntilSent()
        val first = link

        accept(CallEffect.CloseMedia(callA))
        accept(CallEffect.CloseMedia(callA))
        accept(CallEffect.ApplyAnswer(callA, description()))
        accept(CallEffect.AddRemoteCandidates(callB, UFRAG, listOf(ice(PEER_RELAY)), complete = false))
        accept(CallEffect.VerifyRelayOnly(callB))
        accept(CallEffect.SetCameraEnabled(callB, true))
        first.events.onConnection(LinkState.CONNECTED)
        first.events.onLocalCandidate(ice(relay(1)))
        advance(5_000)

        assertEquals(1, first.closed)
        assertEquals(listOf("applyPlan(SEND_RECV,INACTIVE)", "mic(false)", "camera(false)", "createOffer(false)", "setLocal(OFFER)", "mic(false)", "close"), first.calls)
        assertEquals(1, events.size)
    }

    @Test
    fun `should leave one open link after the glare order CloseMedia then CreateAnswer`() = engineTest {
        offerUntilSent(callA)

        accept(CallEffect.CloseMedia(callA))
        answerUntilSent(callB)

        assertEquals(2, factory.links.size)
        assertEquals(listOf(1, 0), factory.links.map { it.closed })
        assertEquals(listOf(callA, callB), events<CallEvent.LocalDescriptionReady>().map { it.callId })
    }

    @Test
    fun `should close the old link when a description effect for a new call arrives`() = engineTest {
        offerUntilSent(callA)

        answerUntilSent(callB)

        assertEquals(listOf(1, 0), factory.links.map { it.closed })
    }

    @Test
    fun `should pass the camera switch to the link`() = engineTest {
        offerUntilSent()

        accept(CallEffect.SetCameraEnabled(callA, true))

        assertEquals("camera(true)", link.calls.last())
    }

    /** Lets the engine run what link callbacks queued, without moving the clock. */
    private fun Harness.runCurrentOn() = scope.runCurrent()

    @Test
    fun `should switch the link to the screen and report that it is shared`() = engineTest {
        offerUntilSent()
        events.clear()

        accept(CallEffect.SetScreenShare(callA, "screen-1"))
        accept(CallEffect.SetScreenShare(callA, null))

        assertEquals(listOf("screen(screen-1)", "screen(null)"), link.calls.filter { it.startsWith("screen") })
        assertEquals(listOf(CallEvent.ScreenShareChanged(callA, true), CallEvent.ScreenShareChanged(callA, false)), events)
    }

    @Test
    fun `should report no share and keep the call when the screen cannot be captured`() = engineTest {
        offerUntilSent()
        events.clear()
        link.fail += "screen"

        accept(CallEffect.SetScreenShare(callA, "screen-1"))

        assertEquals(listOf<CallEvent>(CallEvent.ScreenShareChanged(callA, false)), events)
        assertEquals(0, link.closed)
    }

    @Test
    fun `should take the share down and report it when the link says the window closed`() = engineTest {
        offerUntilSent()
        accept(CallEffect.SetScreenShare(callA, "screen-1"))
        events.clear()

        link.events.onScreenShareEnded()
        advance(1)

        assertEquals(listOf("screen(screen-1)", "screen(null)"), link.calls.filter { it.startsWith("screen") })
        assertEquals(listOf<CallEvent>(CallEvent.ScreenShareChanged(callA, false)), events)
    }

    @Test
    fun `should take a late start down when the share was stopped while it waited`() = engineTest {
        offerUntilSent()
        events.clear()
        link.screenStart = CompletableDeferred()

        accept(CallEffect.SetScreenShare(callA, "screen-1"))
        accept(CallEffect.SetScreenShare(callA, null))
        link.screenStart!!.complete(Unit)
        advance(1)

        assertEquals(listOf("screen(screen-1)", "screen(null)"), link.calls.filter { it.startsWith("screen") })
        assertEquals(listOf<CallEvent>(CallEvent.ScreenShareChanged(callA, false), CallEvent.ScreenShareChanged(callA, false)), events)
    }

    @Test
    fun `should not make mute wait behind a screen start`() = engineTest {
        offerUntilSent()
        link.screenStart = CompletableDeferred()

        accept(CallEffect.SetScreenShare(callA, "screen-1"))
        accept(CallEffect.SetCameraEnabled(callA, true))

        assertEquals("camera(true)", link.calls.last())
    }
}
