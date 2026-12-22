package com.nyx.nyxchat.data.tor

/**
 * How the Tor client reaches the network: directly, or through a bridge. Only Snowflake and
 * webtunnel exist. obfs4 and meek come from Lyrebird, which carries GPL-3.0 files, so Nyx ships
 * neither. Both transports are our own gomobile build (`com.nyx:navia-pt`),
 * which [BridgeTransports] runs in this process; navia-tor reaches each on a loopback SOCKS5
 * port as an unmanaged transport.
 */
sealed interface TorBridgeSetting {
    /** Straight to the Tor network. */
    data object None : TorBridgeSetting

    /** Snowflake with the built-in bridge lines: no setup, for places where Tor is blocked. */
    data object Snowflake : TorBridgeSetting

    /** Saved webtunnel lines this build cannot read: the bridge rung fails to launch, never a silent Snowflake. */
    data object Unreadable : TorBridgeSetting

    /**
     * The webtunnel bridge lines the user pasted or scanned. Make one with [parse]. [toString]
     * names a count: a bridge address is something to keep out of a log line.
     */
    class Webtunnel private constructor(val lines: List<String>) : TorBridgeSetting {
        override fun equals(other: Any?): Boolean = other is Webtunnel && other.lines == lines

        override fun hashCode(): Int = lines.hashCode()

        override fun toString(): String = "Webtunnel(lines=${lines.size})"

        companion object {
            const val MAX_LINES = 32
            const val MAX_LINE_LENGTH = 4096
            private const val TRANSPORT = "webtunnel"

            /**
             * One bridge line per text line. A line is `[Bridge] webtunnel <addr:port> <fingerprint>
             * [k=v ...]`; blank lines are skipped. This keeps out what navia-tor would refuse
             * anyway (another transport, control characters, a size over its limits, no `host:port`,
             * no RSA fingerprint) so that a line that is saved is a line the client starts with.
             * It follows the shape Arti's bridge parser asks for, not its every rule.
             *
             * @throws InvalidBridgeLineException for a line of another transport or one that is
             * not a complete bridge line, and when there is no line at all.
             */
            fun parse(text: String): Webtunnel {
                val lines = text.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
                if (lines.isEmpty() || lines.size > MAX_LINES) throw InvalidBridgeLineException()
                lines.forEach { line ->
                    if (line.length > MAX_LINE_LENGTH || line.any { it.code !in PRINTABLE_ASCII }) throw InvalidBridgeLineException()
                    val tokens = line.split(' ', '\t').filter { it.isNotEmpty() }
                    val skipBridgeWord = if (tokens.first().equals("Bridge", ignoreCase = true)) 1 else 0
                    if (tokens.getOrNull(skipBridgeWord) != TRANSPORT) throw InvalidBridgeLineException()
                    if (!isComplete(tokens.drop(skipBridgeWord + 1))) throw InvalidBridgeLineException()
                }
                return Webtunnel(lines)
            }

            /** What follows the transport name: `host:port`, identities (one RSA at least, one Ed25519 at most), then `k=v` settings. */
            private fun isComplete(rest: List<String>): Boolean {
                if (rest.isEmpty() || !isHostPort(rest.first())) return false
                var rsa = 0
                var ed25519 = 0
                val tail = rest.drop(1)
                val settingsFrom = tail.indexOfFirst { it.contains('=') }.let { if (it < 0) tail.size else it }
                tail.take(settingsFrom).forEach { token ->
                    when {
                        RSA_ID.matches(token) -> rsa++
                        ED25519_ID.matches(token) -> ed25519++
                        else -> return false
                    }
                }
                return rsa == 1 && ed25519 <= 1 && tail.drop(settingsFrom).all { it.indexOf('=') > 0 }
            }

            private fun isHostPort(token: String): Boolean {
                val colon = token.lastIndexOf(':')
                if (colon <= 0) return false
                val host = token.substring(0, colon)
                val bracketed = host.startsWith('[') && host.endsWith(']') && host.length > 2
                if (!bracketed && (host.contains('[') || host.contains(']'))) return false
                return token.substring(colon + 1).toIntOrNull()?.let { it in 1..65535 } == true
            }

            private val PRINTABLE_ASCII = 0x20..0x7E
            private val RSA_ID = Regex("\\$?[0-9A-Fa-f]{40}")
            private val ED25519_ID = Regex("[A-Za-z0-9+/]{43}")
        }
    }
}

/**
 * What the person chose, as against the route a session runs ([TorBridgeSetting]): [webtunnel] are
 * bridge lines used in place of Snowflake. [bridge] is the bridge the controller moves to when
 * direct does not work. [toString] gives a count.
 */
data class TorBridgeChoice(
    val webtunnel: TorBridgeSetting.Webtunnel? = null,
    /** Lines are saved but no longer parse: the bridge is unreachable until the person fixes or removes them. */
    val unreadableLines: Boolean = false,
) {
    val bridge: TorBridgeSetting get() = when {
        unreadableLines -> TorBridgeSetting.Unreadable
        else -> webtunnel ?: TorBridgeSetting.Snowflake
    }

    override fun toString(): String = "TorBridgeChoice(lines=${webtunnel?.lines?.size ?: 0}, unreadable=$unreadableLines)"
}

/** A pasted bridge line is not a webtunnel line. No message: it would hold the line. */
class InvalidBridgeLineException : IllegalArgumentException("The bridge line is not a webtunnel line")

/**
 * What [TorBridgeSetting] means for the client: the lines for [TorStartConfig.bridgeLines] and the
 * transports whose listeners must run before it starts, one [PtEndpoint] each. No transport is
 * needed when the lines are empty.
 */
class TorBridgePlan(val bridgeLines: List<String>, val transports: List<String>) {
    companion object {
        const val SNOWFLAKE = "snowflake"
        const val WEBTUNNEL = "webtunnel"

        fun of(setting: TorBridgeSetting, builtinSnowflakeLines: () -> List<String>): TorBridgePlan = when (setting) {
            TorBridgeSetting.None -> TorBridgePlan(emptyList(), emptyList())
            TorBridgeSetting.Snowflake -> TorBridgePlan(builtinSnowflakeLines(), listOf(SNOWFLAKE))
            is TorBridgeSetting.Webtunnel -> TorBridgePlan(setting.lines, listOf(WEBTUNNEL))
            TorBridgeSetting.Unreadable -> throw TorEngineException("invalid_bridge_line")
        }
    }

    override fun toString(): String = "TorBridgePlan(bridgeLines=${bridgeLines.size}, transports=$transports)"
}
