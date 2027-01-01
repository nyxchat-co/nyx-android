package com.nyx.nyxchat.domain.call

import com.nyx.nyxchat.domain.call.model.AnswerIntent
import com.nyx.nyxchat.domain.call.model.CallDirection
import com.nyx.nyxchat.domain.call.model.CallEndReason
import com.nyx.nyxchat.domain.call.model.CallEnded
import com.nyx.nyxchat.domain.call.model.CallFailure
import com.nyx.nyxchat.domain.call.model.CallId
import com.nyx.nyxchat.domain.call.model.CallLogEntry
import com.nyx.nyxchat.domain.call.model.CallMedia
import com.nyx.nyxchat.domain.call.model.CallOutcome
import com.nyx.nyxchat.domain.call.model.CallPeer
import com.nyx.nyxchat.domain.call.model.CallPhase
import com.nyx.nyxchat.domain.call.model.CallPresentation
import com.nyx.nyxchat.domain.call.model.CallSignal
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The callee's side (`docs/protocols/calls.md`, "State machine") for offers that arrive over a live socket: the ring
 * and its presentation, what the callee withholds before accept, the freshness and dedupe rules,
 * call waiting and the device-side ring limit. Pure JVM on virtual time.
 */
class CallManagerIncomingTest {

    private val callId = CallIds.MID_ID

    // the ring

    @Test
    fun `should ring named with the requested media when a fresh offer arrives while unlocked`() = runTest {
        // Given
        val device = CallHarness(this)

        // When
        val taken = device.receive(offer(callId, CallMedia.VIDEO), ageMs = 1_840)

        // Then
        assertTrue(taken)
        assertEquals(CallPhase.RINGING, device.state.phase)
        assertFalse("ringing is not engaged", device.state.isEngaged)
        val view = requireNotNull(device.state.call)
        assertEquals(CallPresentation.NAMED, view.presentation)
        assertEquals(CallDirection.INCOMING, view.direction)
        assertEquals("conv-bob", view.conversationId)
        assertEquals(CallMedia.VIDEO, view.requestedMedia)
        assertEquals(CallSeenMark.SEEN, device.seen.marks[callId])
        assertEquals(
            listOf<CallEffect>(CallEffect.LogCall(CallLogEntry(callId, "conv-bob", CallDirection.INCOMING, CallMedia.VIDEO, CallOutcome.IN_PROGRESS, connected = false))),
            device.take(),
        )
    }

    @Test
    fun `should ring with sound only for a peer that is not muted`() = runTest {
        for (muted in listOf(false, true)) {
            // Given
            val device = CallHarness(this)

            // When
            device.receive(offer(callId), from = BOB.copy(muted = muted))

            // Then
            assertTrue("muted=$muted", device.state.ringsHere)
            assertEquals("muted=$muted", !muted, device.state.ringsWithSound)
        }
    }

    @Test
    fun `should notify a missed call only for a peer that is not muted, and log it either way`() = runTest {
        for (muted in listOf(false, true)) {
            // Given
            val device = CallHarness(this)
            device.receive(offer(callId), from = BOB.copy(muted = muted))
            device.take()

            // When - the caller gives up while it rings
            device.receive(CallSignal.End(callId, 2, CallEndReason.CANCELLED), from = BOB.copy(muted = muted))

            // Then
            val effects = device.take()
            assertEquals("muted=$muted", !muted, effects.any { it is CallEffect.NotifyMissedCall })
            assertTrue("muted=$muted", effects.any { it is CallEffect.LogCall })
        }
    }

    @Test
    fun `should ring generic, without the conversation or the media, while the keyguard or the session is locked`() = runTest {
        for (locked in listOf("keyguard", "session")) {
            // Given
            val device = CallHarness(this)
            if (locked == "keyguard") device.environment.keyguardLocked = true else device.environment.sessionUsable = false

            // When
            device.receive(offer(callId, CallMedia.VIDEO))

            // Then
            val view = requireNotNull(device.state.call)
            assertEquals(locked, CallPresentation.GENERIC, view.presentation)
            assertNull(locked, view.conversationId)
            assertNull(locked, view.requestedMedia)
            assertNull(locked, view.localMedia)
            assertNull(locked, view.cameraEnabled)
        }
    }

    @Test
    fun `should name the ring once the keyguard unlocks`() = runTest {
        // Given
        val device = CallHarness(this)
        device.environment.keyguardLocked = true
        device.receive(offer(callId))

        // When
        device.environment.keyguardLocked = false
        device.handle(CallEvent.LockStateChanged)

        // Then
        assertEquals(CallPresentation.NAMED, device.state.call?.presentation)
    }

    @Test
    fun `should send nothing, request no grant and create no media before the user accepts`() = runTest {
        // Given
        val device = CallHarness(this)

        // When: everything the caller may send while it rings, then the ring runs out
        device.receive(offer(callId, CallMedia.VIDEO))
        device.receive(CallSignal.Ice(callId, 2, "peer", listOf(candidate(1)), complete = false))
        device.receive(CallSignal.Ringing(callId, 3))
        device.handle(CallEvent.LocalCandidates(callId, "x123", listOf(candidate(2)), complete = false))
        device.handle(CallEvent.SetVideo(true))
        device.advance(CallConstants.ANSWERABLE_OFFER_AGE_MS)

        // Then
        val allowed = setOf(CallEffect.LogCall::class, CallEffect.NotifyMissedCall::class)
        assertEquals(emptyList<CallEffect>(), device.effects.filter { it::class !in allowed })
    }

    @Test
    fun `a call back that takes a kept offer asks for the IP once and shows the camera as it runs`() = runTest {
        class Row(val theirs: CallMedia, val ours: CallMedia, val camera: Boolean)
        val mailbox = BOB.copy(mailbox = true)
        for (row in listOf(Row(CallMedia.VIDEO, CallMedia.VIDEO, true), Row(CallMedia.AUDIO, CallMedia.VIDEO, false), Row(CallMedia.VIDEO, CallMedia.AUDIO, false))) {
            val case = "their ${row.theirs}, our ${row.ours}"
            // Given their declined call
            val device = CallHarness(this)
            device.receive(offer(CallIds.LOW_ID, row.theirs), from = mailbox)
            device.handle(CallEvent.Decline)
            device.take()

            // When the person calls back, past the warning
            check(device.handle(CallEvent.StartCall(mailbox, row.ours, warned = true)))
            device.effects.filterIsInstance<CallEffect.CheckPack>().lastOrNull()?.let { device.handle(CallEvent.PackChecked(it.token, packed = true)) }
            device.handle(CallEvent.IceServersGranted(device.lastGrantToken(), grant()))

            // Then nothing asks about the address again
            assertEquals(case, CallPhase.ACCEPTING, device.state.phase)
            assertFalse(case, device.state.asksAddress)
            assertTrue(case, device.effects.none { it == CallEffect.RaiseFullScreenRing })
            // and the screen says what the camera does
            assertEquals(case, row.camera, device.state.call?.cameraEnabled)
            assertEquals(case, row.camera, device.effects.filterIsInstance<CallEffect.CreateAnswer>().single().cameraEnabled)
        }
    }

    @Test
    fun `no candidate of this phone leaves before the answer does`() = runTest {
        // Given an answer being made, and a candidate the engine gathered for it already
        val device = CallHarness(this)
        device.receive(offer(callId))
        device.handle(CallEvent.Accept(CallMedia.AUDIO))
        device.handle(CallEvent.IceServersGranted(device.lastGrantToken(), grant()))
        device.handle(CallEvent.LocalCandidates(callId, "ours", listOf(candidate(1)), complete = false))
        assertEquals(emptyList<CallSignal>(), device.sent())

        // When
        device.handle(CallEvent.LocalDescriptionReady(callId, device.lastOp(), sdp("ours")))

        // Then
        assertEquals(listOf(CallSignal.Answer::class, CallSignal.Ice::class), device.sent().map { it::class })
        // and the sender knows which answer an `end` has to stay behind
        assertEquals(listOf(true, false), device.effects.filterIsInstance<CallEffect.SendSignal>().map { it.answersRing })
    }

    @Test
    fun `should ring until receipt plus 50 000 minus age_ms and then file a missed call with a notification`() = runTest {
        // Given
        val device = CallHarness(this)
        device.receive(offer(callId), ageMs = 20_000)
        device.advance(CallConstants.QUEUED_OFFER_HOLD_MS)
        device.take()

        // When
        device.advance(28_499)
        val stillRinging = device.state.phase
        device.advance(1)

        // Then
        assertEquals(CallPhase.RINGING, stillRinging)
        assertEquals(CallEnded(CallOutcome.MISSED, null, null), device.state.ended)
        assertEquals(
            listOf(
                CallEffect.LogCall(CallLogEntry(callId, "conv-bob", CallDirection.INCOMING, CallMedia.AUDIO, CallOutcome.MISSED, connected = false)),
                CallEffect.NotifyMissedCall(callId),
            ),
            device.take(),
        )
        assertEquals(CallSeenMark.ENDED, device.seen.marks[callId])
    }

    @Test
    fun `should file a missed call when the caller cancels while it rings`() = runTest {
        for (reason in listOf(CallEndReason.CANCELLED, CallEndReason.TIMEOUT, CallEndReason.GLARE)) {
            // Given
            val device = CallHarness(this)
            device.receive(offer(callId))
            device.take()

            // When
            device.receive(CallSignal.End(callId, 2, reason))

            // Then
            assertEquals(CallEnded(CallOutcome.MISSED, reason, null), device.state.ended)
            assertTrue(device.take().any { it is CallEffect.NotifyMissedCall })
        }
    }

    @Test
    fun `should stop ringing quietly when another device of ours took the call, with no missed call and no log row`() = runTest {
        // Given
        val device = CallHarness(this)
        device.receive(offer(callId))
        device.take()

        // When
        device.receive(CallSignal.End(callId, 2, CallEndReason.ELSEWHERE))

        // Then
        assertEquals(CallPhase.ENDED, device.state.phase)
        val effects = device.take()
        assertFalse(effects.any { it is CallEffect.NotifyMissedCall })
        assertTrue(effects.none { it is CallEffect.LogCall })
        assertEquals(CallSeenMark.ENDED, device.seen.marks[callId])
    }

    @Test
    fun `should file no missed call for an offer that comes after an end from elsewhere`() = runTest {
        // Given
        val device = CallHarness(this)
        device.receive(CallSignal.End(callId, 2, CallEndReason.ELSEWHERE))
        device.take()

        // When
        val taken = device.receive(offer(callId))

        // Then
        assertFalse(taken)
        assertEquals(emptyList<CallEffect>(), device.take())
    }

    // accept and decline

    @Test
    fun `should answer only after accept, with audio when the user accepts a video offer with audio`() = runTest {
        // Given
        val device = CallHarness(this)
        device.receive(offer(callId, CallMedia.VIDEO, ufrag = "peer"))
        device.receive(CallSignal.Ice(callId, 2, "peer", listOf(candidate(1)), complete = false))
        device.take()

        // When
        device.handle(CallEvent.Accept(CallMedia.AUDIO))
        val afterAccept = device.take()
        device.handle(CallEvent.IceServersGranted(1, grant()))
        val afterGrant = device.take()
        val op = (afterGrant.first() as CallEffect.CreateAnswer).op
        device.handle(CallEvent.LocalDescriptionReady(callId, op, sdp("ours")))
        val answer = device.sent().single() as CallSignal.Answer

        // Then
        assertTrue(device.state.isEngaged)
        assertEquals(listOf<CallEffect>(CallEffect.RequestIceServers(1, BOB.ourDid)), afterAccept)
        assertEquals(
            listOf(
                CallEffect.CreateAnswer(callId, op, sdp("peer"), CallMedia.AUDIO, cameraEnabled = false, grant()),
                CallEffect.AddRemoteCandidates(callId, "peer", listOf(candidate(1)), complete = false),
            ),
            afterGrant,
        )
        assertEquals(CallSignal.Answer(callId, 1, 1, CallMedia.AUDIO, sdp("ours")), answer)
        assertEquals(CallPhase.ACCEPTING, device.state.phase)
    }

    @Test
    fun `should connect once the answer's relay is acknowledged and go active on ICE`() = runTest {
        // Given
        val device = CallHarness(this)

        // When
        device.answerUntilActive(callId)

        // Then
        assertEquals(CallPhase.ACTIVE, device.state.phase)
        assertTrue(device.effects.contains(CallEffect.VerifyRelayOnly(callId)))
        assertTrue(device.effects.contains(CallEffect.LogCall(CallLogEntry(callId, "conv-bob", CallDirection.INCOMING, CallMedia.AUDIO, CallOutcome.IN_PROGRESS, connected = true))))
    }

    @Test
    fun `should refuse to accept while the ring is generic`() = runTest {
        // Given
        val device = CallHarness(this)
        device.environment.keyguardLocked = true
        device.receive(offer(callId))
        device.take()

        // When
        val taken = device.handle(CallEvent.Accept(CallMedia.AUDIO))

        // Then
        assertFalse(taken)
        assertEquals(CallPhase.RINGING, device.state.phase)
        assertTrue(device.take().isEmpty())
    }

    @Test
    fun `should answer a named ring at once with audio when Answer is tapped on the notification`() = runTest {
        // Given
        val device = CallHarness(this)
        device.receive(offer(callId, CallMedia.VIDEO))
        device.take()

        // When
        val taken = device.handle(CallEvent.AnswerTapped)

        // Then
        assertTrue(taken)
        assertFalse(device.state.pinRequested)
        assertEquals(CallPhase.ACCEPTING, device.state.phase)
        assertEquals(CallMedia.AUDIO, device.state.call?.localMedia)
    }

    @Test
    fun `should answer the call with audio when the PIN that Answer asked for is correct, over the locked keyguard`() = runTest {
        // Given
        val device = CallHarness(this)
        device.environment.keyguardLocked = true
        device.receive(offer(callId, CallMedia.VIDEO))

        // When
        device.handle(CallEvent.AnswerTapped)
        val pinRequested = device.state.pinRequested
        device.take()
        device.handle(CallEvent.PinVerified)

        // Then
        assertTrue(pinRequested)
        assertFalse(device.state.pinRequested)
        assertEquals("the tap on Answer was the consent", CallPhase.ACCEPTING, device.state.phase)
        assertEquals(CallPresentation.NAMED, device.state.call?.presentation)
        assertEquals(CallMedia.AUDIO, device.state.call?.localMedia)
        assertEquals(1, device.take().filterIsInstance<CallEffect.RequestIceServers>().size)
    }

    @Test
    fun `the PIN pad of an answered ring stays for as long as its caller rings`() = runTest {
        for ((pinAtMs, phase) in listOf(50_000L to CallPhase.ACCEPTING, 59_999L to CallPhase.ACCEPTING, 60_000L to CallPhase.ENDED)) {
            val device = CallHarness(this)
            device.environment.keyguardLocked = true
            device.receive(offer(callId))
            device.handle(CallEvent.AnswerTapped)

            device.advance(pinAtMs)
            device.handle(CallEvent.PinVerified)

            assertEquals("PIN after $pinAtMs ms", phase, device.state.phase)
        }
    }

    @Test
    fun `should keep a ring named and unanswered while the microphone is not granted, and answer it once it is`() = runTest {
        val answers = mapOf<String, suspend CallHarness.() -> Unit>(
            "Answer on a named ring" to { handle(CallEvent.AnswerTapped) },
            "a system answer" to { handle(CallEvent.SystemAnswer) },
            "Answer, then the PIN" to {
                environment.keyguardLocked = true
                handle(CallEvent.LockStateChanged)
                handle(CallEvent.AnswerTapped)
                handle(CallEvent.PinVerified)
            },
        )
        answers.forEach { (path, answer) ->
            // Given
            val device = CallHarness(this)
            device.environment.microphoneGranted = false
            device.receive(offer(callId))
            device.take()

            // When
            device.answer()

            // Then
            assertEquals(path, CallPhase.RINGING, device.state.phase)
            assertEquals(path, CallPresentation.NAMED, device.state.call?.presentation)
            assertFalse(path, device.state.pinRequested)
            assertEquals(path, listOf<CallEffect>(CallEffect.RaiseFullScreenRing), device.take() - CallEffect.MissGroupRings)

            // When - the named ring asked for it
            device.environment.microphoneGranted = true
            device.handle(CallEvent.Accept(CallMedia.AUDIO, callId = callId))

            // Then
            assertEquals(path, CallPhase.ACCEPTING, device.state.phase)
        }
    }

    @Test
    fun `should leave Accept a separate tap when the PIN was entered without tapping Answer`() = runTest {
        // Given a generic ring whose screen was opened from a notification
        val device = CallHarness(this)
        device.environment.keyguardLocked = true
        device.receive(offer(callId, CallMedia.VIDEO))
        device.take()

        // When
        device.handle(CallEvent.PinVerified)

        // Then
        assertEquals(CallPhase.RINGING, device.state.phase)
        assertEquals(CallPresentation.NAMED, device.state.call?.presentation)
        assertEquals(CallMedia.VIDEO, device.state.call?.requestedMedia)
        assertTrue(device.take().isEmpty())
        assertTrue("accepting is a separate tap", device.handle(CallEvent.Accept(CallMedia.VIDEO)))
    }

    @Test
    fun `should not answer a call that was not the one the person answered`() = runTest {
        // Given
        val device = CallHarness(this)
        device.receive(offer(callId, CallMedia.AUDIO, ufrag = "peer"))
        device.take()

        // When
        val answeredOther = device.handle(CallEvent.Accept(CallMedia.AUDIO, warned = true, callId = CallIds.OTHER_ID))

        // Then
        assertFalse("a consent given for another call does not answer this one", answeredOther)
        assertEquals(CallPhase.RINGING, device.state.phase)
        assertTrue(device.take().isEmpty())
        assertTrue(device.handle(CallEvent.Accept(CallMedia.AUDIO, callId = callId)))
    }

    @Test
    fun `should turn the ring generic again when the app locks`() = runTest {
        // Given
        val device = CallHarness(this)
        device.environment.keyguardLocked = true
        device.receive(offer(callId))
        device.handle(CallEvent.PinVerified)

        // When
        device.environment.sessionUsable = false
        device.handle(CallEvent.AppLocked)

        // Then
        assertEquals(CallPresentation.GENERIC, device.state.call?.presentation)
    }

    // a declined call

    @Test
    fun `a declined call tells its caller nothing, however it was declined`() = runTest {
        class Row(val case: String, val declined: CallId = callId, val steps: suspend CallHarness.() -> Unit)
        listOf(
            Row("Decline on the ring") {
                receive(offer(callId))
                handle(CallEvent.Decline)
            },
            Row("a refusal from a car or a headset, which hangs up") {
                receive(offer(callId))
                handle(CallEvent.HangUp)
            },
            Row("a hang-up after Answer, before the TURN servers") {
                receive(offer(callId))
                handle(CallEvent.Accept(CallMedia.AUDIO))
                handle(CallEvent.HangUp)
            },
            Row("a hang-up after Answer, while the answer is made") {
                receive(offer(callId))
                handle(CallEvent.Accept(CallMedia.AUDIO))
                handle(CallEvent.IceServersGranted(lastGrantToken(), grant()))
                handle(CallEvent.HangUp)
            },
            Row("Decline of a second caller", CallIds.OTHER_ID) {
                answerUntilActive(callId)
                receive(offer(CallIds.OTHER_ID), from = CAROL)
                handle(CallEvent.DeclineWaiting)
            },
            Row("an Answer to a second caller over the ring") {
                receive(offer(callId))
                receive(offer(CallIds.OTHER_ID), from = CAROL)
                check(handle(CallEvent.EndAndAnswerWaiting(CallIds.OTHER_ID, warned = false)))
            },
        ).forEach { row ->
            val device = CallHarness(this)

            row.steps(device)
            device.advance(CallConstants.OFFER_TTL_MS)

            val told = device.sent().filter { it.callId == row.declined && it !is CallSignal.Answer }
            assertEquals(row.case, emptyList<CallSignal>(), told)
            assertEquals(row.case, CallOutcome.DECLINED, device.effects.filterIsInstance<CallEffect.LogCall>().last { it.entry.callId == row.declined }.entry.outcome)
            assertTrue(row.case, device.effects.none { it is CallEffect.NotifyMissedCall })
        }
    }

    @Test
    fun `nothing of a declined call rings again or is told as missed`() = runTest {
        // Given a named ring a ring wake belongs to, declined
        val device = CallHarness(this)
        device.receive(offer(callId), ringId = 7)
        device.handle(CallEvent.Decline)
        device.take()

        // When the offer, the wake, a candidate and the caller's end still arrive
        device.receive(offer(callId), ringId = 7)
        device.handle(CallEvent.RingWake(sentTimeMs = 1_700_000_000_000, networkNowMs = 1_700_000_002_000, ringId = 7))
        device.receive(CallSignal.Ice(callId, 3, "peer", listOf(candidate(1)), complete = false))
        device.receive(CallSignal.End(callId, 4, CallEndReason.TIMEOUT))
        device.advance(CallConstants.OFFER_TTL_MS)

        // Then
        assertTrue(device.state.phase.isIdle)
        assertEquals(emptyList<CallEffect>(), device.take().filter { it is CallEffect.NotifyMissedCall || it is CallEffect.SendSignal || it is CallEffect.LogCall })
    }

    @Test
    fun `a call back to a caller who still rings after a decline meets their offer`() = runTest {
        class Row(
            val case: String,
            val answers: Boolean,
            val theirs: CallId = CallIds.LOW_ID,
            val callAfterMs: Long = 1_000,
            val meanwhile: suspend CallHarness.() -> Unit = {},
            val decline: suspend CallHarness.(CallId) -> Unit = { theirs ->
                receive(offer(theirs))
                receive(CallSignal.Ice(theirs, 2, "peer", listOf(candidate(1)), complete = false))
                handle(CallEvent.Decline)
            },
        )
        val rows = listOf(
            Row("their id wins", answers = true),
            Row("ours wins", answers = false, theirs = CallIds.HIGH_ID),
            Row("declined as a second caller", answers = true) { theirs ->
                answerUntilActive(CallIds.OTHER_ID, CAROL)
                receive(offer(theirs))
                receive(CallSignal.Ice(theirs, 2, "peer", listOf(candidate(1)), complete = false))
                handle(CallEvent.DeclineWaiting)
                handle(CallEvent.HangUp)
            },
            Row("hung up after Answer, the engine holding their candidate", answers = true) { theirs ->
                receive(offer(theirs))
                receive(CallSignal.Ice(theirs, 2, "peer", listOf(candidate(1)), complete = false))
                handle(CallEvent.Accept(CallMedia.AUDIO))
                handle(CallEvent.IceServersGranted(lastGrantToken(), grant()))
                handle(CallEvent.HangUp)
            },
            Row("they called again since, as a second caller", answers = false, meanwhile = {
                answerUntilActive(CallIds.OTHER_ID, CAROL)
                receive(offer(CallIds.FOURTH_ID))
                receive(CallSignal.End(CallIds.FOURTH_ID, 3, CallEndReason.CANCELLED))
                handle(CallEvent.HangUp)
            }),
            Row("another caller declined since", answers = true, meanwhile = {
                receive(offer(CallIds.OTHER_ID), from = CAROL)
                handle(CallEvent.Decline)
            }),
            Row("past their ring", answers = false, callAfterMs = CallConstants.OFFER_TTL_MS),
            Row("they gave up", answers = false, meanwhile = { receive(CallSignal.End(CallIds.LOW_ID, 3, CallEndReason.CANCELLED)) }),
            Row("the session closed", answers = false, meanwhile = { handle(CallEvent.SessionClosed) }),
            Row("the app locked", answers = false, meanwhile = { handle(CallEvent.AppLocked) }),
        )
        for (row in rows) {
            // Given
            val device = CallHarness(this)
            row.decline(device, row.theirs)
            device.receive(CallSignal.Ice(row.theirs, 4, "peer", listOf(candidate(2)), complete = false))
            row.meanwhile(device)
            device.advance(row.callAfterMs)
            device.take()

            // When
            check(device.handle(CallEvent.StartCall(BOB, CallMedia.AUDIO))) { row.case }

            // Then
            assertEquals(row.case, if (row.answers) CallPhase.ACCEPTING else CallPhase.PREPARING, device.state.phase)
            if (!row.answers) continue
            assertEquals(row.case, row.theirs, device.state.call?.callId)
            device.handle(CallEvent.IceServersGranted(device.lastGrantToken(), grant()))
            device.handle(CallEvent.LocalDescriptionReady(row.theirs, device.lastOp(), sdp("ours")))
            assertEquals("${row.case}: only the answer goes out", listOf(row.theirs), device.sent().filterIsInstance<CallSignal.Answer>().map { it.callId })
            assertEquals(row.case, emptyList<CallSignal>(), device.sent().filter { it.callId == row.theirs && it !is CallSignal.Answer })
            val added = device.effects.filterIsInstance<CallEffect.AddRemoteCandidates>().flatMap { it.candidates }
            assertEquals("${row.case}: the candidates from both sides of the decline", listOf(candidate(1), candidate(2)), added)
        }
    }

    @Test
    fun `a call that fails before its answer goes out tells its caller nothing`() = runTest {
        val failures = listOf<Pair<String, suspend CallHarness.() -> Unit>>(
            "no answer made in time" to { advance(CallConstants.ANSWERABLE_OFFER_AGE_MS + 10_000) },
            "TURN servers refused" to { handle(CallEvent.IceServersRefused(lastGrantToken(), CallFailure.UNAVAILABLE)) },
            "the media fails while the answer is made" to {
                handle(CallEvent.IceServersGranted(lastGrantToken(), grant()))
                handle(CallEvent.MediaFailed(callId))
            },
            "the caller offers again" to { receive(offer(CallIds.OTHER_ID)) },
        )
        for ((case, fail) in failures) {
            // Given
            val device = CallHarness(this)
            device.receive(offer(callId))
            device.handle(CallEvent.Accept(CallMedia.AUDIO))

            // When
            device.fail()

            // Then
            assertEquals(case, emptyList<CallSignal>(), device.sent())
            val row = device.effects.filterIsInstance<CallEffect.LogCall>().last { it.entry.callId == callId }.entry
            assertEquals(case, CallOutcome.FAILED, row.outcome)
        }
    }

    @Test
    fun `a call that fails while the relay has not taken its answer says nothing, a hang-up does`() = runTest {
        class Row(val case: String, val told: List<CallEndReason>, val end: suspend CallHarness.() -> Unit)
        val rows = listOf(
            Row("no word from the relay", emptyList()) { handle(CallEvent.RelayFailed(callId, 1, CallFailure.NO_REPLY, mayHaveBeenQueued = true)) },
            Row("refused", emptyList()) { handle(CallEvent.RelayFailed(callId, 1, CallFailure.UNAVAILABLE, mayHaveBeenQueued = false)) },
            Row("no ack in time", emptyList()) { advance(CallConstants.ANSWERABLE_OFFER_AGE_MS + CallConstants.CALLER_RING_TIMEOUT_MS) },
            Row("the media fails", emptyList()) { handle(CallEvent.MediaFailed(callId)) },
            Row("the caller offers again", emptyList()) { receive(offer(CallIds.OTHER_ID)) },
            Row("hung up", listOf(CallEndReason.HANGUP)) { handle(CallEvent.HangUp) },
        )
        for (row in rows) {
            // Given an answer handed to the relay
            val device = CallHarness(this)
            device.receive(offer(callId))
            device.handle(CallEvent.Accept(CallMedia.AUDIO))
            device.handle(CallEvent.IceServersGranted(device.lastGrantToken(), grant()))
            device.handle(CallEvent.LocalDescriptionReady(callId, device.lastOp(), sdp("ours")))

            // When
            row.end(device)

            // Then
            assertEquals(row.case, row.told, device.sent().filterIsInstance<CallSignal.End>().map { it.reason })
        }
    }

    @Test
    fun `no offer and no candidate stays in memory with a call that is over`() = runTest {
        fun CallManager.ended(): List<CallRecord> {
            fun field(name: String): Any? = CallManager::class.java.getDeclaredField(name).apply { isAccessible = true }.get(this)
            return listOfNotNull(field("endedRecord") as CallRecord?) + (field("lingering") as Collection<*>).filterIsInstance<CallRecord>()
        }
        val theirs = CallSignal.Ice(callId, 2, "peer", listOf(candidate(1)), complete = false)
        val overs = listOf<Pair<String, suspend CallHarness.() -> Unit>>(
            "declined" to { handle(CallEvent.Decline) },
            "declined as a second caller" to {
                handle(CallEvent.DeclineWaiting)
            },
        )
        for ((case, over) in overs) {
            val device = CallHarness(this)
            if (case != "declined") device.answerUntilActive(CallIds.OTHER_ID, CAROL)
            device.receive(offer(callId))
            device.receive(theirs)

            device.over()

            val records = device.manager.ended().filter { it.callId == callId }
            check(records.isNotEmpty()) { case }
            assertTrue(case, records.all { it.offerSdp == null && it.callerIce.isEmpty() && it.remoteIceBuffer.isEmpty() })
        }

        // Nor with the one that is on: the caller's candidates were only kept for a decline
        val device = CallHarness(this)
        device.receive(offer(callId))
        device.receive(theirs)
        device.handle(CallEvent.Accept(CallMedia.AUDIO))
        device.handle(CallEvent.IceServersGranted(device.lastGrantToken(), grant()))
        device.handle(CallEvent.LocalDescriptionReady(callId, device.lastOp(), sdp("ours")))
        val current = CallManager::class.java.getDeclaredField("current").apply { isAccessible = true }.get(device.manager) as CallRecord
        assertEquals(emptyList<CallSignal.Ice>(), current.callerIce)
    }

    @Test
    fun `should answer a system answer only on a named ring and raise the full-screen ring otherwise`() = runTest {
        // Given
        val named = CallHarness(this)
        named.receive(offer(callId, CallMedia.VIDEO))
        val generic = CallHarness(this)
        generic.environment.keyguardLocked = true
        generic.receive(offer(callId))
        generic.take()

        // When
        val answered = named.handle(CallEvent.SystemAnswer)
        val refused = generic.handle(CallEvent.SystemAnswer)

        // Then
        assertTrue(answered)
        assertEquals(CallPhase.ACCEPTING, named.state.phase)
        assertEquals(CallMedia.AUDIO, named.state.call?.localMedia)
        assertFalse(refused)
        assertEquals(CallPhase.RINGING, generic.state.phase)
        assertEquals(listOf<CallEffect>(CallEffect.RaiseFullScreenRing), generic.take())
    }

    // freshness and dedupe

    @Test
    fun `should file an offer of age 50 000 as missed without a ring and hold one of 49 999 until its deadline`() = runTest {
        // Given
        val stale = CallHarness(this)
        val fresh = CallHarness(this)

        // When
        stale.receive(offer(callId), ageMs = 50_000)
        fresh.receive(offer(callId), ageMs = 49_999)

        // Then
        assertEquals(CallPhase.IDLE, stale.state.phase)
        assertEquals(
            listOf(
                CallEffect.LogCall(CallLogEntry(callId, "conv-bob", CallDirection.INCOMING, CallMedia.AUDIO, CallOutcome.MISSED, connected = false)),
                CallEffect.NotifyMissedCall(callId),
            ),
            stale.take(),
        )
        assertEquals(CallSeenMark.ENDED, stale.seen.marks[callId])
        assertEquals(CallPhase.IDLE, fresh.state.phase)
        fresh.advance(1)
        assertEquals(CallPhase.ENDED, fresh.state.phase)
    }

    // a queued offer waits for the end of its call

    @Test
    fun `should hold a queued offer for 1 500 ms and then ring it with its own deadline, but ring a live one at once`() = runTest {
        // Given
        val live = CallHarness(this)
        val queued = CallHarness(this)

        // When
        live.receive(offer(callId), ageMs = 1_999)
        queued.receive(offer(callId), ageMs = 3_000)
        val held = queued.state.phase
        val heldEffects = queued.take()
        val heldMark = queued.seen.marks[callId]
        queued.advance(1_499)
        val stillHeld = queued.state.phase
        queued.advance(1)
        val ringing = queued.state.phase
        queued.advance(45_499)
        val beforeDeadline = queued.state.phase
        queued.advance(1)

        // Then
        assertEquals(CallPhase.RINGING, live.state.phase)
        assertEquals(CallPhase.IDLE, held)
        assertEquals(
            listOf<CallEffect>(CallEffect.LogCall(CallLogEntry(callId, "conv-bob", CallDirection.INCOMING, CallMedia.AUDIO, CallOutcome.MISSED, connected = false))),
            heldEffects,
        )
        assertEquals(CallSeenMark.SEEN, heldMark)
        assertEquals(CallPhase.IDLE, stillHeld)
        assertEquals(CallPhase.RINGING, ringing)
        assertEquals(CallPhase.RINGING, beforeDeadline)
        assertEquals(CallOutcome.MISSED, queued.state.ended?.outcome)
    }

    @Test
    fun `should file a held offer as missed without a ring when the end of its call arrives during the hold`() = runTest {
        // Given
        val device = CallHarness(this)
        device.receive(offer(callId), ageMs = 3_000)
        device.take()

        // When
        device.advance(400)
        val taken = device.receive(CallSignal.End(callId, 2, CallEndReason.CANCELLED), ageMs = 3_000)
        device.advance(5_000)

        // Then
        assertTrue(taken)
        assertEquals(CallPhase.IDLE, device.state.phase)
        assertEquals(
            listOf(
                CallEffect.LogCall(CallLogEntry(callId, "conv-bob", CallDirection.INCOMING, CallMedia.AUDIO, CallOutcome.MISSED, connected = false)),
                CallEffect.NotifyMissedCall(callId),
            ),
            device.take(),
        )
        assertEquals(CallSeenMark.ENDED, device.seen.marks[callId])
    }

    @Test
    fun `should drop the log row of a held offer when another device of ours took the call`() = runTest {
        // Given
        val device = CallHarness(this)
        device.receive(offer(callId), ageMs = 3_000)
        device.take()

        // When
        device.receive(CallSignal.End(callId, 2, CallEndReason.ELSEWHERE), ageMs = 3_000)

        // Then
        assertEquals(CallPhase.IDLE, device.state.phase)
        assertEquals(listOf<CallEffect>(CallEffect.DropCallLog(callId)), device.take())
        assertEquals(CallSeenMark.ENDED, device.seen.marks[callId])
    }

    @Test
    fun `should drop a redelivered offer and a signal of another peer during the hold`() = runTest {
        // Given
        val device = CallHarness(this)
        device.receive(offer(callId), ageMs = 3_000)

        // When
        val redelivered = device.receive(offer(callId), ageMs = 3_000)
        val foreignEnd = device.receive(CallSignal.End(callId, 2, CallEndReason.CANCELLED), from = CAROL, ageMs = 3_000)
        device.advance(1_500)

        // Then
        assertFalse(redelivered)
        assertFalse(foreignEnd)
        assertEquals(CallPhase.RINGING, device.state.phase)
        assertEquals("conv-bob", device.state.call?.conversationId)
    }

    @Test
    fun `should ring a held offer at once and make a second offer during the hold call waiting`() = runTest {
        // Given
        val device = CallHarness(this)
        device.receive(offer(callId), ageMs = 3_000)

        // When
        device.receive(offer(CallIds.OTHER_ID), from = CAROL, ageMs = 3_000)

        // Then
        assertEquals(CallPhase.RINGING, device.state.phase)
        assertEquals(callId, device.state.call?.callId)
        assertEquals(CallIds.OTHER_ID, device.state.waiting?.callId)
    }

    @Test
    fun `should replay the signals that arrived during the hold when the offer rings`() = runTest {
        // Given
        val device = CallHarness(this)
        device.receive(offer(callId), ageMs = 3_000)

        // When
        val buffered = device.receive(CallSignal.Ice(callId, 2, "peer", listOf(candidate(1)), complete = false), ageMs = 3_000)
        device.advance(1_500)
        val duplicate = device.receive(CallSignal.Ice(callId, 2, "peer", listOf(candidate(1)), complete = false), ageMs = 3_000)

        // Then
        assertTrue(buffered)
        assertEquals(CallPhase.RINGING, device.state.phase)
        assertFalse("its seq was taken during the hold", duplicate)
    }

    @Test
    fun `should file a held offer as missed with one notice when its own ring is cancelled during the hold`() = runTest {
        // Given
        val device = CallHarness(this)
        device.receive(offer(callId), ageMs = 3_000, ringId = 1)
        device.take()

        // When
        device.handle(CallEvent.RingCancelled(ringId = 1))
        device.handle(CallEvent.RingCancelled(ringId = 1))
        device.advance(5_000)

        // Then
        assertEquals(CallPhase.IDLE, device.state.phase)
        assertEquals(
            listOf(
                CallEffect.LogCall(CallLogEntry(callId, "conv-bob", CallDirection.INCOMING, CallMedia.AUDIO, CallOutcome.MISSED, connected = false)),
                CallEffect.NotifyMissedCall(callId),
            ),
            device.take(),
        )
        assertEquals(CallSeenMark.ENDED, device.seen.marks[callId])
    }

    @Test
    fun `should ring a held offer when the ring of another is cancelled during the hold`() = runTest {
        for (heldRingId in listOf(2L, null)) {
            val device = CallHarness(this)
            device.receive(offer(callId), ageMs = 3_000, ringId = heldRingId)

            device.handle(CallEvent.RingCancelled(ringId = 1))
            device.advance(CallConstants.QUEUED_OFFER_HOLD_MS)

            assertEquals("ring $heldRingId", CallPhase.RINGING, device.state.phase)
            assertEquals("ring $heldRingId", callId, device.state.call?.callId)
        }
    }

    @Test
    fun `should hand a held offer to the generic ring when the session closes during the hold`() = runTest {
        // Given
        val device = CallHarness(this)
        device.receive(offer(callId), ageMs = 3_000)

        // When
        device.environment.closeKeys()
        device.handle(CallEvent.SessionClosed)

        // Then
        assertEquals(CallPhase.PENDING_UNLOCK, device.state.phase)
        assertEquals(callId, device.state.call?.callId)
    }

    @Test
    fun `should drop a redelivered offer while it rings, after it ended, and after a process restart`() = runTest {
        // Given
        val device = CallHarness(this)
        device.receive(offer(callId))

        // When
        val whileRinging = device.receive(offer(callId))
        device.handle(CallEvent.Decline)
        val afterTheEnd = device.receive(offer(callId, seq = 2))
        val restarted = CallHarness(this, seen = device.seen)
        val afterRestart = restarted.receive(offer(callId))

        // Then
        assertFalse(whileRinging)
        assertFalse(afterTheEnd)
        assertFalse(afterRestart)
        assertEquals(CallPhase.IDLE, restarted.state.phase)
        assertTrue(restarted.take().isEmpty())
    }

    @Test
    fun `should drop an offer that rang before a process restart without having ended`() = runTest {
        // Given
        val seen = FakeCallSeenStore()
        seen.marks[callId] = CallSeenMark.SEEN
        val device = CallHarness(this, seen = seen)

        // When
        val taken = device.receive(offer(callId))

        // Then
        assertFalse(taken)
        assertEquals(CallPhase.IDLE, device.state.phase)
    }

    @Test
    fun `should mark an end for an unknown call ended and file its later offer as missed without a ring`() = runTest {
        // Given
        val device = CallHarness(this)

        // When
        val endTaken = device.receive(CallSignal.End(callId, 2, CallEndReason.CANCELLED))
        val markAfterEnd = device.seen.marks[callId]
        device.receive(offer(callId))

        // Then
        assertTrue(endTaken)
        assertEquals(CallSeenMark.ENDED, markAfterEnd)
        assertEquals(CallPhase.IDLE, device.state.phase)
        assertEquals(
            listOf(
                CallEffect.LogCall(CallLogEntry(callId, "conv-bob", CallDirection.INCOMING, CallMedia.AUDIO, CallOutcome.MISSED, connected = false)),
                CallEffect.NotifyMissedCall(callId),
            ),
            device.take(),
        )
        assertFalse("filed once", device.receive(offer(callId, seq = 3)))
    }

    @Test
    fun `should drop every other signal for a call marked ended`() = runTest {
        // Given
        val device = CallHarness(this)
        device.seen.marks[callId] = CallSeenMark.ENDED

        // When
        val taken = listOf(
            device.receive(CallSignal.Answer(callId, 1, 1, CallMedia.AUDIO, sdp("x123"))),
            device.receive(CallSignal.Ice(callId, 2, "x123", listOf(candidate(1)), complete = false)),
            device.receive(CallSignal.End(callId, 3, CallEndReason.HANGUP)),
        )

        // Then
        assertEquals(listOf(false, false, false), taken)
        assertTrue(device.take().isEmpty())
    }

    @Test
    fun `should drop an offer it cannot dedupe when call_seen fails`() = runTest {
        // Given
        val device = CallHarness(this)
        device.seen.failLookups = true

        // When
        val taken = device.receive(offer(callId))

        // Then
        assertFalse(taken)
        assertEquals(CallPhase.IDLE, device.state.phase)
    }

    @Test
    fun `should drop a signal that races the session close`() = runTest {
        // Given
        val device = CallHarness(this)
        device.environment.closeKeys()

        // When
        val taken = device.receive(offer(callId))

        // Then
        assertFalse(taken)
        assertEquals(CallPhase.IDLE, device.state.phase)
    }

    // the same peer calls again

    @Test
    fun `should replace a ring silently when its caller calls again`() = runTest {
        // Given
        val device = CallHarness(this)
        device.receive(offer(CallIds.MID_ID))
        device.take()

        // When
        device.receive(offer(CallIds.OTHER_ID))

        // Then
        assertEquals(CallPhase.RINGING, device.state.phase)
        assertEquals(CallIds.OTHER_ID, device.state.call?.callId)
        assertTrue(device.sent().isEmpty())
        assertTrue(device.effects.none { it is CallEffect.NotifyMissedCall })
        assertEquals(CallSeenMark.ENDED, device.seen.marks[CallIds.MID_ID])
    }

    @Test
    fun `should fail the old call and ring the new one when the peer of an active call offers again`() = runTest {
        // Given
        val device = CallHarness(this)
        device.answerUntilActive(CallIds.MID_ID)
        device.take()

        // When
        device.receive(offer(CallIds.OTHER_ID))

        // Then
        assertEquals(listOf(CallSignal.End(CallIds.MID_ID, 2, CallEndReason.FAILED)), device.sent())
        assertEquals(CallPhase.RINGING, device.state.phase)
        assertEquals(CallIds.OTHER_ID, device.state.call?.callId)
        assertTrue(device.effects.contains(CallEffect.CloseMedia(CallIds.MID_ID)))
    }

    // call waiting

    @Test
    fun `should make a second caller a call-waiting ring and send nothing`() = runTest {
        // Given
        val device = CallHarness(this)
        device.answerUntilActive(CallIds.MID_ID)
        device.take()

        // When
        device.receive(offer(CallIds.OTHER_ID, CallMedia.VIDEO), from = CAROL)

        // Then
        assertEquals(CallPhase.ACTIVE, device.state.phase)
        val waiting = requireNotNull(device.state.waiting)
        assertEquals(CallIds.OTHER_ID, waiting.callId)
        assertEquals("conv-carol", waiting.conversationId)
        assertTrue(device.sent().isEmpty())
        assertEquals(CallSeenMark.SEEN, device.seen.marks[CallIds.OTHER_ID])
    }

    @Test
    fun `should turn the second caller away without a word to them and go on with the call`() = runTest {
        // Given
        val device = CallHarness(this)
        device.answerUntilActive(CallIds.MID_ID)
        device.receive(offer(CallIds.OTHER_ID), from = CAROL)
        device.take()

        // When
        device.handle(CallEvent.DeclineWaiting)

        // Then
        assertNull(device.state.waiting)
        assertEquals(emptyList<CallSignal>(), device.sent())
        assertEquals(CallPhase.ACTIVE, device.state.phase)
    }

    @Test
    fun `should end the first call and answer the second with audio alone, whatever the first one showed`() = runTest {
        // Given a video call with its camera on, and a second caller who asks for video
        val device = CallHarness(this)
        device.answerUntilActive(CallIds.MID_ID, offered = CallMedia.VIDEO)
        device.receive(offer(CallIds.OTHER_ID, CallMedia.VIDEO), from = CAROL)
        device.take()

        // When
        val answered = device.handle(CallEvent.EndAndAnswerWaiting(CallIds.OTHER_ID, warned = false))

        // Then
        assertTrue(answered)
        assertEquals(listOf(CallEffect.SendSignal(BOB, CallSignal.End(CallIds.MID_ID, 2, CallEndReason.HANGUP), connected = true)), device.effects.filterIsInstance<CallEffect.SendSignal>())
        assertTrue(device.effects.contains(CallEffect.CloseMedia(CallIds.MID_ID)))
        assertEquals(CallPhase.ACCEPTING, device.state.phase)
        assertEquals(CallIds.OTHER_ID, device.state.call?.callId)
        assertEquals(CallMedia.AUDIO, device.state.call?.localMedia)
        assertEquals(false, device.state.call?.cameraEnabled)
        assertNull(device.state.waiting)
    }

    @Test
    fun `should leave the first call alone while the second cannot be answered`() = runTest {
        class Case(val name: String, val from: CallPeer = CAROL, val callId: CallId = CallIds.OTHER_ID, val warned: Boolean = false, val prepare: suspend (CallHarness) -> Unit = {}, val answers: Boolean = false)
        val mailbox = CAROL.copy(mailbox = true)
        val lock: suspend (CallHarness) -> Unit = {
            it.environment.keyguardLocked = true
            it.handle(CallEvent.LockStateChanged)
        }
        val cases = listOf(
            Case("another call", callId = CallIds.FOURTH_ID),
            Case("the IP warning not seen", from = mailbox),
            Case("the IP warning confirmed", from = mailbox, warned = true, answers = true),
            Case("no microphone", prepare = { it.environment.microphoneGranted = false }),
            Case("a locked phone", prepare = lock),
            Case(
                "a locked phone after the PIN",
                prepare = {
                    lock(it)
                    it.handle(CallEvent.PinVerified)
                },
                answers = true,
            ),
        )
        for (case in cases) {
            // Given
            val device = CallHarness(this)
            device.answerUntilActive(CallIds.MID_ID)
            device.receive(offer(CallIds.OTHER_ID), from = case.from)
            case.prepare(device)
            device.take()

            // When
            val answered = device.handle(CallEvent.EndAndAnswerWaiting(case.callId, case.warned))

            // Then
            assertEquals(case.name, case.answers, answered)
            assertEquals(case.name, if (case.answers) CallIds.OTHER_ID else CallIds.MID_ID, device.state.call?.callId)
            assertEquals(case.name, if (case.answers) 1 else 0, device.sent().size)
        }
    }

    @Test
    fun `a second caller is not asked about the address again where it was accepted for the call that is on, both chats on the main account`() = runTest {
        class Row(
            val case: String,
            val asks: Boolean,
            val first: CallPeer = BOB,
            val second: CallPeer = CAROL,
            val torFromStart: Boolean = true,
            val begin: suspend CallHarness.(CallPeer) -> Unit = {
                receive(offer(CallIds.MID_ID), from = it)
                handle(CallEvent.Accept(CallMedia.AUDIO, warned = true))
            },
            val meanwhile: suspend CallHarness.() -> Unit = {},
        )
        val lockPhone: suspend CallHarness.() -> Unit = {
            environment.keyguardLocked = true
            handle(CallEvent.LockStateChanged)
        }
        val rows = listOf(
            Row("answered with the warning", asks = false),
            Row("placed with the warning", asks = false, begin = { handle(CallEvent.StartCall(it, CallMedia.AUDIO, warned = true)) }),
            Row("the phone locked since, and the PIN was entered", asks = false, meanwhile = lockPhone),
            Row("the second chat is a mailbox", asks = true, second = CAROL.copy(mailbox = true)),
            Row("the first chat is a mailbox", asks = true, first = BOB.copy(mailbox = true)),
            Row("the first call needed no warning", asks = true, torFromStart = false),
            Row("the first call only rings", asks = true, begin = { receive(offer(CallIds.MID_ID), from = it) }),
        )
        for (row in rows) {
            // Given
            val device = CallHarness(this)
            device.environment.usesTor = row.torFromStart
            row.begin(device, row.first)
            device.environment.usesTor = true
            row.meanwhile(device)
            device.receive(offer(CallIds.OTHER_ID), from = row.second)
            if (device.environment.keyguardLocked) {
                device.handle(CallEvent.AnswerWaitingTapped(CallIds.OTHER_ID))
                device.handle(CallEvent.PinVerified)
            }

            // Then
            assertEquals(row.case, row.asks, device.state.waiting?.warns)
            assertEquals(row.case, !row.asks, device.handle(CallEvent.EndAndAnswerWaiting(CallIds.OTHER_ID, warned = false)))
        }
    }

    @Test
    fun `an answer that asked nothing is no word about the address for a third caller`() = runTest {
        // Given - the first answered with the warning, the second answered without one, covered by it
        val device = CallHarness(this)
        device.environment.usesTor = true
        device.receive(offer(CallIds.MID_ID), from = BOB)
        device.handle(CallEvent.Accept(CallMedia.AUDIO, warned = true))
        device.receive(offer(CallIds.OTHER_ID), from = CAROL)
        assertEquals(true, device.handle(CallEvent.EndAndAnswerWaiting(CallIds.OTHER_ID, warned = false)))

        // When
        device.receive(offer(CallIds.LOW_ID), from = DAVE)

        // Then
        assertEquals(true, device.state.waiting?.warns)
        assertEquals(false, device.handle(CallEvent.EndAndAnswerWaiting(CallIds.LOW_ID, warned = false)))
    }

    @Test
    fun `a second caller answered at the PIN pad is waited for as long as they ring`() = runTest {
        class Row(val case: String, val pinAfterMs: Long, val answers: Boolean, val asksPin: Boolean = true, val tapped: Boolean = true, val meanwhile: suspend (CallHarness) -> Unit = {})
        val lockNyx: suspend (CallHarness) -> Unit = { it.handle(CallEvent.AppLocked) }
        val rows = listOf(
            Row("answered", pinAfterMs = 59_999, answers = true),
            Row("nobody answered", pinAfterMs = 50_000, answers = false, asksPin = false, tapped = false),
            Row("past their own ring", pinAfterMs = 60_000, answers = false),
            Row("the phone locks again over the pad", pinAfterMs = 55_000, answers = true, meanwhile = {
                it.environment.keyguardLocked = false
                it.handle(CallEvent.LockStateChanged)
                it.environment.keyguardLocked = true
                it.handle(CallEvent.LockStateChanged)
            }),
            Row("Nyx locks and takes the answer back", pinAfterMs = 1_000, answers = true, asksPin = false, meanwhile = lockNyx),
        )
        for (row in rows) {
            // Given a locked phone with a call on, and a second caller whose Answer brought up the PIN pad
            val device = CallHarness(this)
            device.answerUntilActive(CallIds.MID_ID)
            device.environment.keyguardLocked = true
            device.handle(CallEvent.LockStateChanged)
            device.receive(offer(CallIds.OTHER_ID), from = CAROL)
            if (row.tapped) device.handle(CallEvent.AnswerWaitingTapped(CallIds.OTHER_ID))
            row.meanwhile(device)

            // Then
            assertEquals(row.case, row.asksPin, device.state.asksPinForSecond)

            // When
            device.advance(row.pinAfterMs)
            device.handle(CallEvent.PinVerified)

            // Then
            assertEquals(row.case, row.answers, device.handle(CallEvent.EndAndAnswerWaiting(CallIds.OTHER_ID, warned = false)))
        }
    }

    @Test
    fun `the second caller answered at the PIN pad keeps it when the first call ends, and the PIN answers`() = runTest {
        // Given
        val device = CallHarness(this)
        device.answerUntilActive(CallIds.MID_ID)
        device.environment.keyguardLocked = true
        device.handle(CallEvent.LockStateChanged)
        device.receive(offer(CallIds.OTHER_ID), from = CAROL)
        device.handle(CallEvent.AnswerWaitingTapped(CallIds.OTHER_ID))
        device.advance(55_000)

        // When the first caller hangs up
        device.receive(CallSignal.End(CallIds.MID_ID, 2, CallEndReason.HANGUP))

        // Then
        assertTrue(device.state.showsPinPad)
        device.handle(CallEvent.PinVerified)
        assertEquals(CallPhase.ACCEPTING, device.state.phase)
        assertEquals(CallIds.OTHER_ID, device.state.call?.callId)
    }

    @Test
    fun `a second caller whose Answer is being asked through is not missed when the first call ends`() = runTest {
        // Given an Answer on the card, which the card takes back while it asks about the address or the microphone
        val device = CallHarness(this)
        device.answerUntilActive(CallIds.MID_ID)
        device.receive(offer(CallIds.OTHER_ID), from = CAROL)
        device.handle(CallEvent.AnswerWaitingTapped(CallIds.OTHER_ID))
        device.handle(CallEvent.AnswerTakenBack)
        device.advance(55_000)

        // When the first caller hangs up
        device.receive(CallSignal.End(CallIds.MID_ID, 2, CallEndReason.HANGUP))
        testScheduler.runCurrent()

        // Then
        assertEquals(CallPhase.RINGING, device.state.phase)
        assertEquals(CallIds.OTHER_ID, device.state.call?.callId)
    }

    @Test
    fun `a second caller's pad does not follow them to an unlocked phone`() = runTest {
        // Given a tap on the locked card, then the phone unlocked without the pad
        val device = CallHarness(this)
        device.answerUntilActive(CallIds.MID_ID)
        device.environment.keyguardLocked = true
        device.receive(offer(CallIds.OTHER_ID), from = CAROL)
        device.handle(CallEvent.AnswerWaitingTapped(CallIds.OTHER_ID))
        device.environment.keyguardLocked = false
        device.handle(CallEvent.LockStateChanged)

        // When
        device.receive(CallSignal.End(CallIds.MID_ID, 2, CallEndReason.HANGUP))

        // Then
        assertEquals(CallPhase.RINGING, device.state.phase)
        assertTrue(device.state.ringsAloud)
    }

    @Test
    fun `an Answer taken back at the pad lets the ring ring aloud again`() = runTest {
        class Row(val case: String, val phase: CallPhase, val pad: suspend CallHarness.() -> Unit)
        listOf(
            Row("a push ring", CallPhase.PENDING_UNLOCK) {
                environment.keyguardLocked = true
                handle(CallEvent.RingWake(sentTimeMs = 0, networkNowMs = null, ringId = 1))
                handle(CallEvent.AnswerTapped)
            },
            Row("an offer", CallPhase.RINGING) {
                environment.keyguardLocked = true
                receive(offer(CallIds.MID_ID))
                handle(CallEvent.AnswerTapped)
            },
            Row("a second caller after the first call ended", CallPhase.RINGING) {
                answerUntilActive(CallIds.MID_ID)
                environment.keyguardLocked = true
                receive(offer(CallIds.OTHER_ID), from = CAROL)
                handle(CallEvent.AnswerWaitingTapped(CallIds.OTHER_ID))
                receive(CallSignal.End(CallIds.MID_ID, 2, CallEndReason.HANGUP))
            },
        ).forEach { row ->
            // Given the PIN pad
            val device = CallHarness(this)
            row.pad(device)
            assertTrue(row.case, device.state.showsPinPad)

            // When
            assertTrue(row.case, device.handle(CallEvent.AnswerTakenBack))

            // Then
            assertEquals(row.case, row.phase, device.state.phase)
            assertTrue(row.case, device.state.ringsAloud)
            assertFalse(row.case, device.state.showsPinPad)
        }
    }

    @Test
    fun `a keyguard that locked without an event takes the Answer back at the next event or timer`() = runTest {
        class Row(val case: String, val next: suspend CallHarness.() -> Unit)
        listOf(
            Row("an event") { handle(CallEvent.NetworkChanged) },
            Row("a timer") { advance(5_000) },
        ).forEach { row ->
            // Given a second caller answered on the unlocked phone, with a timer of the first call running
            val device = CallHarness(this)
            device.answerUntilActive(CallIds.MID_ID)
            device.handle(CallEvent.IceDisconnected(CallIds.MID_ID))
            device.receive(offer(CallIds.OTHER_ID), from = CAROL)
            device.handle(CallEvent.AnswerWaitingTapped(CallIds.OTHER_ID))

            // When the keyguard locks with nothing to say so
            device.environment.keyguardLocked = true
            row.next(device)

            // Then
            assertEquals(row.case, AnswerIntent.NONE, device.state.waitingIntent)
        }
    }

    @Test
    fun `should file the waiting call as missed when it runs out or its caller gives up`() = runTest {
        // Given
        val device = CallHarness(this)
        device.answerUntilActive(CallIds.MID_ID)
        device.receive(offer(CallIds.OTHER_ID), from = CAROL)
        device.take()

        // When
        device.advance(CallConstants.ANSWERABLE_OFFER_AGE_MS)

        // Then
        assertNull(device.state.waiting)
        assertEquals(CallPhase.ACTIVE, device.state.phase)
        assertTrue(device.effects.any { it is CallEffect.NotifyMissedCall })
        assertTrue(device.effects.contains(CallEffect.LogCall(CallLogEntry(CallIds.OTHER_ID, "conv-carol", CallDirection.INCOMING, CallMedia.AUDIO, CallOutcome.MISSED, connected = false))))
        assertTrue(device.sent().isEmpty())
    }

    @Test
    fun `should ring the waiting call when the current call ends`() = runTest {
        // Given
        val device = CallHarness(this)
        device.answerUntilActive(CallIds.MID_ID)
        device.receive(offer(CallIds.OTHER_ID), from = CAROL)

        // When
        device.receive(CallSignal.End(CallIds.MID_ID, 9, CallEndReason.HANGUP))

        // Then
        assertEquals(CallPhase.RINGING, device.state.phase)
        assertEquals(CallIds.OTHER_ID, device.state.call?.callId)
    }

    @Test
    fun `should replace a waiting ring silently when its caller calls again`() = runTest {
        // Given
        val device = CallHarness(this)
        device.answerUntilActive(CallIds.MID_ID)
        device.receive(offer(CallIds.OTHER_ID), from = CAROL)
        device.take()

        // When
        device.receive(offer(CallIds.FOURTH_ID), from = CAROL)

        // Then
        assertEquals(CallIds.FOURTH_ID, device.state.waiting?.callId)
        assertEquals(CallSeenMark.ENDED, device.seen.marks[CallIds.OTHER_ID])
        assertTrue(device.effects.none { it is CallEffect.NotifyMissedCall })
        assertTrue(device.sent().isEmpty())
    }

    @Test
    fun `should file a third caller as missed while a call and a waiting call exist`() = runTest {
        // Given
        val device = CallHarness(this)
        device.answerUntilActive(CallIds.MID_ID)
        device.receive(offer(CallIds.OTHER_ID), from = CAROL)
        device.take()

        // When
        device.receive(offer(CallIds.FOURTH_ID), from = DAVE)

        // Then
        assertEquals(CallIds.OTHER_ID, device.state.waiting?.callId)
        assertEquals(CallSeenMark.ENDED, device.seen.marks[CallIds.FOURTH_ID])
        assertTrue(device.effects.any { it is CallEffect.NotifyMissedCall })
        assertTrue(device.sent().isEmpty())
    }

    // ring spam

    @Test
    fun `should file a fourth ring from the same peer within 2 min as a silent missed call`() = runTest {
        // Given
        val ids = listOf(
            "11111111-0000-4000-8000-000000000001",
            "22222222-0000-4000-8000-000000000002",
            "33333333-0000-4000-8000-000000000003",
            "44444444-0000-4000-8000-000000000004",
            "55555555-0000-4000-8000-000000000005",
        ).map(CallIds::id)
        val device = CallHarness(this)
        for (id in ids.take(3)) {
            device.receive(offer(id))
            device.handle(CallEvent.Decline)
            device.advance(10_000)
        }
        device.take()

        // When
        device.receive(offer(ids[3]))
        val fourth = device.state.phase
        val fourthEffects = device.take()
        device.advance(CallConstants.RING_SPAM_WINDOW_MS)
        device.receive(offer(ids[4]))

        // Then
        assertEquals(CallPhase.ENDED, fourth)
        assertEquals(
            listOf<CallEffect>(CallEffect.LogCall(CallLogEntry(ids[3], "conv-bob", CallDirection.INCOMING, CallMedia.AUDIO, CallOutcome.MISSED, connected = false))),
            fourthEffects,
        )
        assertEquals("rings again after a quiet window", CallPhase.RINGING, device.state.phase)
    }

    // camera

    @Test
    fun `should toggle the camera track without renegotiating in a video call`() = runTest {
        // Given
        val device = CallHarness(this)
        device.answerUntilActive(callId, offered = CallMedia.VIDEO)
        device.take()

        // When
        device.handle(CallEvent.SetVideo(false))
        device.handle(CallEvent.SetVideo(true))

        // Then
        assertEquals(listOf(CallEffect.SetCameraEnabled(callId, false), CallEffect.SetCameraEnabled(callId, true)), device.take())
    }

    @Test
    fun `should create the answer with the camera as the user last set it before the grant`() = runTest {
        for (turnedOff in listOf(false, true)) {
            // Given: a video offer accepted with video
            val device = CallHarness(this)
            device.receive(offer(callId, CallMedia.VIDEO))
            device.handle(CallEvent.Accept(CallMedia.VIDEO))
            val token = device.lastGrantToken()

            // When
            if (turnedOff) check(device.handle(CallEvent.SetVideo(false)))
            device.handle(CallEvent.IceServersGranted(token, grant()))

            // Then
            val case = "camera turned off: $turnedOff"
            val effects = device.take()
            val create = effects.filterIsInstance<CallEffect.CreateAnswer>().single()
            assertEquals(case, CallMedia.VIDEO, create.media)
            assertEquals(case, !turnedOff, create.cameraEnabled)
            assertTrue(case, effects.none { it is CallEffect.SetCameraEnabled })
            assertEquals(case, !turnedOff, device.state.call?.cameraEnabled)
        }
    }

    @Test
    fun `should release the first call's TURN username on the first call's own DID while a second call rings`() = runTest {
        val device = CallHarness(this)
        val first = BOB.copy(mailbox = true)
        device.callUntilActive(first)
        device.receive(offer(CallIds.OTHER_ID), from = CAROL)
        device.take()

        device.handle(CallEvent.HangUp)

        val released = device.effects.filterIsInstance<CallEffect.ReleaseIceServers>()
        assertEquals(listOf(CallEffect.ReleaseIceServers("turn-user-1", first.ourDid)), released)
    }
}
