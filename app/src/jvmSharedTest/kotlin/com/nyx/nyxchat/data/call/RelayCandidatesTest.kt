package com.nyx.nyxchat.data.call

import com.nyx.nyxchat.data.call.MediaFixtures.HOST
import com.nyx.nyxchat.data.call.MediaFixtures.MDNS_HOST
import com.nyx.nyxchat.data.call.MediaFixtures.PRFLX
import com.nyx.nyxchat.data.call.MediaFixtures.RELAY_BLANKED
import com.nyx.nyxchat.data.call.MediaFixtures.RELAY_IPV6_BLANKED
import com.nyx.nyxchat.data.call.MediaFixtures.RELAY_IPV6_RAW
import com.nyx.nyxchat.data.call.MediaFixtures.RELAY_RAW
import com.nyx.nyxchat.data.call.MediaFixtures.RELAY_WITHOUT_RELATED
import com.nyx.nyxchat.data.call.MediaFixtures.RELAY_WITHOUT_RELATED_BLANKED
import com.nyx.nyxchat.data.call.MediaFixtures.SRFLX
import com.nyx.nyxchat.data.call.MediaFixtures.TCP_HOST
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The candidate filter of `docs/protocols/calls.md`, "Media", which the sender and the receiver both apply. */
class RelayCandidatesTest {

    @Test
    fun `should drop host, srflx and prflx candidates`() {
        listOf(HOST, SRFLX, PRFLX, MDNS_HOST, TCP_HOST).forEach { line ->
            assertNull(line, RelayCandidates.relayOnly(line))
            assertNull(line, RelayCandidates.relayOnly("a=$line"))
        }
    }

    @Test
    fun `should blank the related address of a relay candidate and keep every other token`() {
        assertEquals(RELAY_BLANKED, RelayCandidates.relayOnly(RELAY_RAW))
        assertEquals("a=$RELAY_BLANKED", RelayCandidates.relayOnly("a=$RELAY_RAW"))
    }

    @Test
    fun `should blank an IPv6 related address`() {
        assertEquals(RELAY_IPV6_BLANKED, RelayCandidates.relayOnly(RELAY_IPV6_RAW))
    }

    @Test
    fun `should insert a blank related address after typ relay when the line has none`() {
        assertEquals(RELAY_WITHOUT_RELATED_BLANKED, RelayCandidates.relayOnly(RELAY_WITHOUT_RELATED))
    }

    @Test
    fun `should change nothing when applied twice`() {
        listOf(RELAY_RAW, RELAY_IPV6_RAW, RELAY_WITHOUT_RELATED).forEach { line ->
            val once = RelayCandidates.relayOnly(line)
            assertEquals(line, once, once?.let(RelayCandidates::relayOnly))
        }
    }

    @Test
    fun `should fail closed on a line it cannot read`() {
        val malformed = listOf(
            "",
            "candidate:1 1 udp 41885439 104.30.0.5 61235 typ",
            "candidate:1 1 udp 41885439 104.30.0.5 typ relay 61235",
            "candidate:1 1 udp 41885439 104.30.0.5 61235 type relay",
            "candidate:1 1 udp 41885439 104.30.0.5 61235 typ relay raddr",
            "candidate:1 1 udp 41885439 104.30.0.5 61235 typ relay generation 0 network-id",
            "candidate:1  1 udp 41885439 104.30.0.5 61235 typ relay",
            "candidate:1 1 udp 41885439 104.30.0.5 61235 typ relay\r",
            "candidate:1 1 udp 41885439 104.30.0.5 70000 typ relay",
            "candidate:1 1 udp 41885439 relay.example.net 61235 typ relay",
            "candidate:1 1 udp 41885439 104.30.0.300 61235 typ relay",
            "candidate:1 x udp 41885439 104.30.0.5 61235 typ relay",
            "foundation:1 1 udp 41885439 104.30.0.5 61235 typ relay",
            "a=candidate:1 1 udp 41885439 104.30.0.5 61235 typ RELAY",
        )
        malformed.forEach { assertNull(it, RelayCandidates.relayOnly(it)) }
    }

    @Test
    fun `should read the address, the key and the ufrag of a candidate`() {
        val parsed = requireNotNull(RelayCandidates.parse(RELAY_RAW))

        assertEquals("relay", parsed.type)
        assertEquals("104.30.0.5", parsed.address)
        assertEquals("Hq3b", parsed.ufrag)
        assertEquals(parsed.key, requireNotNull(RelayCandidates.parse("a=" + requireNotNull(RelayCandidates.relayOnly(RELAY_RAW)))).key)
        assertNull(requireNotNull(RelayCandidates.parse(RELAY_WITHOUT_RELATED)).ufrag)
    }
}
