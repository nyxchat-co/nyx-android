package com.nyx.nyxchat.domain.websocket.model

import com.nyx.nyxchat.utils.logging.Logger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

/**
 * What a frame refused for its size tells the callers that catch it and the logs they write it to.
 */
class FrameTooLargeExceptionTest {

    @Test
    fun `should carry the two sizes only, grouped so the log sanitiser keeps them`() {
        // Given
        val refused = FrameTooLargeException(frameBytes = 786_433, limitBytes = 786_432)

        // Then - a bare six-digit number would be redacted as a PIN
        assertEquals("Frame of 786,433 bytes is over the 786,432-byte budget", refused.message)
        assertEquals(refused.message, Logger.sanitize(refused.message.orEmpty()))
    }

    @Test
    fun `should be neither an IllegalStateException nor an IllegalArgumentException`() {
        // A send that throws IllegalStateException reads as a lost connection, and toAppError
        // reads IllegalArgumentException as invalid input
        val refused: Throwable = FrameTooLargeException(frameBytes = 786_433, limitBytes = 786_432)

        assertFalse(refused is IllegalStateException)
        assertFalse(refused is IllegalArgumentException)
    }
}
