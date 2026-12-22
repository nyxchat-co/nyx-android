package com.nyx.nyxchat.data.call

import com.nyx.nyxchat.domain.call.CallConstants

/** The rule an outbound description broke; the name is all a log or a test may show of it. */
internal enum class SdpRule {
    /** Empty, or longer than `CallConstants.MAX_SDP_CHARS`. */
    SIZE,

    /** Two m-sections, audio then video, one BUNDLE group over both mids, `a=rtcp-mux` on each. */
    SHAPE,

    /** No `a=ice-ufrag`, or two different ones. */
    UFRAG,

    /** No `a=fingerprint`, or one that is not sha-256. */
    FINGERPRINT,

    /** A candidate that is not a relay candidate at an IP literal, or that cannot be read. */
    CANDIDATE_TYPE,

    /** A relay candidate whose related address is not `0.0.0.0` port `0`. */
    RELATED_ADDRESS,

    /** A `c=` or `a=rtcp` address that is neither blank nor the address of one of this description's relay candidates. */
    CONNECTION_ADDRESS,

    /** A payload type in the audio section that is not Opus. */
    AUDIO_CODECS,

    /** A payload type in the video section that is not VP8 or its rtx. */
    VIDEO_CODECS,
}

/**
 * The last look at our own description before it leaves the device, after the sender's
 * [SdpRelayFilter] (`docs/protocols/calls.md`, "Media"). A description that breaks a rule is not sent: the engine
 * reports `MediaFailed` with [SdpRule] as the only detail. Nothing here edits the description;
 * a non-relay address on a `c=` or `a=rtcp` line fails it rather than being rewritten.
 */
internal object OutboundSdpCheck {
    private val BLANK_ADDRESSES = setOf("0.0.0.0", "::")

    private const val FINGERPRINT = "a=fingerprint:"
    private const val SHA_256 = "a=fingerprint:sha-256 "

    /** The first rule [sdp] breaks, in the order of [SdpRule], or null when it may be sent. */
    fun check(sdp: String): SdpRule? {
        if (sdp.isEmpty() || sdp.length > CallConstants.MAX_SDP_CHARS) return SdpRule.SIZE
        val lines = sdp.lineSequence().map { it.removeSuffix("\r") }.filter { it.isNotEmpty() }.toList()
        val session = lines.takeWhile { !it.startsWith("m=") }
        val sections = sections(lines.drop(session.size))
        val candidates = lines.filter { it.startsWith("a=candidate:") }.map(RelayCandidates::parse)
        val relayAddresses = candidates.mapNotNull { it?.takeIf(CandidateLine::isRelay)?.address }.toSet()
        return when {
            !hasShape(session, sections) -> SdpRule.SHAPE
            !hasOneUfrag(lines) -> SdpRule.UFRAG
            !hasSha256Fingerprint(lines) -> SdpRule.FINGERPRINT
            candidates.any { it == null || !it.isRelay || !RelayCandidates.isIpLiteral(it.address) } -> SdpRule.CANDIDATE_TYPE
            candidates.filterNotNull().any { it.relatedAddress != CandidateLine.BLANK_ADDRESS || it.relatedPort != CandidateLine.BLANK_PORT } -> SdpRule.RELATED_ADDRESS
            !lines.all { connectionAddressAllowed(it, relayAddresses) } -> SdpRule.CONNECTION_ADDRESS
            !codecsAllowed(sections[0], CallCodecs.AUDIO) -> SdpRule.AUDIO_CODECS
            !codecsAllowed(sections[1], CallCodecs.VIDEO) -> SdpRule.VIDEO_CODECS
            else -> null
        }
    }

    /** Splits the media part into its m-sections, each starting with its `m=` line. */
    private fun sections(media: List<String>): List<List<String>> {
        val sections = mutableListOf<MutableList<String>>()
        media.forEach { line ->
            if (line.startsWith("m=")) sections += mutableListOf(line) else sections.lastOrNull()?.add(line)
        }
        return sections
    }

    private fun hasShape(session: List<String>, sections: List<List<String>>): Boolean {
        if (sections.size != 2) return false
        if (!sections[0][0].startsWith("m=audio ") || !sections[1][0].startsWith("m=video ")) return false
        if (sections.any { "a=rtcp-mux" !in it }) return false
        val mids = sections.map { section -> section.filter { it.startsWith("a=mid:") }.map { it.removePrefix("a=mid:") } }
        if (mids.any { it.size != 1 }) return false
        val groups = session.filter { it.startsWith("a=group:BUNDLE") }
        if (groups.size != 1) return false
        val bundled = groups.single().removePrefix("a=group:BUNDLE").trim().split(' ').filter { it.isNotEmpty() }
        return bundled.size == 2 && bundled.toSet() == mids.flatten().toSet()
    }

    private fun hasOneUfrag(lines: List<String>): Boolean {
        val ufrags = lines.filter { it.startsWith("a=ice-ufrag:") }.map { it.removePrefix("a=ice-ufrag:").trim() }
        return ufrags.isNotEmpty() && ufrags.all { it.isNotEmpty() && it == ufrags.first() }
    }

    private fun hasSha256Fingerprint(lines: List<String>): Boolean {
        val fingerprints = lines.filter { it.startsWith(FINGERPRINT) }
        return fingerprints.isNotEmpty() && fingerprints.all { it.startsWith(SHA_256) }
    }

    /** True for a line that is neither `c=` nor `a=rtcp:`, or whose address is blank or one of [relayAddresses]. */
    private fun connectionAddressAllowed(line: String, relayAddresses: Set<String>): Boolean {
        val address = when {
            line.startsWith("c=") -> connectionLineAddress(line.removePrefix("c="))
            line.startsWith("a=rtcp:") -> {
                val parts = line.removePrefix("a=rtcp:").split(' ')
                if (parts.size == 1) return true
                if (parts.size != 4) return false
                connectionLineAddress(parts.drop(1).joinToString(" "))
            }
            else -> return true
        }
        return address != null && (address in BLANK_ADDRESSES || address in relayAddresses)
    }

    /** The address of `IN IP4 <address>` or `IN IP6 <address>`, or null for any other form. */
    private fun connectionLineAddress(value: String): String? {
        val parts = value.split(' ')
        if (parts.size != 3 || parts[0] != "IN" || parts[1] !in setOf("IP4", "IP6")) return null
        return parts[2]
    }

    /** Every payload type on the section's `m=` line has an `a=rtpmap` whose encoding is in [allowed], and so has every `a=rtpmap`. */
    private fun codecsAllowed(section: List<String>, allowed: Set<String>): Boolean {
        val payloadTypes = section[0].split(' ').drop(3)
        val encodings = section.filter { it.startsWith("a=rtpmap:") }.associate { line ->
            val value = line.removePrefix("a=rtpmap:")
            value.substringBefore(' ') to value.substringAfter(' ', missingDelimiterValue = "").substringBefore('/').lowercase()
        }
        return payloadTypes.isNotEmpty() &&
            payloadTypes.all { encodings[it] in allowed } &&
            encodings.values.all { it in allowed }
    }
}
