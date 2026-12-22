package com.nyx.nyxchat.domain.websocket.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Test

class AckResultTest {

    @Test
    fun `an ACK returns normally`() {
        AckResult.Acked.requireAcked()
    }

    @Test
    fun `a NACK throws its code, a frame the mediator refused had no effect`() {
        val thrown = assertThrows(MediatorNackedException::class.java) {
            AckResult.Nacked(NackCode.RATE_LIMITED, 12).requireAcked()
        }
        assertEquals(NackCode.RATE_LIMITED, thrown.code)
        assertEquals(12L, thrown.retryAfterSeconds)
    }

    @Test
    fun `a written frame whose answer did not come throws SendUnconfirmedException`() {
        assertThrows(SendUnconfirmedException::class.java) { AckResult.TimedOut.requireAcked() }
        assertThrows(SendUnconfirmedException::class.java) { AckResult.Failed("socket dropped").requireAcked() }
    }

    @Test
    fun `a frame that was never written throws a plain IllegalStateException`() {
        val thrown = assertThrows(IllegalStateException::class.java) { AckResult.NotConnected.requireAcked() }
        assertFalse(thrown is SendUnconfirmedException)
    }
}
