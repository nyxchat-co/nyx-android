package com.nyx.nyxchat.di

import com.nyx.nyxchat.data.tor.OnionFixtures
import com.nyx.nyxchat.data.tor.OnionHosts
import com.nyx.nyxchat.data.tor.onionHostsOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** [onionHostsOf]: a build's list is read, and a bad one is no list at all, never an exception in the Hilt graph. */
class TorModuleTest {

    @Test
    fun `a valid list is read in order`() {
        val hosts = onionHostsOf("${OnionFixtures.LIVE},${OnionFixtures.SPARE}")

        assertEquals(listOf(OnionFixtures.LIVE, OnionFixtures.SPARE), hosts.hosts)
    }

    @Test
    fun `an empty list is no host`() {
        assertTrue(onionHostsOf("").isEmpty)
    }

    @Test
    fun `a list that does not parse degrades to no host and does not throw`() {
        listOf("not-an-onion-address", "${OnionFixtures.LIVE},", "${OnionFixtures.LIVE},${OnionFixtures.LIVE}").forEach { raw ->
            assertEquals(raw, OnionHosts.NONE, onionHostsOf(raw))
        }
    }
}
