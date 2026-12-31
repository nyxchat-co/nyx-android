package com.nyx.nyxchat.data.sync

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PairDialsTest {

    private val dials = PairDials()

    @Test
    fun `only the one link-up a dial of the sweep brought is the sweep's`() {
        assertFalse("a wake, or a link dialled again after it closed", dials.take("a"))

        dials.sweeping("a")
        assertTrue(dials.take("a"))
        assertFalse("used once", dials.take("a"))

        dials.sweeping("a")
        dials.sweepFailed("a")
        assertFalse(dials.take("a"))
    }

    @Test
    fun `a link-up the person asked for is not the sweep's, whichever dialled first`() {
        for (personFirst in listOf(true, false)) {
            if (personFirst) dials.forPerson("a")
            dials.sweeping("a")
            if (!personFirst) dials.forPerson("a")

            assertFalse(dials.take("a"))
        }
        dials.sweeping("a")
        assertTrue(dials.take("a"))
    }

    @Test
    fun `the opening of a chat marks one link-up, and none once the chat has left the screen`() {
        dials.opening("a")
        assertTrue(dials.opened("a"))
        assertFalse("a link dialled again after its socket closed", dials.opened("a"))

        dials.opening("a")
        dials.closed("a")
        assertFalse(dials.opened("a"))

        dials.opening("a")
        dials.sweeping("b")
        dials.forget()
        assertFalse("the session is over", dials.opened("a"))
        assertFalse(dials.take("b"))
    }
}
