package com.nyx.nyxchat.data.network

import com.nyx.nyxchat.data.network.clearnetClient
import com.nyx.nyxchat.data.network.security.ClearnetGate
import com.nyx.nyxchat.data.tor.NoOnionDns
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.UnknownHostException

/**
 * The app's shared client never hands a `.onion` name to the system resolver, in release or debug:
 * the name would reach the phone's DNS server, which shows the mediator's onion address (or a link
 * in a chat) to whoever runs it. Onion hosts are dialled by `TorHttp` alone.
 */
class OnionDnsRatchetTest {

    @Test
    fun `the shared client resolves no onion name, in release and in debug`() {
        listOf(false, true).forEach { debug ->
            val client = clearnetClient(debug = debug, gate = ClearnetGate { false })

            assertTrue("debug=$debug", client.dns is NoOnionDns)
            assertThrows(UnknownHostException::class.java) { client.dns.lookup("fc5cbqcbiwv3tdg4gt57zrsagc776cg4xsrfsprjg4lbhmouniuc6iid.onion") }
        }
    }

    @Test
    fun `an ordinary name still goes to the resolver`() {
        val dns = NoOnionDns { listOf(java.net.InetAddress.getLoopbackAddress()) }

        assertEquals(listOf(java.net.InetAddress.getLoopbackAddress()), dns.lookup("mediator.nyxchat.co"))
    }
}
