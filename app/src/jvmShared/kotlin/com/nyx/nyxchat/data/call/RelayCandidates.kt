package com.nyx.nyxchat.data.call

/**
 * One ICE candidate line, read by the positional grammar of RFC 8839 §5.1:
 * `candidate:<foundation> <component> <transport> <priority> <address> <port> typ <type>`
 * followed by name/value pairs (`raddr`, `rport`, `generation`, `ufrag`, `network-id`, …).
 *
 * [toString] leaves the line out: no log may carry a candidate (`docs/protocols/calls.md`, "Mediator control plane").
 */
internal class CandidateLine(
    /** `candidate:` or `a=candidate:`, as the line had it. */
    private val prefix: String,
    private val foundation: String,
    private val component: String,
    private val transport: String,
    private val priority: String,
    val address: String,
    private val port: String,
    val type: String,
    private val extensions: List<Pair<String, String>>,
) {
    /**
     * What names one candidate across our description and our trickled lines: libwebrtc writes
     * the `ufrag` attribute only on the trickled form, so the whole line cannot.
     */
    val key: String get() = "$foundation $component ${transport.lowercase()} $address $port"

    /** The `ufrag` attribute, which libwebrtc writes on trickled candidates; null when absent. */
    val ufrag: String? get() = extensions.firstOrNull { it.first == UFRAG }?.second

    val isRelay: Boolean get() = type == RELAY

    /** The `raddr` and `rport` values, or null when the line has none. */
    val relatedAddress: String? get() = extensions.firstOrNull { it.first == RADDR }?.second
    val relatedPort: String? get() = extensions.firstOrNull { it.first == RPORT }?.second

    /** This line with `raddr 0.0.0.0 rport 0` right after `typ`, and every other attribute as it was. */
    fun withBlankRelatedAddress(): CandidateLine = CandidateLine(
        prefix, foundation, component, transport, priority, address, port, type,
        listOf(RADDR to BLANK_ADDRESS, RPORT to BLANK_PORT) + extensions.filter { it.first != RADDR && it.first != RPORT },
    )

    fun render(): String = buildString {
        append(prefix).append(foundation)
        listOf(component, transport, priority, address, port, TYP, type).forEach { append(' ').append(it) }
        extensions.forEach { (name, value) -> append(' ').append(name).append(' ').append(value) }
    }

    override fun toString(): String = "CandidateLine(type=$type)"

    companion object {
        const val RELAY = "relay"
        const val TYP = "typ"
        const val RADDR = "raddr"
        const val RPORT = "rport"
        const val UFRAG = "ufrag"
        const val BLANK_ADDRESS = "0.0.0.0"
        const val BLANK_PORT = "0"
    }
}

/**
 * The candidate filter of `docs/protocols/calls.md`, "Media", the same on both sides: the sender applies it to its
 * own description and trickled candidates, the receiver to the peer's before
 * `setRemoteDescription` and `addIceCandidate`.
 *
 * A candidate survives only when it is a well-formed `typ relay` line whose address is an IP
 * literal; everything else, including anything this strict parser cannot read, is dropped (fail
 * closed). A surviving candidate's related address is rewritten to `0.0.0.0` port `0`: a relay
 * candidate's related address is the device's public mapped address, and blanking it does not
 * rely on libwebrtc's own candidate sanitising.
 */
internal object RelayCandidates {
    private const val PREFIX = "candidate:"
    private const val SDP_PREFIX = "a=candidate:"
    private const val FIXED_TOKENS = 8
    private const val MAX_PORT = 65_535

    private val FOUNDATION = Regex("""[A-Za-z0-9+/]{1,32}""")
    private val COMPONENT = Regex("""[0-9]{1,3}""")
    private val TRANSPORT = Regex("""[A-Za-z][A-Za-z0-9-]{0,15}""")
    private val PRIORITY = Regex("""[0-9]{1,10}""")
    private val PORT = Regex("""[0-9]{1,5}""")
    private val TYPE = Regex("""[a-z]{1,16}""")
    private val ATTRIBUTE_NAME = Regex("""[A-Za-z0-9-]{1,32}""")
    private val IPV4 = Regex("""(?:25[0-5]|2[0-4][0-9]|1[0-9]{2}|[1-9]?[0-9])(?:\.(?:25[0-5]|2[0-4][0-9]|1[0-9]{2}|[1-9]?[0-9])){3}""")
    private val IPV6 = Regex("""[0-9A-Fa-f:.]{2,45}""")

    /**
     * Reads [line], with or without the `a=` prefix, or returns null when it does not follow the
     * grammar: one space between tokens, `typ` in its place, printable ASCII only, and name/value
     * pairs after the type.
     */
    fun parse(line: String): CandidateLine? {
        val prefix = when {
            line.startsWith(SDP_PREFIX) -> SDP_PREFIX
            line.startsWith(PREFIX) -> PREFIX
            else -> return null
        }
        if (line.any { it < ' ' || it > '~' }) return null
        val tokens = line.substring(prefix.length).split(' ')
        if (tokens.size < FIXED_TOKENS || (tokens.size - FIXED_TOKENS) % 2 != 0 || tokens.any { it.isEmpty() }) return null
        val (foundation, component, transport, priority, address) = tokens
        val port = tokens[5]
        val type = tokens[7]
        val wellFormed = FOUNDATION.matches(foundation) &&
            COMPONENT.matches(component) &&
            TRANSPORT.matches(transport) &&
            PRIORITY.matches(priority) &&
            PORT.matches(port) &&
            port.toInt() <= MAX_PORT &&
            tokens[6] == CandidateLine.TYP &&
            TYPE.matches(type)
        if (!wellFormed) return null
        val extensions = tokens.drop(FIXED_TOKENS).chunked(2).map { (name, value) -> name to value }
        if (extensions.any { !ATTRIBUTE_NAME.matches(it.first) }) return null
        return CandidateLine(prefix, foundation, component, transport, priority, address, port, type, extensions)
    }

    /**
     * [line] when it is a relay candidate at an IP literal, with its related address blanked;
     * null for every other line. Applying it twice changes nothing.
     */
    fun relayOnly(line: String): String? = relayCandidate(line)?.withBlankRelatedAddress()?.render()

    /** [line] read as a relay candidate at an IP literal, or null. Its related address is as the line had it. */
    fun relayCandidate(line: String): CandidateLine? = parse(line)?.takeIf { it.isRelay && isIpLiteral(it.address) }

    /** An IPv4 or IPv6 literal; a name (`*.local` or a DNS name) is not, and is never resolved here. */
    fun isIpLiteral(address: String): Boolean = IPV4.matches(address) || (address.contains(':') && IPV6.matches(address))
}
