package com.nyx.nyxchat.data.pay

import org.junit.Assert.assertThrows
import org.junit.Test

/** The free month's client, work and path are in the foss flavour alone: the play build carries none of them. */
class PlayHasNoFreeMonthTest {
    @Test
    fun `the classes of the free month are not in the play build`() {
        listOf("IssuerFreeMonth", "PayTrialTransport", "TrialWork", "TrialReply").forEach { name ->
            assertThrows(name, ClassNotFoundException::class.java) { Class.forName("com.nyx.nyxchat.data.pay.$name") }
        }
    }
}
