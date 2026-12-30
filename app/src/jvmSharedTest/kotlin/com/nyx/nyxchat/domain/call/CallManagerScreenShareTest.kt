package com.nyx.nyxchat.domain.call

import com.nyx.nyxchat.domain.call.model.CallMedia
import com.nyx.nyxchat.domain.call.model.CallPhase
import com.nyx.nyxchat.domain.call.model.CallSignal
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Sharing the screen over the call's video sender, and viewing the peer's share (`docs/protocols/calls.md`, "Screen sharing"). */
class CallManagerScreenShareTest {

    @Test
    fun `should tell the peer only once the engine sends the screen, and again when it stops`() = runTest {
        // Given
        val device = CallHarness(this)
        val callId = device.callUntilActive(media = CallMedia.VIDEO)
        device.take()

        // When
        device.handle(CallEvent.SetScreenShare("screen-1"))
        val started = device.take()
        device.handle(CallEvent.ScreenShareChanged(callId, sharing = true))
        val announced = device.sent()
        device.take()
        device.handle(CallEvent.SetScreenShare(null))
        val stopping = device.take()
        device.handle(CallEvent.ScreenShareChanged(callId, sharing = false))

        // Then
        assertEquals(listOf<CallEffect>(CallEffect.SetScreenShare(callId, "screen-1")), started)
        assertEquals(listOf<CallSignal>(CallSignal.ScreenShare(callId, 2, sharing = true)), announced)
        assertEquals(listOf<CallEffect>(CallEffect.SetScreenShare(callId, null)), stopping)
        assertEquals(listOf<CallSignal>(CallSignal.ScreenShare(callId, 3, sharing = false)), device.sent())
        assertEquals(false, device.state.call?.screenSharing)
    }

    @Test
    fun `should show that we share while the engine sends the screen`() = runTest {
        // Given
        val device = CallHarness(this)
        val callId = device.callUntilActive(media = CallMedia.VIDEO)

        // When
        device.handle(CallEvent.ScreenShareChanged(callId, sharing = true))

        // Then
        assertEquals(true, device.state.call?.screenSharing)
    }

    @Test
    fun `should say nothing when a screen that did not start reports it is not shared`() = runTest {
        // Given
        val device = CallHarness(this)
        val callId = device.callUntilActive(media = CallMedia.VIDEO)
        device.take()

        // When
        val taken = device.handle(CallEvent.ScreenShareChanged(callId, sharing = false))

        // Then
        assertFalse(taken)
        assertTrue(device.sent().isEmpty())
    }

    @Test
    fun `should tell the peer when the share ends by itself`() = runTest {
        // Given
        val device = CallHarness(this)
        val callId = device.callUntilActive(media = CallMedia.VIDEO)
        device.handle(CallEvent.ScreenShareChanged(callId, sharing = true))
        device.take()

        // When
        device.handle(CallEvent.ScreenShareChanged(callId, sharing = false))

        // Then
        assertEquals(listOf<CallSignal>(CallSignal.ScreenShare(callId, 3, sharing = false)), device.sent())
    }

    @Test
    fun `should give an audio call a video section with the camera off, then share the screen once it is answered`() = runTest {
        // Given
        val device = CallHarness(this)
        val callId = device.callUntilActive()
        device.take()

        // When
        device.handle(CallEvent.SetScreenShare("window-7"))
        val create = device.taken<CallEffect.CreateRenegotiation>().single()
        device.handle(CallEvent.LocalDescriptionReady(callId, create.op, sdp("ours2")))
        device.take()
        device.receive(CallSignal.Answer(callId, 9, 2, CallMedia.AUDIO, sdp("theirs2")))

        // Then
        assertEquals(CallMedia.VIDEO, create.media)
        assertEquals(false, device.state.call?.cameraEnabled)
        assertTrue(device.take().contains(CallEffect.SetScreenShare(callId, "window-7")))
    }

    @Test
    fun `should not share before the call is connected`() = runTest {
        // Given
        val device = CallHarness(this)
        device.callUntilOffered(media = CallMedia.VIDEO)
        device.take()

        // When
        val taken = device.handle(CallEvent.SetScreenShare("screen-1"))

        // Then
        assertFalse(taken)
        assertTrue(device.take().isEmpty())
    }

    @Test
    fun `should show the peer's share while it says it shares, and drop a repeat`() = runTest {
        // Given
        val device = CallHarness(this)
        val callId = device.callUntilActive(media = CallMedia.VIDEO)

        // When
        val on = device.receive(CallSignal.ScreenShare(callId, 10, sharing = true))
        val shown = device.state.call?.remoteScreenSharing
        val repeated = device.receive(CallSignal.ScreenShare(callId, 11, sharing = true))
        device.receive(CallSignal.ScreenShare(callId, 12, sharing = false))

        // Then
        assertTrue(on)
        assertEquals(true, shown)
        assertFalse(repeated)
        assertEquals(false, device.state.call?.remoteScreenSharing)
    }

    @Test
    fun `should drop a screen share of a seq seen before`() = runTest {
        // Given
        val device = CallHarness(this)
        val callId = device.callUntilActive(media = CallMedia.VIDEO)
        device.receive(CallSignal.ScreenShare(callId, 10, sharing = true))

        // When
        val again = device.receive(CallSignal.ScreenShare(callId, 10, sharing = false))

        // Then
        assertFalse(again)
        assertEquals(true, device.state.call?.remoteScreenSharing)
    }

    @Test
    fun `should keep the newest screen share when the mediator delivers them out of order`() = runTest {
        // Given
        val device = CallHarness(this)
        val callId = device.callUntilActive(media = CallMedia.VIDEO)
        device.receive(CallSignal.ScreenShare(callId, 12, sharing = false))

        // When
        val late = device.receive(CallSignal.ScreenShare(callId, 11, sharing = true))

        // Then
        assertFalse(late)
        assertEquals(false, device.state.call?.remoteScreenSharing)
    }

    @Test
    fun `should take the screen down when the person stops while the call reconnects`() = runTest {
        // Given
        val device = CallHarness(this)
        val callId = device.callUntilActive(media = CallMedia.VIDEO)
        device.handle(CallEvent.ScreenShareChanged(callId, sharing = true))
        device.handle(CallEvent.IceFailed(callId))
        device.take()

        // When
        device.handle(CallEvent.SetScreenShare(null))

        // Then
        assertEquals(CallPhase.RECONNECTING, device.state.phase)
        assertEquals(listOf<CallEffect>(CallEffect.SetScreenShare(callId, null)), device.take())
    }

    @Test
    fun `should take down a screen whose start is still pending when the person stops`() = runTest {
        // Given
        val device = CallHarness(this)
        val callId = device.callUntilActive(media = CallMedia.VIDEO)
        device.handle(CallEvent.SetScreenShare("screen-1"))
        device.take()

        // When
        device.handle(CallEvent.SetScreenShare(null))

        // Then
        assertEquals(listOf<CallEffect>(CallEffect.SetScreenShare(callId, null)), device.take())
    }
}
