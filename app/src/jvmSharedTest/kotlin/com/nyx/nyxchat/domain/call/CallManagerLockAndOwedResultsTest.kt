package com.nyx.nyxchat.domain.call

import com.nyx.nyxchat.domain.call.model.CallDirection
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
 * The lock path, the owed results of an ended call, the TURN refresh retry, the camera of a video
 * upgrade and the push-ring adoption rules (`docs/protocols/calls.md`, "Mediator control plane").
 */
class CallManagerLockAndOwedResultsTest {

    private val callId = CallIds.MID_ID

    private fun wake(transitMs: Long = 2_000) = CallEvent.RingWake(sentTimeMs = 1_700_000_000_000, networkNowMs = 1_700_000_000_000 + transitMs, ringId = 1L)

    // the PIN pad and the lock state

    @Test
    fun `should show the PIN pad when Answer is tapped on a generic ring that holds its offer`() = runTest {
        // Given
        val device = CallHarness(this)
        device.environment.keyguardLocked = true
        device.receive(offer(callId))
        val before = device.state

        // When
        device.handle(CallEvent.AnswerTapped)
        val asked = device.state
        device.handle(CallEvent.PinVerified)

        // Then
        assertEquals(CallPhase.RINGING, before.phase)
        assertFalse(before.showsPinPad)
        assertTrue(asked.showsPinPad)
        assertTrue(asked.pinRequested)
        assertEquals(CallPresentation.GENERIC, asked.call?.presentation)
        assertFalse(device.state.showsPinPad)
        assertEquals(CallPresentation.NAMED, device.state.call?.presentation)
        assertEquals("the PIN answers, since Answer asked for it", CallPhase.ACCEPTING, device.state.phase)
    }

    @Test
    fun `should turn a ring generic when the keyguard locks after the PIN, and not for a lock that has held all along`() = runTest {
        // Given a locked phone, answered with the PIN
        val device = CallHarness(this)
        device.environment.keyguardLocked = true
        device.receive(offer(callId))
        device.handle(CallEvent.PinVerified)

        // When the screen goes off with the keyguard still locked
        device.handle(CallEvent.LockStateChanged)
        val stillLocked = device.state.call?.presentation

        // And the user unlocks the phone, then it locks again
        device.environment.keyguardLocked = false
        device.handle(CallEvent.LockStateChanged)
        device.environment.keyguardLocked = true
        device.handle(CallEvent.LockStateChanged)

        // Then
        assertEquals(CallPresentation.NAMED, stillLocked)
        assertEquals(CallPresentation.GENERIC, device.state.call?.presentation)
    }

    @Test
    fun `should turn a named ring generic as soon as the keyguard locks`() = runTest {
        // Given
        val device = CallHarness(this)
        device.receive(offer(callId))
        val named = device.state.call?.presentation

        // When
        device.environment.keyguardLocked = true
        device.handle(CallEvent.LockStateChanged)

        // Then
        assertEquals(CallPresentation.NAMED, named)
        assertEquals(CallPresentation.GENERIC, device.state.call?.presentation)
        assertNull(device.state.call?.conversationId)
    }

    @Test
    fun `should never name the ring of a hidden conversation, and still let the user accept it`() = runTest {
        // Given
        val hidden = CallPeer(BOB.conversationId, BOB.ourDid, BOB.peerDid, hidden = true)
        val device = CallHarness(this)

        // When
        device.receive(offer(callId), from = hidden)

        // Then
        assertEquals(CallPresentation.NAMED, device.state.call?.presentation)
        assertNull("no screen looks the contact up", device.state.call?.conversationId)
        assertTrue(device.handle(CallEvent.Accept(CallMedia.AUDIO)))
    }

    // the owed results of an ended call

    @Test
    fun `should hold the session until the end, the TURN release and the log row of a hung-up call have gone out`() = runTest {
        // Given
        val device = CallHarness(this)
        device.callUntilActive()
        repeat(device.take().count { it.owesResult() }) { device.handle(CallEvent.EffectFinished()) }

        // When
        device.handle(CallEvent.HangUp)
        val owed = device.take().count { it.owesResult() }
        val holdsAfterHangUp = device.state.holdsSession
        repeat(owed - 1) { device.handle(CallEvent.EffectFinished()) }
        val holdsBeforeLast = device.state.holdsSession
        device.handle(CallEvent.EffectFinished())

        // Then
        assertEquals(CallPhase.ENDED, device.state.phase)
        assertEquals("end, release and the log row", 3, owed)
        assertTrue(holdsAfterHangUp)
        assertTrue(holdsBeforeLast)
        assertFalse(device.state.holdsSession)
    }

    @Test
    fun `should let go of the session after 90 s when a result never comes back`() = runTest {
        // Given
        val device = CallHarness(this)
        device.callUntilActive()
        repeat(device.take().count { it.owesResult() }) { device.handle(CallEvent.EffectFinished()) }
        device.handle(CallEvent.HangUp)

        // When
        val before = device.state.holdsSession
        device.advance(90_000)

        // Then
        assertTrue(before)
        assertFalse(device.state.holdsSession)
    }

    @Test
    fun `should keep a log row that could not be written and write it again once`() = runTest {
        // Given
        val device = CallHarness(this)
        device.callUntilActive()
        device.take()
        device.handle(CallEvent.HangUp)
        val row = device.take().filterIsInstance<CallEffect.LogCall>().last().entry

        // When the write fails, twice
        device.handle(CallEvent.EffectFinished(failedLog = row))
        val again = device.taken<CallEffect.LogCall>()
        device.handle(CallEvent.EffectFinished(failedLog = row))
        val third = device.taken<CallEffect.LogCall>()

        // Then
        assertEquals(listOf(row), again.map { it.entry })
        assertTrue(third.isEmpty())
    }

    // TURN refresh

    @Test
    fun `should ask for the TURN refresh again when the socket authenticates after a failed one`() = runTest {
        // Given
        val device = CallHarness(this)
        device.callUntilActive()
        device.take()
        device.advance(480_000)
        val first = device.taken<CallEffect.RequestIceServers>().single()
        device.handle(CallEvent.IceServersRefused(first.token, com.nyx.nyxchat.domain.call.model.CallFailure.NO_REPLY))

        // When
        val taken = device.handle(CallEvent.Authenticated)
        val second = device.taken<CallEffect.RequestIceServers>()
        device.handle(CallEvent.Authenticated)

        // Then
        assertTrue(taken)
        assertEquals(1, second.size)
        assertTrue("a refresh in flight is not asked for twice", device.taken<CallEffect.RequestIceServers>().isEmpty())
        assertEquals(CallPhase.ACTIVE, device.state.phase)
    }

    // audio to video

    @Test
    fun `should turn the camera on only after the audio call became a video call`() = runTest {
        // Given
        val device = CallHarness(this)
        val id = device.callUntilActive()
        device.take()

        // When
        device.handle(CallEvent.SetVideo(true))
        val create = device.taken<CallEffect.CreateRenegotiation>().single()
        val beforeAnswer = device.take()
        device.handle(CallEvent.LocalDescriptionReady(id, create.op, sdp("ours2")))
        val renegotiate = device.sent().single() as CallSignal.Renegotiate
        device.take()
        device.receive(CallSignal.Answer(id, 9, renegotiate.rev, CallMedia.AUDIO, sdp("theirs2")))
        val afterAnswer = device.take()

        // Then
        assertTrue(beforeAnswer.none { it is CallEffect.SetCameraEnabled })
        assertEquals(listOf(CallEffect.SetCameraEnabled(id, true)), afterAnswer.filterIsInstance<CallEffect.SetCameraEnabled>())
    }

    // the push ring

    @Test
    fun `should file a spam offer drained to a push ring as missed and end the ring`() = runTest {
        // Given three rings from one peer inside the window
        val ids = listOf(
            "11111111-0000-4000-8000-000000000001",
            "22222222-0000-4000-8000-000000000002",
            "33333333-0000-4000-8000-000000000003",
            "44444444-0000-4000-8000-000000000004",
        ).map(CallIds::id)
        val device = CallHarness(this)
        for (id in ids.take(3)) {
            device.receive(offer(id))
            device.handle(CallEvent.Decline)
            device.advance(1_000)
        }
        device.advance(40_000)
        device.handle(wake())
        device.handle(CallEvent.AnswerTapped)
        device.take()

        // When
        device.receive(offer(ids[3]), ageMs = 1_000, ringId = 1)

        // Then
        assertEquals(CallPhase.ENDED, device.state.phase)
        assertEquals(CallOutcome.MISSED, device.state.ended?.outcome)
        assertEquals(
            listOf<CallEffect>(CallEffect.LogCall(CallLogEntry(ids[3], "conv-bob", CallDirection.INCOMING, CallMedia.AUDIO, CallOutcome.MISSED, connected = false))),
            device.take(),
        )
    }

    @Test
    fun `should end the generic ring at once when a stale offer drains over a live socket`() = runTest {
        // Given a ring wake with the socket still live
        val device = CallHarness(this)
        device.environment.keyguardLocked = true
        device.handle(wake(transitMs = 48_000))

        // When
        device.receive(offer(callId), ageMs = 50_000, ringId = 1)

        // Then
        assertEquals(CallPhase.ENDED, device.state.phase)
        assertEquals(CallOutcome.MISSED, device.state.ended?.outcome)
        assertTrue("the user is told, the screen is not up to say it", device.take().any { it is CallEffect.NotifyMissedCall })
    }

    private fun CallEffect.owesResult() = this is CallEffect.SendSignal || this is CallEffect.ReleaseIceServers || this is CallEffect.LogCall || this is CallEffect.DropCallLog
}
