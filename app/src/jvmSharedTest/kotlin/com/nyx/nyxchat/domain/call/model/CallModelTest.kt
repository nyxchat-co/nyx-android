package com.nyx.nyxchat.domain.call.model

import com.nyx.nyxchat.domain.call.CallConstants
import com.nyx.nyxchat.domain.call.CallEffect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The call models of `docs/protocols/calls.md`, "The call protocol `navia-call/1.0`": the `call_id` and its glare order, media,
 * the engaged phases, the relay constants, and that no model leaks an id, a DID, an SDP, a
 * candidate or a credential through `toString`.
 */
class CallModelTest {

    private val id = requireNotNull(CallId.parse("6f1c2a7e-3b9d-4c51-9a0e-1d2f3b4c5d6e"))

    @Test
    fun `should accept only lowercase UUID v4 call ids`() {
        assertNotNull(CallId.parse("6f1c2a7e-3b9d-4c51-9a0e-1d2f3b4c5d6e"))
        assertNull("uppercase", CallId.parse("6F1C2A7E-3B9D-4C51-9A0E-1D2F3B4C5D6E"))
        assertNull("version 1", CallId.parse("6f1c2a7e-3b9d-1c51-9a0e-1d2f3b4c5d6e"))
        assertNull("variant", CallId.parse("6f1c2a7e-3b9d-4c51-7a0e-1d2f3b4c5d6e"))
        assertNull("braces", CallId.parse("{6f1c2a7e-3b9d-4c51-9a0e-1d2f3b4c5d6e}"))
        assertNull("empty", CallId.parse(""))
        repeat(20) { assertNotNull(CallId.parse(CallId.random().value)) }
    }

    @Test
    fun `should let the lower call id win a glare, byte by byte, on either side`() {
        val low = requireNotNull(CallId.parse("0fffffff-ffff-4fff-bfff-ffffffffffff"))
        val high = requireNotNull(CallId.parse("10000000-0000-4000-8000-000000000000"))

        assertTrue(low.winsGlareAgainst(high))
        assertFalse(high.winsGlareAgainst(low))
        assertFalse(low.winsGlareAgainst(low))
    }

    @Test
    fun `should answer with video only when both sides have it`() {
        assertEquals(CallMedia.VIDEO, CallMedia.VIDEO.coerceAtMost(CallMedia.VIDEO))
        assertEquals(CallMedia.AUDIO, CallMedia.VIDEO.coerceAtMost(CallMedia.AUDIO))
        assertEquals(CallMedia.AUDIO, CallMedia.AUDIO.coerceAtMost(CallMedia.VIDEO))
    }

    @Test
    fun `should count exactly the six engaged phases of §6 7`() {
        val engaged = CallPhase.entries.filter { it.isEngaged }.toSet()

        assertEquals(setOf(CallPhase.PREPARING, CallPhase.OFFERED, CallPhase.ACCEPTING, CallPhase.CONNECTING, CallPhase.ACTIVE, CallPhase.RECONNECTING), engaged)
        assertTrue(CallState(phase = CallPhase.ACTIVE).isEngaged)
        assertFalse(CallState(phase = CallPhase.RINGING).isEngaged)
    }

    @Test
    fun `should offer a second caller beside a call that is on or rings unlocked, and never beside a ring that needs the PIN`() {
        fun view(presentation: CallPresentation) = CallView(id, CallDirection.INCOMING, presentation, null, null, null, null, null, false)
        val waiting = view(CallPresentation.GENERIC)

        CallPhase.entries.forEach { phase ->
            for (first in CallPresentation.entries) {
                val offered = phase.isEngaged || first == CallPresentation.NAMED
                assertEquals("$phase, $first", waiting.takeIf { offered }, CallState(phase, call = view(first), waiting = waiting).secondCaller)
            }
            assertNull("nobody waits in $phase", CallState(phase, call = view(CallPresentation.NAMED)).secondCaller)
        }
    }

    @Test
    fun `should ring here for an incoming call or a push ring until it is answered or over, aloud until Answer`() {
        fun view(direction: CallDirection) = CallView(id, direction, CallPresentation.GENERIC, null, null, null, null, null, false)
        val incoming = view(CallDirection.INCOMING)
        val outgoing = view(CallDirection.OUTGOING)
        val ringing = setOf(CallPhase.RINGING, CallPhase.PENDING_UNLOCK, CallPhase.UNLOCKING, CallPhase.FETCHING)

        CallPhase.entries.forEach { phase ->
            assertEquals("incoming in $phase", phase in ringing, CallState(phase, call = incoming).ringsHere)
            assertEquals("push ring in $phase", phase in ringing, CallState(phase, call = null).ringsHere)
            assertFalse("outgoing in $phase", CallState(phase, call = outgoing).ringsHere)
            // The ringtone stops at Answer: after it come the PIN pad, the unlock and the fetch
            assertEquals("aloud in $phase", phase == CallPhase.RINGING || phase == CallPhase.PENDING_UNLOCK, CallState(phase, call = incoming).ringsAloud)
            assertFalse("aloud with the PIN pad in $phase", CallState(phase, call = incoming, pinRequested = true).ringsAloud)
        }
    }

    @Test
    fun `should ring a muted call on screen and in its notification, with no sound`() {
        fun view(muted: Boolean) = CallView(id, CallDirection.INCOMING, CallPresentation.GENERIC, null, null, null, null, null, false, muted = muted)

        listOf(CallPhase.RINGING, CallPhase.PENDING_UNLOCK).forEach { phase ->
            assertTrue("rings in $phase", CallState(phase, call = view(muted = true)).ringsHere)
            assertFalse("muted sound in $phase", CallState(phase, call = view(muted = true)).ringsWithSound)
            assertTrue("unmuted sound in $phase", CallState(phase, call = view(muted = false)).ringsWithSound)
        }
    }

    @Test
    fun `should relay offers and ends for a day and the rest for a minute, and ring only on an offer`() {
        val offer = CallSignal.Offer(id, 1, CallMedia.AUDIO, "v=0")
        val end = CallSignal.End(id, 2, CallEndReason.HANGUP)
        val short = listOf(
            CallSignal.Answer(id, 1, 1, CallMedia.AUDIO, "v=0"),
            CallSignal.Ice(id, 2, "abcd", emptyList(), complete = true),
            CallSignal.Renegotiate(id, 3, 2, RenegotiationReason.MEDIA, CallMedia.VIDEO, "v=0"),
            CallSignal.Ringing(id, 4),
        )

        assertEquals(86_400, CallConstants.relayTtlSeconds(offer))
        assertEquals(86_400, CallConstants.relayTtlSeconds(end))
        short.forEach { assertEquals(it.toString(), 60, CallConstants.relayTtlSeconds(it)) }
        assertTrue(CallConstants.relayRings(offer))
        assertFalse(CallConstants.relayRings(end))
        assertTrue(short.none(CallConstants::relayRings))
    }

    @Test
    fun `should hold the media engine's half-trickle wait, ICE batch window and getStats re-check of §4 8`() {
        assertEquals(1_500L, CallConstants.HALF_TRICKLE_WAIT_MS)
        assertEquals(250L, CallConstants.ICE_BATCH_WINDOW_MS)
        assertEquals(2_000L, CallConstants.STATS_REMOTE_RECHECK_MS)
    }

    @Test
    fun `a linked device's call is the same one after the root of the chat moved, and a main device's is not`() {
        val linked = CallPeer("c1", "did:peer:2.root", "did:peer:2.peer", deviceDid = "did:peer:2.own")

        assertTrue(linked.isSame(linked.copy(ourDid = "did:peer:2.moved")))
        assertFalse(linked.isSame(linked.copy(deviceDid = "did:peer:2.another")))
        assertFalse(linked.copy(deviceDid = null).isSame(linked.copy(ourDid = "did:peer:2.moved", deviceDid = null)))
    }

    @Test
    fun `should keep ids, DIDs, descriptions, candidates and credentials out of every toString`() {
        val secrets = listOf(id.value, "conv-secret", "did:peer:2.secret", "a=ice-ufrag:Xy7q", "104.30.0.9", "turn-secret-user", "turn-secret-cred")
        val peer = CallPeer("conv-secret", "did:peer:2.secret", "did:peer:2.secret")
        val candidate = IceCandidate("candidate:1 1 udp 1 104.30.0.9 6000 typ relay raddr 0.0.0.0 rport 0", "0", 0)
        val grant = IceServersGrant(listOf(IceServer(listOf("turn:turn.example.net"), "turn-secret-user", "turn-secret-cred")), 3_600)
        val values = listOf(
            id,
            peer,
            candidate,
            grant,
            CallSignal.Offer(id, 1, CallMedia.AUDIO, "v=0\r\na=ice-ufrag:Xy7q\r\n"),
            CallSignal.Answer(id, 1, 1, CallMedia.AUDIO, "v=0\r\na=ice-ufrag:Xy7q\r\n"),
            CallSignal.Ice(id, 2, "Xy7q", listOf(candidate), complete = false),
            CallSignal.Renegotiate(id, 3, 2, RenegotiationReason.ICE_RESTART, CallMedia.AUDIO, "a=ice-ufrag:Xy7q"),
            CallLogEntry(id, "conv-secret", CallDirection.INCOMING, CallMedia.AUDIO, CallOutcome.MISSED, connected = false),
            CallView(id, CallDirection.OUTGOING, CallPresentation.NAMED, "conv-secret", CallMedia.AUDIO, CallMedia.AUDIO, null, cameraEnabled = false, remoteRinging = false),
            CallEffect.SendSignal(peer, CallSignal.End(id, 4, CallEndReason.HANGUP)),
            CallEffect.CreateAnswer(id, 1, "a=ice-ufrag:Xy7q", CallMedia.AUDIO, cameraEnabled = false, grant),
            CallEffect.CreateOffer(id, 1, CallMedia.AUDIO, cameraEnabled = false, grant),
            CallEffect.ApplyAnswer(id, "a=ice-ufrag:Xy7q"),
            CallEffect.AddRemoteCandidates(id, "Xy7q", listOf(candidate), complete = false),
            CallEffect.ReleaseIceServers("turn-secret-user", peer.ourDid),
            CallEffect.UpdateIceServers(id, grant),
        )

        for (value in values) {
            val text = value.toString()
            secrets.forEach { secret -> assertFalse("${value::class.simpleName} shows $secret", text.contains(secret)) }
        }
    }
}
