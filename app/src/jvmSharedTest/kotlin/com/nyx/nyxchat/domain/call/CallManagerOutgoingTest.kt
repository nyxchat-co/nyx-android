package com.nyx.nyxchat.domain.call

import com.nyx.nyxchat.domain.call.model.CallDirection
import com.nyx.nyxchat.domain.call.model.CallEndReason
import com.nyx.nyxchat.domain.call.model.CallEnded
import com.nyx.nyxchat.domain.call.model.CallFailure
import com.nyx.nyxchat.domain.call.model.CallLogEntry
import com.nyx.nyxchat.domain.call.model.CallMedia
import com.nyx.nyxchat.domain.call.model.CallOutcome
import com.nyx.nyxchat.domain.call.model.CallPhase
import com.nyx.nyxchat.domain.call.model.CallPresentation
import com.nyx.nyxchat.domain.call.model.CallSignal
import com.nyx.nyxchat.domain.call.model.IceServersGrant
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The caller's side of the state machine (`docs/protocols/calls.md`, "State machine"): `PREPARING`, `OFFERED`,
 * `CONNECTING`, `ACTIVE` and how each ends, with half-trickle batching and the
 * buffering of the callee's candidates. Pure JVM on virtual time: the clock is the test
 * scheduler's.
 */
class CallManagerOutgoingTest {

    @Test
    fun `should start no call once the session stopped being usable, though a held close keeps the keys open`() = runTest {
        val device = CallHarness(this)
        device.environment.sessionUsable = false

        assertFalse(device.handle(CallEvent.StartCall(BOB, CallMedia.AUDIO, warned = true)))
        assertEquals(CallPhase.IDLE, device.state.phase)
    }

    private val callId = CallIds.MID_ID

    // PREPARING

    @Test
    fun `should prepare, request a grant and log the call when the user starts a call`() = runTest {
        // Given
        val device = CallHarness(this)

        // When
        val taken = device.handle(CallEvent.StartCall(BOB, CallMedia.VIDEO))

        // Then
        assertTrue(taken)
        assertEquals(CallPhase.PREPARING, device.state.phase)
        assertTrue(device.state.isEngaged)
        val view = requireNotNull(device.state.call)
        assertEquals(callId, view.callId)
        assertEquals(CallDirection.OUTGOING, view.direction)
        assertEquals(CallPresentation.NAMED, view.presentation)
        assertEquals("conv-bob", view.conversationId)
        assertEquals(CallMedia.VIDEO, view.requestedMedia)
        assertEquals(
            listOf(
                CallEffect.LogCall(CallLogEntry(callId, "conv-bob", CallDirection.OUTGOING, CallMedia.VIDEO, CallOutcome.IN_PROGRESS, connected = false)),
                CallEffect.RequestIceServers(1, BOB.ourDid),
            ),
            device.take(),
        )
    }

    @Test
    fun `a call that leaves Tor sends no TURN request until the warning was confirmed, whether it starts, is accepted or is answered from outside`() = runTest {
        data class Case(val mailbox: Boolean, val usesTor: Boolean, val warned: Boolean)
        for (mailbox in listOf(false, true)) {
            for (usesTor in listOf(false, true)) {
                for (warned in listOf(false, true)) {
                    val case = Case(mailbox, usesTor, warned)
                    val peer = BOB.copy(mailbox = mailbox)
                    val needsWarning = mailbox || usesTor
                    val proceeds = !needsWarning || warned
                    fun CallHarness.firstAsk() = effects.filter { it is CallEffect.CheckPack || it is CallEffect.RequestIceServers }.map { it::class }
                    val expected = if (proceeds) listOf(if (mailbox) CallEffect.CheckPack::class else CallEffect.RequestIceServers::class) else emptyList()

                    val caller = CallHarness(this).apply { environment.usesTor = usesTor }
                    assertEquals("$case start", proceeds, caller.handle(CallEvent.StartCall(peer, CallMedia.AUDIO, warned = warned)))
                    assertEquals("$case start", expected, caller.firstAsk())

                    val callee = CallHarness(this).apply { environment.usesTor = usesTor }
                    callee.receive(offer(callId), from = peer)
                    callee.take()
                    assertEquals("$case accept", proceeds, callee.handle(CallEvent.Accept(CallMedia.AUDIO, warned = warned)))
                    assertEquals("$case accept", expected, callee.firstAsk())

                    val system = CallHarness(this).apply { environment.usesTor = usesTor }
                    system.receive(offer(callId), from = peer)
                    system.take()
                    val answered = system.handle(CallEvent.SystemAnswer)
                    assertEquals("$case system", !needsWarning, answered)
                    assertEquals("$case system", needsWarning, system.effects.contains(CallEffect.RaiseFullScreenRing))
                    if (needsWarning) assertEquals("$case system", emptyList<Any>(), system.firstAsk())
                }
            }
        }
    }

    @Test
    fun `a call on a main DID at a level that uses Tor asks for TURN credentials at once, with no pack check and no link hold`() = runTest {
        val device = CallHarness(this).apply { environment.usesTor = true }

        device.handle(CallEvent.StartCall(BOB, CallMedia.AUDIO, warned = true))

        assertEquals(1, device.effects.count { it is CallEffect.RequestIceServers })
        assertTrue(device.effects.none { it is CallEffect.CheckPack })
        assertTrue(device.state.linkHolds.dids.isEmpty())
    }

    @Test
    fun `a mailbox call asks for TURN credentials only after its signals were packed, and ends without asking when they cannot be`() = runTest {
        val mailbox = BOB.copy(mailbox = true)
        val device = CallHarness(this)
        device.handle(CallEvent.StartCall(mailbox, CallMedia.AUDIO, warned = true))
        val check = device.effects.filterIsInstance<CallEffect.CheckPack>().single()
        assertTrue(device.effects.none { it is CallEffect.RequestIceServers })

        device.handle(CallEvent.PackChecked(check.token, packed = true))
        assertEquals(listOf(CallEffect.RequestIceServers(check.token, mailbox.ourDid)), device.effects.filterIsInstance<CallEffect.RequestIceServers>())

        val refused = CallHarness(this)
        refused.handle(CallEvent.StartCall(mailbox, CallMedia.AUDIO, warned = true))
        refused.handle(CallEvent.PackChecked(refused.effects.filterIsInstance<CallEffect.CheckPack>().single().token, packed = false))
        assertTrue(refused.effects.none { it is CallEffect.RequestIceServers })
        assertEquals(CallPhase.ENDED, refused.state.phase)
    }

    @Test
    fun `a normal call asks for TURN credentials at once, with no pack check`() = runTest {
        val device = CallHarness(this)
        device.handle(CallEvent.StartCall(BOB, CallMedia.AUDIO))
        assertTrue(device.effects.none { it is CallEffect.CheckPack })
        assertEquals(1, device.effects.count { it is CallEffect.RequestIceServers })
    }

    @Test
    fun `should refuse a second call when one is not over`() = runTest {
        // Given
        val device = CallHarness(this, ids = listOf(CallIds.MID_ID, CallIds.HIGH_ID))
        device.handle(CallEvent.StartCall(BOB, CallMedia.AUDIO))
        device.take()

        // When
        val taken = device.handle(CallEvent.StartCall(CAROL, CallMedia.AUDIO))

        // Then
        assertFalse(taken)
        assertEquals(callId, device.state.call?.callId)
        assertTrue(device.take().isEmpty())
    }

    @Test
    fun `should refuse to start a call when the keys are closed`() = runTest {
        // Given
        val device = CallHarness(this)
        device.environment.closeKeys()

        // When
        val taken = device.handle(CallEvent.StartCall(BOB, CallMedia.AUDIO))

        // Then
        assertFalse(taken)
        assertEquals(CallPhase.IDLE, device.state.phase)
    }

    @Test
    fun `should create the offer with the grant and relay it when the description is ready`() = runTest {
        // Given
        val device = CallHarness(this)
        device.handle(CallEvent.StartCall(BOB, CallMedia.VIDEO))
        val grant = grant()

        // When
        device.handle(CallEvent.IceServersGranted(device.lastGrantToken(), grant))
        val create = device.effects.filterIsInstance<CallEffect.CreateOffer>().single()
        device.handle(CallEvent.LocalDescriptionReady(callId, create.op, sdp("ours")))

        // Then
        assertEquals(CallMedia.VIDEO, create.media)
        assertTrue(create.cameraEnabled)
        assertEquals(grant, create.grant)
        assertEquals(listOf(CallSignal.Offer(callId, 1, CallMedia.VIDEO, sdp("ours"))), device.sent())
        assertEquals(BOB, device.effects.filterIsInstance<CallEffect.SendSignal>().single().peer)
        assertEquals(CallPhase.OFFERED, device.state.phase)
    }

    @Test
    fun `should create the offer with the camera off when the user turned it off before the grant`() = runTest {
        // Given
        val device = CallHarness(this)
        device.handle(CallEvent.StartCall(BOB, CallMedia.VIDEO))
        val token = device.lastGrantToken()
        check(device.handle(CallEvent.SetVideo(false)))

        // When
        device.handle(CallEvent.IceServersGranted(token, grant()))

        // Then
        val create = device.effects.filterIsInstance<CallEffect.CreateOffer>().single()
        assertEquals(CallMedia.VIDEO, create.media)
        assertFalse(create.cameraEnabled)
        assertTrue(device.effects.none { it is CallEffect.SetCameraEnabled })
        assertEquals(false, device.state.call?.cameraEnabled)
    }

    @Test
    fun `should fail without sending anything when no grant arrives within 10 s`() = runTest {
        // Given
        val device = CallHarness(this)
        device.handle(CallEvent.StartCall(BOB, CallMedia.AUDIO))
        device.take()

        // When
        device.advance(9_999)
        val stillPreparing = device.state.phase
        device.advance(1)

        // Then
        assertEquals(CallPhase.PREPARING, stillPreparing)
        assertEquals(CallPhase.ENDED, device.state.phase)
        assertEquals(CallEnded(CallOutcome.FAILED, null, CallFailure.NO_REPLY), device.state.ended)
        assertTrue(device.sent().isEmpty())
        assertEquals(CallSeenMark.ENDED, device.seen.marks[callId])
        assertFalse(device.state.isEngaged)
    }

    @Test
    fun `should fail without sending anything when the grant is refused`() = runTest {
        // Given
        val device = CallHarness(this)
        device.handle(CallEvent.StartCall(BOB, CallMedia.AUDIO))

        // When
        device.handle(CallEvent.IceServersRefused(device.lastGrantToken(), CallFailure.RATE_LIMITED))

        // Then
        assertEquals(CallEnded(CallOutcome.FAILED, null, CallFailure.RATE_LIMITED), device.state.ended)
        assertTrue(device.sent().isEmpty())
    }

    @Test
    fun `should fail as unavailable when the grant holds no usable TURN URL`() = runTest {
        // Given
        val device = CallHarness(this)
        device.handle(CallEvent.StartCall(BOB, CallMedia.AUDIO))

        // When
        device.handle(CallEvent.IceServersGranted(device.lastGrantToken(), IceServersGrant(emptyList(), 3_600)))

        // Then
        assertEquals(CallEnded(CallOutcome.FAILED, null, CallFailure.UNAVAILABLE), device.state.ended)
        assertTrue(device.effects.none { it is CallEffect.CreateOffer })
    }

    @Test
    fun `should ignore a grant whose token it did not ask with`() = runTest {
        // Given
        val device = CallHarness(this)
        device.handle(CallEvent.StartCall(BOB, CallMedia.AUDIO))

        // When
        val taken = device.handle(CallEvent.IceServersGranted(device.lastGrantToken() + 7, grant()))

        // Then
        assertFalse(taken)
        assertEquals(CallPhase.PREPARING, device.state.phase)
    }

    @Test
    fun `should fail with a media failure when the engine returns an SDP over 32 768 characters`() = runTest {
        // Given
        val device = CallHarness(this)
        device.handle(CallEvent.StartCall(BOB, CallMedia.AUDIO))
        device.handle(CallEvent.IceServersGranted(device.lastGrantToken(), grant()))

        // When
        device.handle(CallEvent.LocalDescriptionReady(callId, device.lastOp(), "v".repeat(CallConstants.MAX_SDP_CHARS + 1)))

        // Then
        assertEquals(CallEnded(CallOutcome.FAILED, null, CallFailure.MEDIA), device.state.ended)
        assertTrue(device.sent().isEmpty())
        assertTrue(device.effects.contains(CallEffect.CloseMedia(callId)))
    }

    @Test
    fun `should ignore a description whose operation is not the one in flight`() = runTest {
        // Given
        val device = CallHarness(this)
        device.handle(CallEvent.StartCall(BOB, CallMedia.AUDIO))
        device.handle(CallEvent.IceServersGranted(device.lastGrantToken(), grant()))

        // When
        val taken = device.handle(CallEvent.LocalDescriptionReady(callId, device.lastOp() + 1, sdp("ours")))

        // Then
        assertFalse(taken)
        assertEquals(CallPhase.PREPARING, device.state.phase)
        assertTrue(device.sent().isEmpty())
    }

    @Test
    fun `should cancel without an end when the user hangs up before the offer went out`() = runTest {
        // Given
        val device = CallHarness(this)
        device.handle(CallEvent.StartCall(BOB, CallMedia.AUDIO))

        // When
        device.handle(CallEvent.HangUp)

        // Then
        assertEquals(CallEnded(CallOutcome.CANCELLED, CallEndReason.CANCELLED, null), device.state.ended)
        assertTrue(device.sent().isEmpty())
    }

    // OFFERED

    @Test
    fun `should end as missed and send end timeout when nobody answers within 60 s`() = runTest {
        // Given
        val device = CallHarness(this)
        device.callUntilOffered()
        device.take()

        // When
        device.advance(CallConstants.CALLER_RING_TIMEOUT_MS - 1)
        val stillOffered = device.state.phase
        device.advance(1)

        // Then
        assertEquals(CallPhase.OFFERED, stillOffered)
        assertEquals(CallEnded(CallOutcome.MISSED, CallEndReason.TIMEOUT, null), device.state.ended)
        assertEquals(
            listOf(
                CallEffect.SendSignal(BOB, CallSignal.End(callId, 2, CallEndReason.TIMEOUT)),
                CallEffect.CloseMedia(callId),
                CallEffect.ReleaseIceServers("turn-user-1", BOB.ourDid),
                CallEffect.LogCall(CallLogEntry(callId, "conv-bob", CallDirection.OUTGOING, CallMedia.AUDIO, CallOutcome.MISSED, connected = false)),
                CallEffect.ReleaseMedia,
            ),
            device.take(),
        )
        assertEquals(CallSeenMark.ENDED, device.seen.marks[callId])
    }

    @Test
    fun `should send end cancelled when the user cancels an offered call`() = runTest {
        // Given
        val device = CallHarness(this)
        device.callUntilOffered()
        device.take()

        // When
        device.handle(CallEvent.HangUp)

        // Then
        assertEquals(listOf(CallSignal.End(callId, 2, CallEndReason.CANCELLED)), device.sent())
        assertEquals(CallOutcome.CANCELLED, device.state.ended?.outcome)
    }

    @Test
    fun `should show ringing when the reserved ringing arrives for our offer`() = runTest {
        // Given
        val device = CallHarness(this)
        device.callUntilOffered()

        // When
        device.receive(CallSignal.Ringing(callId, 1))

        // Then
        assertTrue(device.state.call?.remoteRinging == true)
    }

    @Test
    fun `should end with the callee's reason when the callee declines or is busy`() = runTest {
        for (reason in listOf(CallEndReason.DECLINED, CallEndReason.BUSY)) {
            // Given
            val device = CallHarness(this)
            device.callUntilOffered()
            device.take()

            // When
            device.receive(CallSignal.End(callId, 1, reason))

            // Then
            val outcome = if (reason == CallEndReason.DECLINED) CallOutcome.DECLINED else CallOutcome.BUSY
            assertEquals(CallEnded(outcome, reason, null), device.state.ended)
            assertTrue("nothing is sent back for $reason", device.sent().isEmpty())
        }
    }

    @Test
    fun `should fail and send end cancelled when the offer relay is refused after an attempt that may have been queued`() = runTest {
        // Given
        val device = CallHarness(this)
        val sentOffer = device.callUntilOffered()
        device.take()

        // When
        device.handle(CallEvent.RelayFailed(callId, sentOffer.seq, CallFailure.NOT_CALLABLE, mayHaveBeenQueued = true))

        // Then
        assertEquals(CallEnded(CallOutcome.FAILED, CallEndReason.CANCELLED, CallFailure.NOT_CALLABLE), device.state.ended)
        assertEquals(listOf(CallSignal.End(callId, 2, CallEndReason.CANCELLED)), device.sent())
    }

    @Test
    fun `should fail without an end when the offer relay is refused and was never queued`() = runTest {
        // Given
        val device = CallHarness(this)
        val sentOffer = device.callUntilOffered()
        device.take()

        // When
        device.handle(CallEvent.RelayFailed(callId, sentOffer.seq, CallFailure.NOT_CALLABLE, mayHaveBeenQueued = false))

        // Then
        assertEquals(CallEnded(CallOutcome.FAILED, null, CallFailure.NOT_CALLABLE), device.state.ended)
        assertTrue(device.sent().isEmpty())
    }

    // CONNECTING and ACTIVE

    @Test
    fun `should apply the answer with rev 1 and start the connect timer`() = runTest {
        // Given
        val device = CallHarness(this)
        device.callUntilOffered()
        device.take()

        // When
        val taken = device.receive(CallSignal.Answer(callId, 1, 1, CallMedia.AUDIO, sdp("theirs")))

        // Then
        assertTrue(taken)
        assertEquals(CallPhase.CONNECTING, device.state.phase)
        assertEquals(listOf<CallEffect>(CallEffect.ApplyAnswer(callId, sdp("theirs"))), device.take())
        assertEquals(CallMedia.AUDIO, device.state.call?.remoteMedia)
    }

    @Test
    fun `should drop an answer to a revision it did not offer`() = runTest {
        // Given
        val device = CallHarness(this)
        device.callUntilOffered()

        // When
        val taken = device.receive(CallSignal.Answer(callId, 1, 2, CallMedia.AUDIO, sdp("theirs")))

        // Then
        assertFalse(taken)
        assertEquals(CallPhase.OFFERED, device.state.phase)
    }

    @Test
    fun `should fail and send end failed when ICE does not connect within 20 s`() = runTest {
        // Given
        val device = CallHarness(this)
        device.callUntilOffered()
        device.receive(CallSignal.Answer(callId, 1, 1, CallMedia.AUDIO, sdp("theirs")))
        device.take()

        // When
        device.advance(CallConstants.CONNECT_TIMEOUT_MS)

        // Then
        assertEquals(CallEnded(CallOutcome.FAILED, CallEndReason.FAILED, CallFailure.MEDIA), device.state.ended)
        assertEquals(listOf(CallSignal.End(callId, 2, CallEndReason.FAILED)), device.sent())
    }

    @Test
    fun `should go active and run the relay-only guard when ICE connects`() = runTest {
        // Given
        val device = CallHarness(this)
        device.callUntilOffered()
        device.receive(CallSignal.Answer(callId, 1, 1, CallMedia.AUDIO, sdp("theirs")))
        device.take()

        // When
        device.handle(CallEvent.IceConnected(callId))

        // Then
        assertEquals(CallPhase.ACTIVE, device.state.phase)
        assertEquals(
            listOf(
                CallEffect.LogCall(CallLogEntry(callId, "conv-bob", CallDirection.OUTGOING, CallMedia.AUDIO, CallOutcome.IN_PROGRESS, connected = true)),
                CallEffect.VerifyRelayOnly(callId),
            ),
            device.take(),
        )
        // ACTIVE has no deadline of its own.
        device.advance(10 * 60_000L)
        assertEquals(CallPhase.ACTIVE, device.state.phase)
    }

    @Test
    fun `should hang up an active call with end hangup and file it as answered`() = runTest {
        // Given
        val device = CallHarness(this)
        device.callUntilActive()
        device.take()

        // When
        device.handle(CallEvent.HangUp)

        // Then
        assertEquals(CallEnded(CallOutcome.ANSWERED, CallEndReason.HANGUP, null), device.state.ended)
        assertEquals(listOf(CallSignal.End(callId, 2, CallEndReason.HANGUP)), device.sent())
        assertTrue(device.effects.contains(CallEffect.ReleaseIceServers("turn-user-1", BOB.ourDid)))
    }

    @Test
    fun `should file an answered call when the peer hangs up`() = runTest {
        // Given
        val device = CallHarness(this)
        device.callUntilActive()
        device.take()

        // When
        device.receive(CallSignal.End(callId, 2, CallEndReason.HANGUP))

        // Then
        assertEquals(CallEnded(CallOutcome.ANSWERED, CallEndReason.HANGUP, null), device.state.ended)
        assertTrue(device.sent().isEmpty())
        assertTrue(device.effects.none { it == CallEffect.NotifyMissedCall })
    }

    @Test
    fun `should fail with end failed when the engine reports a media failure`() = runTest {
        // Given
        val device = CallHarness(this)
        device.callUntilActive()
        device.take()

        // When
        device.handle(CallEvent.MediaFailed(callId))

        // Then
        assertEquals(CallEnded(CallOutcome.ANSWERED, CallEndReason.FAILED, CallFailure.MEDIA), device.state.ended)
        assertEquals(listOf(CallSignal.End(callId, 2, CallEndReason.FAILED)), device.sent())
    }

    // half-trickle

    @Test
    fun `should send later local candidates in batches of 16 with complete on the last`() = runTest {
        // Given
        val device = CallHarness(this)
        device.callUntilOffered(ufrag = "ours")
        device.take()
        val candidates = (1..20).map(::candidate) + candidate(99).copy(candidate = "c".repeat(CallConstants.MAX_CANDIDATE_CHARS + 1))

        // When
        device.handle(CallEvent.LocalCandidates(callId, "ours", candidates, complete = true))

        // Then
        val batches = device.sent().filterIsInstance<CallSignal.Ice>()
        assertEquals(listOf(16, 4), batches.map { it.candidates.size })
        assertEquals(listOf(false, true), batches.map { it.complete })
        assertEquals(listOf(2L, 3L), batches.map { it.seq })
        assertTrue(batches.all { it.ufrag == "ours" })
    }

    @Test
    fun `should send an empty complete batch for end of candidates`() = runTest {
        // Given
        val device = CallHarness(this)
        device.callUntilOffered(ufrag = "ours")
        device.take()

        // When
        device.handle(CallEvent.LocalCandidates(callId, "ours", emptyList(), complete = true))

        // Then
        assertEquals(listOf(CallSignal.Ice(callId, 2, "ours", emptyList(), complete = true)), device.sent())
    }

    @Test
    fun `should discard a local batch for a ufrag that is no longer current`() = runTest {
        // Given
        val device = CallHarness(this)
        device.callUntilOffered(ufrag = "ours")
        device.take()

        // When
        val taken = device.handle(CallEvent.LocalCandidates(callId, "old1", listOf(candidate(1)), complete = false))

        // Then
        assertFalse(taken)
        assertTrue(device.sent().isEmpty())
    }

    @Test
    fun `should hold local candidates that arrive before their description and send them after it`() = runTest {
        // Given
        val device = CallHarness(this)
        device.handle(CallEvent.StartCall(BOB, CallMedia.AUDIO))
        device.handle(CallEvent.IceServersGranted(device.lastGrantToken(), grant()))
        val op = device.lastOp()

        // When
        device.handle(CallEvent.LocalCandidates(callId, "ours", listOf(candidate(1)), complete = false))
        val beforeTheOffer = device.sent()
        device.handle(CallEvent.LocalDescriptionReady(callId, op, sdp("ours")))

        // Then
        assertTrue(beforeTheOffer.isEmpty())
        assertEquals(
            listOf(CallSignal.Offer(callId, 1, CallMedia.AUDIO, sdp("ours")), CallSignal.Ice(callId, 2, "ours", listOf(candidate(1)), complete = false)),
            device.sent(),
        )
    }

    @Test
    fun `should hold the callee's candidates until the answer and then add only those of its ufrag`() = runTest {
        // Given
        val device = CallHarness(this)
        device.callUntilOffered()
        device.receive(CallSignal.Ice(callId, 2, "theirs", listOf(candidate(1)), complete = false))
        device.receive(CallSignal.Ice(callId, 3, "stale", listOf(candidate(2)), complete = false))
        val beforeTheAnswer = device.take()

        // When
        device.receive(CallSignal.Answer(callId, 1, 1, CallMedia.AUDIO, sdp("theirs")))
        device.receive(CallSignal.Ice(callId, 4, "theirs", listOf(candidate(3)), complete = true))

        // Then
        assertTrue(beforeTheAnswer.none { it is CallEffect.AddRemoteCandidates })
        assertEquals(
            listOf(
                CallEffect.ApplyAnswer(callId, sdp("theirs")),
                CallEffect.AddRemoteCandidates(callId, "theirs", listOf(candidate(1)), complete = false),
                CallEffect.AddRemoteCandidates(callId, "theirs", listOf(candidate(3)), complete = true),
            ),
            device.take(),
        )
    }

    @Test
    fun `should drop a redelivered ice batch by its seq`() = runTest {
        // Given
        val device = CallHarness(this)
        device.callUntilActive()
        device.take()
        val batch = CallSignal.Ice(callId, 5, "theirs", listOf(candidate(1)), complete = false)

        // When
        val first = device.receive(batch)
        val again = device.receive(batch)

        // Then
        assertTrue(first)
        assertFalse(again)
        assertEquals(1, device.effects.count { it is CallEffect.AddRemoteCandidates })
    }

    @Test
    fun `should take the answer of a contact whose chat is muted, or hidden since we called`() = runTest {
        listOf(BOB.copy(muted = true), BOB.copy(hidden = true)).forEach { bob ->
            // Given
            val device = CallHarness(this)
            device.callUntilOffered()

            // When
            val taken = device.receive(CallSignal.Answer(callId, 1, 1, CallMedia.AUDIO, sdp("theirs")), from = bob)

            // Then
            assertTrue(taken)
        }
    }

    @Test
    fun `should drop a signal for our call that comes from another peer`() = runTest {
        // Given
        val device = CallHarness(this)
        device.callUntilOffered()

        // When
        val taken = device.receive(CallSignal.Answer(callId, 1, 1, CallMedia.AUDIO, sdp("theirs")), from = CAROL)

        // Then
        assertFalse(taken)
        assertEquals(CallPhase.OFFERED, device.state.phase)
        assertNull(device.state.call?.remoteMedia)
    }

    // ring dismiss

    @Test
    fun `a dismissed offer ends the unanswered call exactly as a ring timeout does, never as a decline, and only once`() = runTest {
        for (ringing in listOf(false, true)) {
            // Given
            val timedOut = CallHarness(this)
            val dismissed = CallHarness(this)
            for (device in listOf(timedOut, dismissed)) {
                device.callUntilOffered()
                if (ringing) device.receive(CallSignal.Ringing(callId, 1))
                device.take()
            }

            // When
            assertTrue(dismissed.handle(CallEvent.RingDismissed(callId)))
            val again = dismissed.handle(CallEvent.RingDismissed(callId))
            val atOnce = dismissed.take()
            val endedAtOnce = dismissed.state.ended
            timedOut.advance(CallConstants.CALLER_RING_TIMEOUT_MS)

            // Then
            assertFalse(again)
            assertEquals(timedOut.state.ended, endedAtOnce)
            assertEquals(CallOutcome.MISSED, endedAtOnce?.outcome)
            assertEquals(timedOut.take(), atOnce)
            assertEquals(listOf(CallEndReason.TIMEOUT), atOnce.filterIsInstance<CallEffect.SendSignal>().map { (it.signal as CallSignal.End).reason })
        }
    }

    @Test
    fun `a dismiss that names no unanswered call of ours is dropped`() = runTest {
        // Given
        val preparing = CallHarness(this)
        preparing.handle(CallEvent.StartCall(BOB, CallMedia.AUDIO))
        val another = CallHarness(this)
        another.callUntilOffered()
        val answered = CallHarness(this)
        answered.callUntilOffered()
        answered.receive(CallSignal.Answer(callId, 1, 1, CallMedia.AUDIO, sdp("theirs")))
        val incoming = CallHarness(this)
        incoming.receive(offer(callId))

        for ((device, id) in listOf(preparing to callId, another to CallIds.OTHER_ID, answered to callId, incoming to callId)) {
            val before = device.state.phase
            device.take()

            // When
            val taken = device.handle(CallEvent.RingDismissed(id))

            // Then
            assertFalse("$before", taken)
            assertEquals(before, device.state.phase)
            assertTrue("$before", device.take().isEmpty())
        }
    }
}
