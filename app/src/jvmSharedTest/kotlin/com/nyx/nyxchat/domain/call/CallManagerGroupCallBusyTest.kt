package com.nyx.nyxchat.domain.call

import com.nyx.nyxchat.domain.call.model.CallEndReason
import com.nyx.nyxchat.domain.call.model.CallMedia
import com.nyx.nyxchat.domain.call.model.CallOutcome
import com.nyx.nyxchat.domain.call.model.CallPhase
import com.nyx.nyxchat.domain.call.model.CallSignal
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** A group call holds the device: a 1:1 offer is answered busy and filed as missed, and no 1:1 call starts. */
class CallManagerGroupCallBusyTest {
    private val callId = CallIds.MID_ID

    @Test
    fun `should answer busy and file a missed call when an offer arrives during a group call`() = runTest {
        // Given
        val device = CallHarness(this)
        device.environment.otherCallEngaged = true

        // When
        val taken = device.receive(offer(callId, CallMedia.AUDIO))

        // Then
        assertTrue(taken)
        assertEquals(CallPhase.IDLE, device.state.phase)
        val ends = device.sent().filterIsInstance<CallSignal.End>()
        assertEquals(listOf(CallEndReason.BUSY), ends.map { it.reason })
        assertEquals(CallSeenMark.ENDED, device.seen.marks[callId])
        assertTrue(device.effects.any { it is CallEffect.LogCall && it.entry.outcome == CallOutcome.MISSED })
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
