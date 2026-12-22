package com.nyx.nyxchat.data.websocket

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class FrameDigestTest {

    @Test
    fun `should be the SHA-256 of the frame in lower-case hex`() {
        // The well-known digest of "abc"
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", FrameDigest.of("abc"))
    }

    @Test
    fun `should be the same for the same frame and differ for another`() {
        assertEquals(FrameDigest.of("frame-1"), FrameDigest.of("frame-1"))
        assertNotEquals(FrameDigest.of("frame-1"), FrameDigest.of("frame-2"))
    }
}
