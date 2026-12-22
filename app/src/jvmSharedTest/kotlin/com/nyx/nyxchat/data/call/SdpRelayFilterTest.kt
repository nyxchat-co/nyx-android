package com.nyx.nyxchat.data.call

import com.nyx.nyxchat.data.call.MediaFixtures.HOST
import com.nyx.nyxchat.data.call.MediaFixtures.PRFLX
import com.nyx.nyxchat.data.call.MediaFixtures.RELAY_ADDRESS
import com.nyx.nyxchat.data.call.MediaFixtures.RELAY_BLANKED
import com.nyx.nyxchat.data.call.MediaFixtures.RELAY_IPV6_BLANKED
import com.nyx.nyxchat.data.call.MediaFixtures.RELAY_IPV6_RAW
import com.nyx.nyxchat.data.call.MediaFixtures.RELAY_RAW
import com.nyx.nyxchat.data.call.MediaFixtures.SRFLX
import com.nyx.nyxchat.data.call.MediaFixtures.description
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Test

/** The SDP side of the candidate filter (`docs/protocols/calls.md`, "Media"): the only edits made to a description. */
class SdpRelayFilterTest {

    @Test
    fun `should keep only the relay candidates, blanked, and every other line byte for byte`() {
        val raw = withVideoCandidate(description(candidates = listOf(HOST, RELAY_RAW, SRFLX)), RELAY_IPV6_RAW, PRFLX)

        val result = SdpRelayFilter.filter(raw)

        val expected = withVideoCandidate(description(candidates = listOf(RELAY_BLANKED)), RELAY_IPV6_BLANKED)
        assertEquals(expected, result.sdp)
        assertEquals(3, result.dropped)
        assertEquals(listOf(RELAY_ADDRESS, "2606:4700:f1::5"), result.candidates.map { it.address })
    }

    @Test
    fun `should keep end-of-candidates`() {
        val raw = description(candidates = listOf(RELAY_RAW, HOST)).replace("a=ice-ufrag", "a=end-of-candidates\r\na=ice-ufrag")

        val result = SdpRelayFilter.filter(raw)

        assertEquals(description(candidates = listOf(RELAY_BLANKED)).replace("a=ice-ufrag", "a=end-of-candidates\r\na=ice-ufrag"), result.sdp)
        assertEquals(1, result.dropped)
    }

    @Test
    fun `should keep LF-only line ends as they are`() {
        val result = SdpRelayFilter.filter(description(candidates = listOf(HOST, RELAY_RAW), lineEnd = "\n"))

        assertEquals(description(candidates = listOf(RELAY_BLANKED), lineEnd = "\n"), result.sdp)
        assertFalse(result.sdp.contains('\r'))
    }

    @Test
    fun `should return a description without candidates unchanged`() {
        val raw = description(candidates = emptyList(), audioConnection = "0.0.0.0")

        val result = SdpRelayFilter.filter(raw)

        assertSame(raw, result.sdp)
        assertEquals(0, result.dropped)
    }

    @Test
    fun `should show no description text in toString`() {
        assertEquals("SdpFilterResult(chars=4, dropped=0, candidates=0)", SdpRelayFilter.filter("v=0\n").toString())
    }

    /** Adds [lines] as candidates of the video section, after its `a=mid:1`. */
    private fun withVideoCandidate(sdp: String, vararg lines: String): String = sdp.replace("a=mid:1\r\n", "a=mid:1\r\n" + lines.joinToString("") { "a=$it\r\n" })
}
