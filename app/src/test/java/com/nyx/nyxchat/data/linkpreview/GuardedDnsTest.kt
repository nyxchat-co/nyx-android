package com.nyx.nyxchat.data.linkpreview

import okhttp3.Dns
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress
import java.net.UnknownHostException

/** Which addresses a link preview may be fetched from: public ones only. */
class GuardedDnsTest {

    private fun refused(literal: String) = GuardedDns.isRefused(InetAddress.getByName(literal))

    @Test
    fun `refuses private, loopback, link-local, CGNAT, multicast and reserved IPv4 ranges`() {
        listOf(
            "0.0.0.0", "0.1.2.3", "10.0.0.1", "10.255.255.255", "127.0.0.1", "127.1.2.3", "100.64.0.1", "100.127.255.254",
            "169.254.169.254", "172.16.0.1", "172.31.255.255", "192.168.1.1", "192.0.0.1", "192.0.2.1", "198.18.0.1",
            "198.19.255.255", "198.51.100.1", "203.0.113.1", "224.0.0.1", "239.255.255.255", "240.0.0.1", "255.255.255.255",
        ).forEach { assertTrue("$it should be refused", refused(it)) }
    }

    @Test
    fun `allows public IPv4 addresses next to the refused blocks`() {
        listOf("8.8.8.8", "1.1.1.1", "100.63.255.255", "100.128.0.1", "172.15.255.255", "172.32.0.1", "198.17.255.255", "198.20.0.1", "93.184.216.34")
            .forEach { assertFalse("$it should be allowed", refused(it)) }
    }

    @Test
    fun `refuses loopback, unspecified, ULA, link-local, site-local and multicast IPv6`() {
        listOf("::1", "::", "fc00::1", "fd12:3456:789a::1", "fe80::1", "fec0::1", "ff02::1", "2001:db8::1")
            .forEach { assertTrue("$it should be refused", refused(it)) }
    }

    @Test
    fun `refuses IPv6 that wraps a private IPv4 address`() {
        listOf(
            "::ffff:127.0.0.1", "::ffff:10.0.0.1", "::ffff:192.168.1.1", "::ffff:169.254.169.254", "::ffff:100.64.0.1",
            "::127.0.0.1", "64:ff9b::7f00:1", "64:ff9b::a00:1", "2002:7f00:1::1", "2002:c0a8:101::1",
        ).forEach { assertTrue("$it should be refused", refused(it)) }
    }

    @Test
    fun `allows a public IPv6 address and IPv6 wrapping a public IPv4 address`() {
        listOf("2606:4700:4700::1111", "::ffff:8.8.8.8", "2002:808:808::1").forEach { assertFalse("$it should be allowed", refused(it)) }
    }

    @Test
    fun `one refused address among public ones refuses the name`() {
        val dns = GuardedDns(Dns { listOf(InetAddress.getByName("8.8.8.8"), InetAddress.getByName("10.0.0.1")) })

        assertThrowsUnknownHost { dns.lookup("example.org") }
    }

    @Test
    fun `an empty answer is refused and a public one passes through`() {
        assertThrowsUnknownHost { GuardedDns(Dns { emptyList() }).lookup("example.org") }
        val addresses = listOf(InetAddress.getByName("8.8.8.8"))
        assertEquals(addresses, GuardedDns(Dns { addresses }).lookup("example.org"))
    }

    @Test
    fun `the refusal names no host`() {
        val dns = GuardedDns(Dns { listOf(InetAddress.getByName("127.0.0.1")) })

        try {
            dns.lookup("secret.example.org")
        } catch (e: UnknownHostException) {
            assertFalse(e.message.orEmpty().contains("secret"))
            return
        }
        throw AssertionError("expected a refusal")
    }

    private fun assertThrowsUnknownHost(block: () -> Unit) {
        try {
            block()
        } catch (e: UnknownHostException) {
            return
        }
        throw AssertionError("expected UnknownHostException")
    }

    @Test
    fun `an onion name is refused without asking the resolver`() {
        val asked = mutableListOf<String>()
        val dns = GuardedDns(
            Dns { name ->
                asked += name
                listOf(InetAddress.getByName("8.8.8.8"))
            },
        )

        listOf("example.onion", "A.B.ONION", "x.onion.").forEach { name ->
            assertThrowsUnknownHost { dns.lookup(name) }
        }

        assertEquals(emptyList<String>(), asked)
    }
}
