package com.nyx.nyxchat.domain.hidden

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The reveal lives in process memory only, and the lock ends it. */
class HiddenRevealTest {

    @Test
    fun `it starts concealed, reveal opens it and conceal closes it`() {
        val reveal = HiddenReveal()
        assertFalse(reveal.revealed.value)

        reveal.reveal()
        assertTrue(reveal.revealed.value)

        reveal.conceal()
        assertFalse(reveal.revealed.value)
    }

    @Test
    fun `the app lock conceals it`() = runTest {
        val reveal = HiddenReveal()
        reveal.reveal()

        reveal.onLocked()

        assertFalse(reveal.revealed.value)
    }
}
