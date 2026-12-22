package com.nyx.nyxchat.data.call

/**
 * A description after [SdpRelayFilter]: [sdp], how many candidate lines were [dropped], and the
 * relay [candidates] it still holds, blanked. [toString] leaves the description out.
 */
internal class SdpFilterResult(val sdp: String, val dropped: Int, val candidates: List<CandidateLine>) {
    override fun toString(): String = "SdpFilterResult(chars=${sdp.length}, dropped=$dropped, candidates=${candidates.size})"
}

/**
 * The SDP side of the candidate filter (`docs/protocols/calls.md`, "Media"), and the only edit the design makes to
 * a description: every `a=candidate` line goes through [RelayCandidates.relayOnly] and is dropped
 * when it is not a relay candidate; every other line, and every line end, stays byte for byte.
 *
 * One function serves both sides. The sender counts a drop as a bug in its own configuration;
 * the receiver drops the peer's line without comment.
 */
internal object SdpRelayFilter {
    private const val CANDIDATE_LINE = "a=candidate:"

    fun filter(sdp: String): SdpFilterResult {
        if (!sdp.contains(CANDIDATE_LINE)) return SdpFilterResult(sdp, dropped = 0, candidates = emptyList())
        val out = StringBuilder(sdp.length)
        val kept = ArrayList<CandidateLine>()
        var dropped = 0
        var start = 0
        while (start < sdp.length) {
            val newline = sdp.indexOf('\n', start)
            val end = if (newline < 0) sdp.length else newline + 1
            val line = sdp.substring(start, end)
            val content = line.removeSuffix("\n").removeSuffix("\r")
            if (content.startsWith(CANDIDATE_LINE)) {
                val relay = RelayCandidates.relayCandidate(content)?.withBlankRelatedAddress()
                if (relay == null) {
                    dropped++
                } else {
                    kept += relay
                    out.append(relay.render()).append(line, content.length, line.length)
                }
            } else {
                out.append(line)
            }
            start = end
        }
        return SdpFilterResult(out.toString(), dropped, kept)
    }
}
