package com.nyx.nyxchat.domain.call

import com.nyx.nyxchat.domain.call.model.CallEndReason
import com.nyx.nyxchat.domain.call.model.CallMedia
import com.nyx.nyxchat.domain.call.model.CallOutcome
import com.nyx.nyxchat.domain.call.model.CallPhase
import com.nyx.nyxchat.domain.call.model.CallSignal
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

/** A group call holds the device: a 1:1 offer is filed as missed with its notice and its caller is told nothing, and no 1:1 call starts. */
class CallManagerGroupCallBusyTest {
    private val callId = CallIds.MID_ID

    @Test
    fun `should file a missed call and send nothing for an offer that finds a group call on, at once or after its hold`() = runTest {
        for (heldFirst in listOf(false, true)) {
            // Given
            val device = CallHarness(this)
            device.environment.otherCallEngaged = !heldFirst

            // When
            device.receive(offer(callId), ageMs = if (heldFirst) 3_000 else 0)
            device.environment.otherCallEngaged = true
            device.advance(CallConstants.QUEUED_OFFER_HOLD_MS)
            device.receive(CallSignal.End(callId, 2, CallEndReason.TIMEOUT))

            // Then
            assertEquals(CallPhase.IDLE, device.state.phase)
            assertEquals(emptyList<CallSignal>(), device.sent())
            assertEquals(CallSeenMark.ENDED, device.seen.marks[callId])
            assertEquals(CallOutcome.MISSED, device.effects.filterIsInstance<CallEffect.LogCall>().last().entry.outcome)
            assertEquals(1, device.effects.count { it is CallEffect.NotifyMissedCall })
        }
    }

    @Test
    fun `should not start a call while a group call holds the device`() = runTest {
        // Given
        val device = CallHarness(this)
        device.environment.otherCallEngaged = true

        // When
        val started = device.handle(CallEvent.StartCall(BOB, CallMedia.AUDIO, warned = false))

        // Then
        assertFalse(started)
        assertEquals(CallPhase.IDLE, device.state.phase)
    }
}
