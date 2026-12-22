package com.nyx.nyxchat.data.gcall

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CameraFacingTest {

    @Test
    fun `should mirror the front preview of a group call after one flipped to the back camera`() {
        // Given - a call that ended on the back camera
        val facing = CameraFacing()
        facing.flip()
        assertFalse(facing.mirrors(null))

        // When - the next call starts
        facing.reset()

        // Then
        assertTrue(facing.mirrors(null))
        facing.flip()
        assertFalse(facing.front)
    }

    @Test
    fun `should mirror the cameras of others whatever ours faces`() {
        val facing = CameraFacing().apply { flip() }

        assertTrue(facing.mirrors("p"))
    }
}
