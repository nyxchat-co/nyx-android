package com.nyx.nyxchat.data.wake

import com.nyx.nyxchat.domain.tor.MaxAnonymityMode
import org.junit.Assert.assertEquals
import org.junit.Test

class WakeBootReceiverTest {

    private fun mode(on: Boolean, chosen: Boolean) = object : MaxAnonymityMode {
        override fun isOn() = on
        override val isLevelChosen = chosen
    }

    @Test
    fun `the stream starts only for a chosen Maximum level`() {
        val cases = listOf(
            Triple(true, true, true),
            Triple(true, false, false),
            Triple(false, true, false),
            Triple(false, false, false),
        )
        cases.forEach { (on, chosen, starts) ->
            assertEquals("on=$on chosen=$chosen", starts, WakeBootReceiver.startsStream(mode(on, chosen)))
        }
    }
}
