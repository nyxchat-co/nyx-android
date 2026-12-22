package com.nyx.nyxchat.data.call

import com.nyx.nyxchat.data.call.MediaFixtures.HOST
import com.nyx.nyxchat.data.call.MediaFixtures.RELAY_2_ADDRESS
import com.nyx.nyxchat.data.call.MediaFixtures.RELAY_2_BLANKED
import com.nyx.nyxchat.data.call.MediaFixtures.RELAY_BLANKED
import com.nyx.nyxchat.data.call.MediaFixtures.RELAY_RAW
import com.nyx.nyxchat.data.call.MediaFixtures.description
import com.nyx.nyxchat.domain.call.CallConstants
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * The last look at our own description before it leaves the device (`docs/protocols/calls.md`, "Media"): each rule
 * fails on its own minimal change to the canonical description, and a violation names the rule
 * only.
 */
class OutboundSdpCheckTest {

    @Test
    fun `should pass the canonical description and its variants`() {
        assertNull(OutboundSdpCheck.check(description()))
        assertNull("no candidate yet", OutboundSdpCheck.check(description(candidates = emptyList(), audioConnection = "0.0.0.0")))
        assertNull("c= on the second relay", OutboundSdpCheck.check(description(candidates = listOf(RELAY_BLANKED, RELAY_2_BLANKED), audioConnection = RELAY_2_ADDRESS)))
        assertNull("IPv6 blank", OutboundSdpCheck.check(description().replace("c=IN IP4 0.0.0.0", "c=IN IP6 ::")))
        assertNull("rtcp without address", OutboundSdpCheck.check(description().replace("a=rtcp:9 IN IP4 0.0.0.0", "a=rtcp:9")))
        assertNull("LF only", OutboundSdpCheck.check(description(lineEnd = "\n")))
        assertNull("video sending", OutboundSdpCheck.check(description(videoDirection = "sendrecv")))
    }

    @Test
    fun `should fail SIZE above the message limit and when empty`() {
        val base = description()
        val padded = base + "a=x-pad:" + "p".repeat(CallConstants.MAX_SDP_CHARS + 1 - base.length - "a=x-pad:".length)

        assertEquals(CallConstants.MAX_SDP_CHARS + 1, padded.length)
        assertEquals(SdpRule.SIZE, OutboundSdpCheck.check(padded))
        assertEquals(SdpRule.SIZE, OutboundSdpCheck.check(""))
    }

    @Test
    fun `should fail UFRAG without an ice-ufrag or with two different ones`() {
        assertEquals(SdpRule.UFRAG, OutboundSdpCheck.check(description().replace("a=ice-ufrag:Hq3b\r\n", "")))
        assertEquals(SdpRule.UFRAG, OutboundSdpCheck.check(description().replaceFirst("a=ice-ufrag:Hq3b", "a=ice-ufrag:Zz9z")))
    }

    @Test
    fun `should fail FINGERPRINT without a sha-256 fingerprint`() {
        assertEquals(SdpRule.FINGERPRINT, OutboundSdpCheck.check(description().replace(Regex("a=fingerprint:[^\r]*\r\n"), "")))
        assertEquals(SdpRule.FINGERPRINT, OutboundSdpCheck.check(description().replace("a=fingerprint:sha-256", "a=fingerprint:sha-1")))
    }

    @Test
    fun `should fail CANDIDATE_TYPE on any candidate that is not relay`() {
        assertEquals(SdpRule.CANDIDATE_TYPE, OutboundSdpCheck.check(description(candidates = listOf(RELAY_BLANKED, HOST))))
        assertEquals(SdpRule.CANDIDATE_TYPE, OutboundSdpCheck.check(description(candidates = listOf("candidate:1 1 udp 1 104.30.0.5"))))
    }

    @Test
    fun `should fail RELATED_ADDRESS on a relay candidate with a real related address`() {
        assertEquals(SdpRule.RELATED_ADDRESS, OutboundSdpCheck.check(description(candidates = listOf(RELAY_RAW))))
        assertEquals(SdpRule.RELATED_ADDRESS, OutboundSdpCheck.check(description(candidates = listOf("candidate:6 1 udp 41885439 104.30.0.5 61237 typ relay generation 0"))))
    }

    @Test
    fun `should fail CONNECTION_ADDRESS on a c= or rtcp address that is neither blank nor a relay candidate`() {
        assertEquals(SdpRule.CONNECTION_ADDRESS, OutboundSdpCheck.check(description(audioConnection = "192.168.1.20")))
        assertEquals(SdpRule.CONNECTION_ADDRESS, OutboundSdpCheck.check(description().replace("a=rtcp:9 IN IP4 0.0.0.0", "a=rtcp:50000 IN IP4 203.0.113.7")))
        assertEquals(SdpRule.CONNECTION_ADDRESS, OutboundSdpCheck.check(description().replace("t=0 0", "c=IN IP4 203.0.113.7\r\nt=0 0")))
        assertEquals(SdpRule.CONNECTION_ADDRESS, OutboundSdpCheck.check(description(candidates = emptyList())))
    }

    @Test
    fun `should fail AUDIO_CODECS on anything but opus in the audio section`() {
        listOf("0 PCMU/8000", "9 G722/8000", "126 telephone-event/8000", "63 red/48000/2", "13 CN/8000").forEach { extra ->
            assertEquals(extra, SdpRule.AUDIO_CODECS, OutboundSdpCheck.check(description(audioCodecs = listOf("111 opus/48000/2", extra))))
        }
        val staticType = description().replace("m=audio 61235 UDP/TLS/RTP/SAVPF 111", "m=audio 61235 UDP/TLS/RTP/SAVPF 111 0")
        assertEquals("a static payload type without rtpmap", SdpRule.AUDIO_CODECS, OutboundSdpCheck.check(staticType))
    }

    @Test
    fun `should fail VIDEO_CODECS on anything but VP8 and its rtx in the video section`() {
        listOf("98 H264/90000", "100 VP9/90000", "45 AV1/90000", "116 red/90000", "117 ulpfec/90000", "35 flexfec-03/90000").forEach { extra ->
            assertEquals(extra, SdpRule.VIDEO_CODECS, OutboundSdpCheck.check(description(videoCodecs = listOf("96 VP8/90000", "97 rtx/90000", extra))))
        }
    }

    @Test
    fun `should fail SHAPE on a third section, a section outside BUNDLE, or a section without rtcp-mux`() {
        val third = description() + "m=application 9 UDP/DTLS/SCTP webrtc-datachannel\r\nc=IN IP4 0.0.0.0\r\na=mid:2\r\n"
        assertEquals(SdpRule.SHAPE, OutboundSdpCheck.check(third))
        assertEquals(SdpRule.SHAPE, OutboundSdpCheck.check(description(bundle = "0")))
        assertEquals(SdpRule.SHAPE, OutboundSdpCheck.check(description().replaceFirst("a=rtcp-mux\r\n", "")))
        val reversed = description().replace("m=audio", "m=xaudio").replace("m=video", "m=audio").replace("m=xaudio", "m=video")
        assertEquals(SdpRule.SHAPE, OutboundSdpCheck.check(reversed))
        assertEquals(SdpRule.SHAPE, OutboundSdpCheck.check(description().substringBefore("m=video")))
    }
}
