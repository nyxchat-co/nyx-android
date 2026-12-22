package com.nyx.nyxchat.data.call

import com.nyx.nyxchat.domain.call.model.IceCandidate

/**
 * Candidate lines and session descriptions in the shape libwebrtc writes them (Unified Plan,
 * max-bundle, rtcp-mux, an audio and a video section). The addresses come from the documentation
 * ranges and from a TURN relay's public range.
 */
internal object MediaFixtures {
    const val UFRAG = "Hq3b"

    /** A relay candidate as libwebrtc trickles it: the related address is our public mapped address. */
    const val RELAY_RAW = "candidate:2999745851 1 udp 41885439 104.30.0.5 61235 typ relay raddr 203.0.113.7 rport 50000 generation 0 ufrag Hq3b network-id 1 network-cost 10"
    const val RELAY_BLANKED = "candidate:2999745851 1 udp 41885439 104.30.0.5 61235 typ relay raddr 0.0.0.0 rport 0 generation 0 ufrag Hq3b network-id 1 network-cost 10"
    const val RELAY_ADDRESS = "104.30.0.5"

    /** A second relay candidate (TURN over TCP to the relay), already blanked. */
    const val RELAY_2_BLANKED = "candidate:3109652233 1 udp 25108223 104.30.0.6 61240 typ relay raddr 0.0.0.0 rport 0 generation 0 ufrag Hq3b network-id 1 network-cost 10"
    const val RELAY_2_ADDRESS = "104.30.0.6"

    const val RELAY_IPV6_RAW = "candidate:5 1 udp 41886207 2606:4700:f1::5 61236 typ relay raddr 2001:db8::7 rport 50001 generation 0 network-id 2 network-cost 900"
    const val RELAY_IPV6_BLANKED = "candidate:5 1 udp 41886207 2606:4700:f1::5 61236 typ relay raddr 0.0.0.0 rport 0 generation 0 network-id 2 network-cost 900"
    const val RELAY_WITHOUT_RELATED = "candidate:6 1 udp 41885439 104.30.0.7 61237 typ relay generation 0"
    const val RELAY_WITHOUT_RELATED_BLANKED = "candidate:6 1 udp 41885439 104.30.0.7 61237 typ relay raddr 0.0.0.0 rport 0 generation 0"

    const val HOST = "candidate:1467250027 1 udp 2122260223 192.168.1.20 46243 typ host generation 0 network-id 1 network-cost 10"
    const val SRFLX = "candidate:842163049 1 udp 1686052607 203.0.113.7 50000 typ srflx raddr 192.168.1.20 rport 46243 generation 0 network-id 1 network-cost 10"
    const val PRFLX = "candidate:3 1 udp 1845501695 203.0.113.9 40000 typ prflx raddr 192.168.1.30 rport 40000 generation 0"
    const val MDNS_HOST = "candidate:1 1 udp 2122260223 4b9a6c2e-1d1f-4c5e-9d3f-2f0b6a7c8d9e.local 54321 typ host generation 0"
    const val TCP_HOST = "candidate:4 1 tcp 1518280447 192.168.1.20 9 typ host tcptype active generation 0"

    private const val FINGERPRINT =
        "a=fingerprint:sha-256 4A:AD:B9:B1:3F:82:18:3B:54:02:12:DF:3E:5D:49:6B:19:E5:7C:AB:3B:CE:5A:2B:9E:2D:A0:2B:52:4C:0E:91"

    /**
     * A local description as libwebrtc writes it once gathering has started: [candidates] in the
     * audio section (bundled onto one transport), the audio section's `c=` moved onto
     * [audioConnection], and the video transceiver inactive with VP8 and its rtx.
     */
    fun description(
        ufrag: String = UFRAG,
        candidates: List<String> = listOf(RELAY_BLANKED),
        audioConnection: String = RELAY_ADDRESS,
        audioCodecs: List<String> = listOf("111 opus/48000/2"),
        videoCodecs: List<String> = listOf("96 VP8/90000", "97 rtx/90000"),
        videoDirection: String = "inactive",
        bundle: String = "0 1",
        lineEnd: String = "\r\n",
    ): String {
        val audioTypes = audioCodecs.joinToString(" ") { it.substringBefore(' ') }
        val videoTypes = videoCodecs.joinToString(" ") { it.substringBefore(' ') }
        val lines = buildList {
            add("v=0")
            add("o=- 4215775240449105457 2 IN IP4 127.0.0.1")
            add("s=-")
            add("t=0 0")
            add("a=group:BUNDLE $bundle")
            add("a=extmap-allow-mixed")
            add("a=msid-semantic: WMS")
            add("m=audio 61235 UDP/TLS/RTP/SAVPF $audioTypes")
            add("c=IN IP4 $audioConnection")
            add("a=rtcp:9 IN IP4 0.0.0.0")
            candidates.forEach { add("a=$it") }
            add("a=ice-ufrag:$ufrag")
            add("a=ice-pwd:Gkx5YkR0yZqpHm3cFvQ1Jd2K")
            add("a=ice-options:trickle")
            add(FINGERPRINT)
            add("a=setup:actpass")
            add("a=mid:0")
            add("a=extmap:1 urn:ietf:params:rtp-hdrext:ssrc-audio-level")
            add("a=extmap:3 http://www.ietf.org/id/draft-holmer-rmcat-transport-wide-cc-extensions-01")
            add("a=extmap:4 urn:ietf:params:rtp-hdrext:sdes:mid")
            add("a=sendrecv")
            add("a=msid:- audio0")
            add("a=rtcp-mux")
            add("a=rtcp-rsize")
            audioCodecs.forEach { add("a=rtpmap:$it") }
            add("a=rtcp-fb:111 transport-cc")
            add("a=fmtp:111 minptime=10;useinbandfec=1")
            add("a=ssrc:1001 cname:Qx3vYt7m")
            add("a=ssrc:1001 msid:- audio0")
            add("m=video 9 UDP/TLS/RTP/SAVPF $videoTypes")
            add("c=IN IP4 0.0.0.0")
            add("a=rtcp:9 IN IP4 0.0.0.0")
            add("a=ice-ufrag:$ufrag")
            add("a=ice-pwd:Gkx5YkR0yZqpHm3cFvQ1Jd2K")
            add("a=ice-options:trickle")
            add(FINGERPRINT)
            add("a=setup:actpass")
            add("a=mid:1")
            add("a=extmap:4 urn:ietf:params:rtp-hdrext:sdes:mid")
            add("a=$videoDirection")
            add("a=rtcp-mux")
            add("a=rtcp-rsize")
            videoCodecs.forEach { add("a=rtpmap:$it") }
            add("a=rtcp-fb:96 goog-remb")
            add("a=rtcp-fb:96 transport-cc")
            add("a=rtcp-fb:96 nack pli")
            add("a=fmtp:97 apt=96")
        }
        return lines.joinToString(lineEnd, postfix = lineEnd)
    }

    /** The peer's relay candidate, as its own sender filter left it. */
    const val PEER_RELAY = "candidate:77 1 udp 41885439 104.31.0.9 62000 typ relay raddr 0.0.0.0 rport 0 generation 0"
    const val PEER_RELAY_ADDRESS = "104.31.0.9"

    fun ice(line: String, mid: String = "0", index: Int = 0): IceCandidate = IceCandidate(line, mid, index)

    /** A `getStats` snapshot whose one transport selected the pair of the given local and remote candidates. */
    fun stats(
        localType: String = "relay",
        localAddress: String = RELAY_ADDRESS,
        remoteType: String = "relay",
        remoteAddress: String = PEER_RELAY_ADDRESS,
    ): List<StatEntry> = listOf(
        StatEntry("transport", "T1", mapOf("selectedCandidatePairId" to "CP1")),
        StatEntry("candidate-pair", "CP1", mapOf("transportId" to "T1", "localCandidateId" to "L1", "remoteCandidateId" to "R1", "state" to "succeeded", "nominated" to true)),
        StatEntry("local-candidate", "L1", mapOf("candidateType" to localType, "address" to localAddress, "relayProtocol" to "udp")),
        StatEntry("remote-candidate", "R1", mapOf("candidateType" to remoteType, "address" to remoteAddress)),
    )

    /** A blanked relay candidate number [n] of the description whose ufrag is [ufrag], at 104.30.1.n. */
    fun relay(n: Int, ufrag: String = UFRAG): String = "candidate:$n 1 udp 41885439 104.30.1.$n ${50_000 + n} typ relay raddr 0.0.0.0 rport 0 generation 0 ufrag $ufrag network-id 1 network-cost 10"
}
