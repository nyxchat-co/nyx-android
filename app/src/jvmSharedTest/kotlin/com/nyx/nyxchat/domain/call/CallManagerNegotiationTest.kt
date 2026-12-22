package com.nyx.nyxchat.domain.call

import com.nyx.nyxchat.domain.call.model.CallDirection
import com.nyx.nyxchat.domain.call.model.CallEndReason
import com.nyx.nyxchat.domain.call.model.CallFailure
import com.nyx.nyxchat.domain.call.model.CallId
import com.nyx.nyxchat.domain.call.model.CallMedia
import com.nyx.nyxchat.domain.call.model.CallOutcome
import com.nyx.nyxchat.domain.call.model.CallPhase
import com.nyx.nyxchat.domain.call.model.CallSignal
import com.nyx.nyxchat.domain.call.model.RenegotiationReason
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Glare and renegotiation collisions (`docs/protocols/calls.md`, "State machine"), the ICE restart and TURN refresh rules
 * of the calls protocol, and video upgrades. The collisions run on two [CallManager]s wired through a
 * simulated relay ([CallPair]), so both sides are seen to reach the same call. Pure JVM on
 * virtual time.
 */
class CallManagerNegotiationTest {

    // glare, both devices

    /**
     * A calls with video, B calls with audio, and the two offers cross. Whichever device minted
     * the lower `call_id` wins; the other answers it at once with its own media.
     */
    private suspend fun TestScope.crossOffers(aId: CallId, bId: CallId): CallPair {
        val pair = CallPair(this, listOf(aId), listOf(bId))
        pair.a.handle(CallEvent.StartCall(pair.aSeesB, CallMedia.VIDEO))
        pair.b.handle(CallEvent.StartCall(pair.bSeesA, CallMedia.AUDIO))
        pair.pump(deliver = false)
        check(pair.a.state.phase == CallPhase.OFFERED && pair.b.state.phase == CallPhase.OFFERED)
        pair.pump()
        return pair
    }

    @Test
    fun `should converge on the caller with the lower call_id when A's id is lower`() = runTest {
        // When
        val pair = crossOffers(aId = CallIds.LOW_ID, bId = CallIds.HIGH_ID)

        // Then: A keeps its call; B ended its own with glare and answered A's without a tap
        assertEquals(CallPhase.CONNECTING, pair.a.state.phase)
        assertEquals(CallPhase.CONNECTING, pair.b.state.phase)
        assertEquals(CallIds.LOW_ID, pair.a.state.call?.callId)
        assertEquals(CallIds.LOW_ID, pair.b.state.call?.callId)
        assertEquals(CallDirection.OUTGOING, pair.a.state.call?.direction)
        assertEquals(CallDirection.INCOMING, pair.b.state.call?.direction)
        assertEquals("B answers with only what its user chose", CallMedia.AUDIO, pair.b.state.call?.localMedia)
        assertEquals(false, pair.b.state.call?.cameraEnabled)

        assertTrue("the winner sends no end", pair.sentBy(pair.aLog).none { it is CallSignal.End })
        val bSent = pair.sentBy(pair.bLog)
        assertTrue(bSent.contains(CallSignal.End(CallIds.HIGH_ID, 2, CallEndReason.GLARE)))
        assertEquals(CallIds.LOW_ID, bSent.filterIsInstance<CallSignal.Answer>().single().callId)
        assertTrue(pair.bLog.contains(CallEffect.DropCallLog(CallIds.HIGH_ID)))
        assertTrue(pair.bLog.none { it is CallEffect.RaiseFullScreenRing || it is CallEffect.NotifyMissedCall })

        assertEquals(CallSeenMark.ENDED, pair.a.seen.marks[CallIds.HIGH_ID])
        assertEquals(CallSeenMark.ENDED, pair.b.seen.marks[CallIds.HIGH_ID])
        assertEquals(CallSeenMark.SEEN, pair.b.seen.marks[CallIds.LOW_ID])
    }

    @Test
    fun `should converge on the caller with the lower call_id when B's id is lower`() = runTest {
        // When
        val pair = crossOffers(aId = CallIds.HIGH_ID, bId = CallIds.LOW_ID)

        // Then
        assertEquals(CallIds.LOW_ID, pair.a.state.call?.callId)
        assertEquals(CallIds.LOW_ID, pair.b.state.call?.callId)
        assertEquals(CallDirection.INCOMING, pair.a.state.call?.direction)
        assertEquals(CallDirection.OUTGOING, pair.b.state.call?.direction)
        assertEquals("A chose video, but B's offer is audio", CallMedia.AUDIO, pair.a.state.call?.localMedia)
        assertTrue(pair.sentBy(pair.aLog).contains(CallSignal.End(CallIds.HIGH_ID, 2, CallEndReason.GLARE)))
        assertTrue(pair.sentBy(pair.bLog).none { it is CallSignal.End })
    }

    @Test
    fun `should connect both sides after glare once ICE connects`() = runTest {
        // Given
        val pair = crossOffers(aId = CallIds.LOW_ID, bId = CallIds.HIGH_ID)

        // When
        pair.a.handle(CallEvent.IceConnected(CallIds.LOW_ID))
        pair.b.handle(CallEvent.IceConnected(CallIds.LOW_ID))

        // Then
        assertEquals(CallPhase.ACTIVE, pair.a.state.phase)
        assertEquals(CallPhase.ACTIVE, pair.b.state.phase)
    }

    @Test
    fun `should keep its call and drop the other offer silently when it wins`() = runTest {
        // Given
        val device = CallHarness(this, ids = listOf(CallIds.LOW_ID))
        device.callUntilOffered()
        device.take()

        // When
        val taken = device.receive(offer(CallIds.HIGH_ID))

        // Then
        assertFalse(taken)
        assertEquals(CallPhase.OFFERED, device.state.phase)
        assertEquals(CallIds.LOW_ID, device.state.call?.callId)
        assertTrue(device.take().isEmpty())
        assertEquals(CallSeenMark.ENDED, device.seen.marks[CallIds.HIGH_ID])
    }

    @Test
    fun `should drop the loser's offer silently when its glare end arrives first`() = runTest {
        // Given: we call Bob with the lower id; Bob lost, and a reclaim delivers his end before his offer
        val device = CallHarness(this, ids = listOf(CallIds.LOW_ID))
        device.callUntilOffered()
        device.take()

        // When
        device.receive(CallSignal.End(CallIds.HIGH_ID, 2, CallEndReason.GLARE))
        val offerTaken = device.receive(offer(CallIds.HIGH_ID))

        // Then
        assertFalse(offerTaken)
        assertEquals(CallPhase.OFFERED, device.state.phase)
        assertTrue("no missed call for a glare", device.take().isEmpty())
        assertEquals(CallSeenMark.ENDED, device.seen.marks[CallIds.HIGH_ID])
    }

    @Test
    fun `should end its own call with glare and answer at once with the grant it holds when it loses in OFFERED`() = runTest {
        // Given
        val device = CallHarness(this, ids = listOf(CallIds.HIGH_ID))
        device.callUntilOffered(media = CallMedia.AUDIO)
        device.take()

        // When
        device.receive(offer(CallIds.LOW_ID, CallMedia.VIDEO, ufrag = "winner"))

        // Then
        val effects = device.take()
        assertEquals(CallEffect.SendSignal(BOB, CallSignal.End(CallIds.HIGH_ID, 2, CallEndReason.GLARE)), effects.first())
        assertTrue(effects.contains(CallEffect.CloseMedia(CallIds.HIGH_ID)))
        assertTrue(effects.contains(CallEffect.DropCallLog(CallIds.HIGH_ID)))
        val create = effects.filterIsInstance<CallEffect.CreateAnswer>().single()
        assertEquals(CallIds.LOW_ID, create.callId)
        assertEquals(sdp("winner"), create.offerSdp)
        assertEquals(CallMedia.AUDIO, create.media)
        assertEquals(grant(), create.grant)
        assertTrue("the grant is reused", effects.none { it is CallEffect.RequestIceServers })
        assertTrue("the minted username is not released while the new call uses it", effects.none { it is CallEffect.ReleaseIceServers })
        assertEquals(CallPhase.ACCEPTING, device.state.phase)
    }

    @Test
    fun `should skip the end and answer after its grant when it loses before its offer went out`() = runTest {
        // Given
        val device = CallHarness(this, ids = listOf(CallIds.HIGH_ID))
        device.handle(CallEvent.StartCall(BOB, CallMedia.VIDEO))
        val token = device.lastGrantToken()
        device.take()

        // When
        device.receive(offer(CallIds.LOW_ID, CallMedia.VIDEO, ufrag = "winner"))
        val beforeGrant = device.take()
        device.handle(CallEvent.IceServersGranted(token, grant()))
        val create = device.take().filterIsInstance<CallEffect.CreateAnswer>().single()
        device.handle(CallEvent.LocalDescriptionReady(CallIds.LOW_ID, create.op, sdp("loser")))

        // Then
        assertTrue(beforeGrant.none { it is CallEffect.SendSignal })
        assertEquals(CallMedia.VIDEO, create.media)
        assertTrue("its user chose video and left the camera on", create.cameraEnabled)
        assertEquals(listOf<CallSignal>(CallSignal.Answer(CallIds.LOW_ID, 1, 1, CallMedia.VIDEO, sdp("loser"))), device.sent())
        assertEquals(CallSeenMark.ENDED, device.seen.marks[CallIds.HIGH_ID])
    }

    @Test
    fun `should keep the camera off when it loses a glare after its user turned the camera off`() = runTest {
        for (offered in listOf(false, true)) {
            // Given: our video call to Bob, its camera turned off before the grant or while it shows Calling
            val device = CallHarness(this, ids = listOf(CallIds.HIGH_ID))
            if (offered) device.callUntilOffered(media = CallMedia.VIDEO) else device.handle(CallEvent.StartCall(BOB, CallMedia.VIDEO))
            val token = device.lastGrantToken()
            check(device.handle(CallEvent.SetVideo(false)))
            device.take()

            // When: Bob's video offer with the lower call_id crosses ours
            device.receive(offer(CallIds.LOW_ID, CallMedia.VIDEO, ufrag = "winner"))
            if (!offered) device.handle(CallEvent.IceServersGranted(token, grant()))
            val effects = device.take()

            // Then: the answer sends video, as the user chose, with the camera still off
            val case = if (offered) "lost in OFFERED" else "lost in PREPARING"
            val create = effects.filterIsInstance<CallEffect.CreateAnswer>().single()
            assertEquals(case, CallIds.LOW_ID, create.callId)
            assertEquals(case, CallMedia.VIDEO, create.media)
            assertFalse(case, create.cameraEnabled)
            assertTrue(case, effects.none { it is CallEffect.SetCameraEnabled })
            assertEquals(case, CallPhase.ACCEPTING, device.state.phase)
            assertEquals(case, false, device.state.call?.cameraEnabled)

            // And only the user's own tap turns it on
            assertTrue(case, device.handle(CallEvent.SetVideo(true)))
            assertEquals(case, listOf<CallEffect>(CallEffect.SetCameraEnabled(CallIds.LOW_ID, true)), device.take())
        }
    }

    @Test
    fun `should make an offer from someone else call waiting rather than glare`() = runTest {
        // Given
        val device = CallHarness(this, ids = listOf(CallIds.HIGH_ID))
        device.callUntilOffered(peer = BOB)

        // When
        device.receive(offer(CallIds.LOW_ID), from = CAROL)

        // Then
        assertEquals(CallPhase.OFFERED, device.state.phase)
        assertEquals(CallIds.LOW_ID, device.state.waiting?.callId)
    }

    // renegotiation collisions

    /** A calls B, B accepts with audio, and both reach `ACTIVE`. */
    private suspend fun TestScope.activePair(): CallPair {
        val pair = CallPair(this, listOf(CallIds.MID_ID), emptyList())
        pair.a.handle(CallEvent.StartCall(pair.aSeesB, CallMedia.AUDIO))
        pair.pump()
        pair.b.handle(CallEvent.Accept(CallMedia.AUDIO))
        pair.pump()
        pair.a.handle(CallEvent.IceConnected(CallIds.MID_ID))
        pair.b.handle(CallEvent.IceConnected(CallIds.MID_ID))
        pair.pump()
        check(pair.a.state.phase == CallPhase.ACTIVE && pair.b.state.phase == CallPhase.ACTIVE)
        pair.aLog.clear()
        pair.bLog.clear()
        return pair
    }

    @Test
    fun `should let the polite callee roll back and the impolite caller wait when both restart ICE at once`() = runTest {
        // Given
        val pair = activePair()

        // When: both lose connectivity, and the two renegotiations cross
        pair.a.handle(CallEvent.IceFailed(CallIds.MID_ID))
        pair.b.handle(CallEvent.IceFailed(CallIds.MID_ID))
        pair.pump(deliver = false)
        pair.pump()

        // Then
        val aRenegotiations = pair.sentBy(pair.aLog).filterIsInstance<CallSignal.Renegotiate>()
        val bRenegotiations = pair.sentBy(pair.bLog).filterIsInstance<CallSignal.Renegotiate>()
        assertEquals("the impolite caller sends its own once", listOf(2L), aRenegotiations.map { it.rev })
        assertEquals("the polite callee sends its own again with a new rev", listOf(2L, 3L), bRenegotiations.map { it.rev })
        assertTrue(pair.bLog.filterIsInstance<CallEffect.AnswerRenegotiation>().single().rollback)
        assertTrue(pair.aLog.filterIsInstance<CallEffect.AnswerRenegotiation>().none { it.rollback })
        assertEquals("B answered A's rev 2", listOf(2L), pair.sentBy(pair.bLog).filterIsInstance<CallSignal.Answer>().map { it.rev })
        assertEquals("A answered B's rev 3", listOf(3L), pair.sentBy(pair.aLog).filterIsInstance<CallSignal.Answer>().map { it.rev })
        assertEquals(2, pair.aLog.count { it is CallEffect.ApplyAnswer || it is CallEffect.AnswerRenegotiation })
        assertEquals(CallPhase.RECONNECTING, pair.a.state.phase)
        assertEquals(CallPhase.RECONNECTING, pair.b.state.phase)
    }

    @Test
    fun `should apply a renegotiation from the peer and answer it with its own media, the camera untouched`() = runTest {
        // Given
        val device = CallHarness(this)
        val callId = device.callUntilActive()
        device.take()

        // When
        device.receive(CallSignal.Renegotiate(callId, 7, 2, RenegotiationReason.MEDIA, CallMedia.VIDEO, sdp("theirs2")))
        val answer = device.taken<CallEffect.AnswerRenegotiation>().single()
        device.handle(CallEvent.LocalDescriptionReady(callId, answer.op, sdp("ours2")))

        // Then
        assertEquals(CallMedia.AUDIO, answer.media)
        assertFalse(answer.rollback)
        assertEquals(listOf<CallSignal>(CallSignal.Answer(callId, 2, 2, CallMedia.AUDIO, sdp("ours2"))), device.sent())
        assertEquals(CallMedia.VIDEO, device.state.call?.remoteMedia)
        assertEquals(CallMedia.AUDIO, device.state.call?.localMedia)
        assertTrue(device.effects.none { it is CallEffect.SetCameraEnabled })
    }

    @Test
    fun `should drop a renegotiation whose rev is not above the last one applied`() = runTest {
        // Given
        val device = CallHarness(this)
        val callId = device.callUntilActive()
        device.receive(CallSignal.Renegotiate(callId, 7, 2, RenegotiationReason.MEDIA, CallMedia.AUDIO, sdp("theirs2")))

        // When
        val again = device.receive(CallSignal.Renegotiate(callId, 8, 2, RenegotiationReason.MEDIA, CallMedia.AUDIO, sdp("theirs2")))

        // Then
        assertFalse(again)
    }

    @Test
    fun `should upgrade an audio call to video by renegotiation when the user turns the camera on`() = runTest {
        // Given
        val device = CallHarness(this)
        val callId = device.callUntilActive()
        device.take()

        // When
        device.handle(CallEvent.SetVideo(true))
        val create = device.taken<CallEffect.CreateRenegotiation>().single()
        device.handle(CallEvent.LocalDescriptionReady(callId, create.op, sdp("ours2")))
        val renegotiate = device.sent().single() as CallSignal.Renegotiate
        device.receive(CallSignal.Answer(callId, 9, 2, CallMedia.AUDIO, sdp("theirs2")))

        // Then
        assertEquals(RenegotiationReason.MEDIA, create.reason)
        assertEquals(CallMedia.VIDEO, create.media)
        assertEquals(CallSignal.Renegotiate(callId, 2, 2, RenegotiationReason.MEDIA, CallMedia.VIDEO, sdp("ours2")), renegotiate)
        assertEquals(CallMedia.VIDEO, device.state.call?.localMedia)
        assertEquals(true, device.state.call?.cameraEnabled)
        assertEquals(CallMedia.AUDIO, device.state.call?.remoteMedia)
    }

    @Test
    fun `should add only candidates of the remote ufrag after an ICE restart`() = runTest {
        // Given
        val device = CallHarness(this)
        val callId = device.callUntilActive()
        device.receive(CallSignal.Renegotiate(callId, 7, 2, RenegotiationReason.ICE_RESTART, CallMedia.AUDIO, sdp("fresh")))
        device.take()

        // When
        device.receive(CallSignal.Ice(callId, 8, "theirs", listOf(candidate(1)), complete = false))
        device.receive(CallSignal.Ice(callId, 9, "fresh", listOf(candidate(2)), complete = false))

        // Then
        assertEquals(listOf<CallEffect>(CallEffect.AddRemoteCandidates(callId, "fresh", listOf(candidate(2)), complete = false)), device.take())
    }

    // ICE restarts

    @Test
    fun `should restart ICE after 3 s disconnected and not when it reconnects sooner`() = runTest {
        // Given
        val device = CallHarness(this)
        val callId = device.callUntilActive()
        device.take()

        // When: a blip, then a real disconnect
        device.handle(CallEvent.IceDisconnected(callId))
        device.advance(2_999)
        device.handle(CallEvent.IceConnected(callId))
        device.advance(10_000)
        val afterBlip = device.take()
        device.handle(CallEvent.IceDisconnected(callId))
        device.advance(CallConstants.ICE_DISCONNECTED_RESTART_MS)

        // Then
        assertTrue(afterBlip.none { it is CallEffect.CreateRenegotiation })
        assertEquals(CallPhase.RECONNECTING, device.state.phase)
        assertEquals(RenegotiationReason.ICE_RESTART, device.taken<CallEffect.CreateRenegotiation>().single().reason)
    }

    @Test
    fun `should go active and run the guard again when ICE reconnects`() = runTest {
        // Given
        val device = CallHarness(this)
        val callId = device.callUntilActive()
        device.handle(CallEvent.NetworkChanged)
        device.take()

        // When
        device.handle(CallEvent.IceConnected(callId))

        // Then
        assertEquals(CallPhase.ACTIVE, device.state.phase)
        assertEquals(listOf<CallEffect>(CallEffect.VerifyRelayOnly(callId)), device.take())
    }

    @Test
    fun `should give up with end failed after 30 s without a connection`() = runTest {
        // Given
        val device = CallHarness(this)
        val callId = device.callUntilActive()
        device.handle(CallEvent.IceFailed(callId))
        device.take()

        // When
        device.advance(CallConstants.RECONNECT_GIVE_UP_MS)

        // Then
        assertEquals(CallOutcome.ANSWERED, device.state.ended?.outcome)
        assertEquals(CallFailure.MEDIA, device.state.ended?.failure)
        assertEquals(listOf<CallSignal>(CallSignal.End(callId, 2, CallEndReason.FAILED)), device.sent())
    }

    @Test
    fun `should give up when a fourth restart is due within 60 s of three others`() = runTest {
        // Given
        val device = CallHarness(this)
        val callId = device.callUntilActive()
        var peerSeq = 10L
        repeat(3) {
            device.handle(CallEvent.IceFailed(callId))
            val create = device.taken<CallEffect.CreateRenegotiation>().single()
            device.handle(CallEvent.LocalDescriptionReady(callId, create.op, sdp("ours$it")))
            val renegotiate = device.sent().last() as CallSignal.Renegotiate
            device.receive(CallSignal.Answer(callId, peerSeq++, renegotiate.rev, CallMedia.AUDIO, sdp("theirs$it")))
            device.handle(CallEvent.IceConnected(callId))
            device.advance(5_000)
        }
        device.take()

        // When
        device.handle(CallEvent.IceFailed(callId))

        // Then
        assertEquals(CallPhase.ENDED, device.state.phase)
        assertTrue(device.sent().single() is CallSignal.End)
    }

    @Test
    fun `should absorb a second trigger while a restart is under way`() = runTest {
        // Given
        val device = CallHarness(this)
        val callId = device.callUntilActive()
        device.handle(CallEvent.IceFailed(callId))
        device.take()

        // When
        device.handle(CallEvent.NetworkChanged)
        device.handle(CallEvent.IceFailed(callId))

        // Then
        assertTrue(device.take().none { it is CallEffect.CreateRenegotiation })
        assertEquals(CallPhase.RECONNECTING, device.state.phase)
    }

    // TURN refresh

    @Test
    fun `should refresh TURN at 480 s of its 600 s life, restart ICE onto it and release the old username once connected`() = runTest {
        // Given
        val device = CallHarness(this)
        val callId = device.callUntilActive()
        device.take()

        // When
        device.advance(480_000 - 1)
        val beforeRefresh = device.take()
        device.advance(1)
        val token = device.taken<CallEffect.RequestIceServers>().single().token
        device.handle(CallEvent.IceServersGranted(token, grant("turn-user-2")))
        val onGrant = device.take()
        val phaseDuringRefresh = device.state.phase
        val create = onGrant.filterIsInstance<CallEffect.CreateRenegotiation>().single()
        device.handle(CallEvent.LocalDescriptionReady(callId, create.op, sdp("ours2")))
        val renegotiate = device.sent().single() as CallSignal.Renegotiate
        device.receive(CallSignal.Answer(callId, 9, renegotiate.rev, CallMedia.AUDIO, sdp("theirs2")))
        val beforeConnected = device.take()
        device.handle(CallEvent.IceConnected(callId))
        val onConnected = device.take()
        device.handle(CallEvent.HangUp)

        // Then
        assertTrue(beforeRefresh.isEmpty())
        assertEquals(CallEffect.UpdateIceServers(callId, grant("turn-user-2")), onGrant.first())
        assertEquals(RenegotiationReason.ICE_RESTART, create.reason)
        assertEquals("a planned restart is no reconnect", CallPhase.ACTIVE, phaseDuringRefresh)
        assertTrue(beforeConnected.none { it is CallEffect.ReleaseIceServers })
        assertEquals(listOf(CallEffect.VerifyRelayOnly(callId), CallEffect.ReleaseIceServers("turn-user-1", BOB.ourDid)), onConnected)
        assertEquals(listOf(CallEffect.ReleaseIceServers("turn-user-2", BOB.ourDid)), device.effects.filterIsInstance<CallEffect.ReleaseIceServers>())
    }
}
