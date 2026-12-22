package com.nyx.nyxchat.data.tor

import com.nyx.nyxchat.data.network.clearnetClient
import com.nyx.nyxchat.data.network.security.ClearnetGate
import okhttp3.Dns
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.net.InetAddress
import java.net.UnknownHostException

class NoOnionDnsTest {
    private val onion = "a".repeat(56) + ".onion"

    @Test
    fun `an onion name is never handed to the delegate`() {
        val asked = mutableListOf<String>()
        val dns = NoOnionDns(
            Dns { name ->
                asked += name
                emptyList()
            },
        )

        assertThrows(UnknownHostException::class.java) { dns.lookup(onion) }
        assertEquals(emptyList<String>(), asked)
    }

    @Test
    fun `any other name goes to the delegate`() {
        val answer = listOf(InetAddress.getLoopbackAddress())

        assertEquals(answer, NoOnionDns(Dns { answer }).lookup("example.test"))
    }

    @Test
    fun `the shared client resolves no onion name`() {
        val client = clearnetClient(debug = false, gate = ClearnetGate { false })

        assertThrows(UnknownHostException::class.java) { client.dns.lookup(onion) }
    }
}
