package com.nyx.nyxchat.data.tor

import okhttp3.Dns
import java.net.InetAddress
import java.net.UnknownHostException

/**
 * The onion addresses of the mediator that this build carries (`MEDIATOR_ONION_HOSTS`: the live
 * address first, then the cold spare), as one validated list.
 *
 * Each entry is a version 3 address as navia-tor checks it at `start`: 56 lowercase base32
 * characters and `.onion`, which decode to a public key, a two-byte checksum and the version byte
 * 3. A name with a scheme, a port, a path, a subdomain, a capital or a trailing dot is not an
 * address here: OkHttp lowercases the host of every URL, so the list is matched exactly and a
 * capital would never match. One to [MAX_HOSTS] entries (navia-tor's limit), no repeats.
 *
 * `app/build.gradle.kts` (`verifyOnionHosts`) applies the same rules to the value before it is
 * baked into `BuildConfig`, so a build whose list does not pass here is never made.
 *
 * A host is the one thing a whistle source must keep from the mediator's operator, so [toString]
 * names a count only.
 */
class OnionHosts private constructor(val hosts: List<String>) {

    val isEmpty: Boolean get() = hosts.isEmpty()

    /** Whether [host] is one of the baked addresses. Exact, as OkHttp spells it (lowercase). */
    operator fun contains(host: String): Boolean = host in hosts

    override fun equals(other: Any?): Boolean = other is OnionHosts && other.hosts == hosts

    override fun hashCode(): Int = hosts.hashCode()

    override fun toString(): String = "OnionHosts(count=${hosts.size})"

    companion object {
        const val MAX_HOSTS = 8

        /** No address: the build carries none, and no whistle path can start Tor. */
        val NONE = OnionHosts(emptyList())

        private const val SUFFIX = ".onion"
        private const val LABEL_LENGTH = 56
        private const val KEY_BYTES = 32
        private const val CHECKSUM_BYTES = 2
        private const val VERSION = 3
        private const val BASE32 = "abcdefghijklmnopqrstuvwxyz234567"
        private val CHECKSUM_PREFIX = ".onion checksum".toByteArray(Charsets.US_ASCII)

        /**
         * The list in [raw]: comma separated, blanks around an entry ignored, and an empty [raw]
         * is the empty list.
         *
         * @throws InvalidOnionHostsException when an entry is not a version 3 address, an entry is
         * empty (a doubled or trailing comma), one repeats, or there are more than [MAX_HOSTS].
         */
        fun parse(raw: String): OnionHosts {
            if (raw.isBlank()) return NONE
            val entries = raw.split(',').map { it.trim() }
            if (entries.size > MAX_HOSTS) throw InvalidOnionHostsException(InvalidOnionHostsException.Reason.TOO_MANY)
            entries.forEach { entry ->
                when {
                    entry.isEmpty() -> throw InvalidOnionHostsException(InvalidOnionHostsException.Reason.EMPTY_ENTRY)
                    !isV3Address(entry) -> throw InvalidOnionHostsException(InvalidOnionHostsException.Reason.NOT_A_V3_ADDRESS)
                }
            }
            if (entries.toSet().size != entries.size) throw InvalidOnionHostsException(InvalidOnionHostsException.Reason.DUPLICATE)
            return OnionHosts(entries)
        }

        /** Whether [name] is a `.onion` name of any kind, which only Tor may resolve. */
        fun isOnionName(name: String): Boolean {
            val bare = name.trimEnd('.').lowercase()
            return bare == "onion" || bare.endsWith(SUFFIX)
        }

        private fun isV3Address(entry: String): Boolean {
            if (!entry.endsWith(SUFFIX) || entry.length != LABEL_LENGTH + SUFFIX.length) return false
            val label = entry.substring(0, LABEL_LENGTH)
            if (label.any { it !in BASE32 }) return false
            val decoded = decodeBase32(label)
            val key = decoded.copyOfRange(0, KEY_BYTES)
            val checksum = decoded.copyOfRange(KEY_BYTES, KEY_BYTES + CHECKSUM_BYTES)
            if (decoded[KEY_BYTES + CHECKSUM_BYTES].toInt() != VERSION) return false
            // Sha3256 and not MessageDigest: Android's JCA has no SHA-3
            val expected = Sha3256.digest(CHECKSUM_PREFIX + key + VERSION.toByte())
            return expected.copyOfRange(0, CHECKSUM_BYTES).contentEquals(checksum)
        }

        /** [label] is lowercase base32 with no padding and a multiple of 8 characters. */
        private fun decodeBase32(label: String): ByteArray {
            val out = ByteArray(label.length * 5 / 8)
            var buffer = 0
            var bits = 0
            var index = 0
            for (char in label) {
                buffer = (buffer shl 5) or BASE32.indexOf(char)
                bits += 5
                if (bits >= 8) {
                    bits -= 8
                    out[index++] = ((buffer shr bits) and 0xFF).toByte()
                }
            }
            return out
        }
    }
}

/** [OnionHosts.parse] refused a list. The message holds the reason only, never an entry. */
class InvalidOnionHostsException(val reason: Reason) : IllegalArgumentException("The onion host list is not valid: $reason") {
    enum class Reason { EMPTY_ENTRY, NOT_A_V3_ADDRESS, DUPLICATE, TOO_MANY }
}

/**
 * A [Dns] for every client that is not the Tor client: it resolves nothing under `.onion`. The
 * system resolver would send the name to the phone's DNS server, which shows the mediator's onion
 * address, or a whistle link, to whoever runs it. Everything else goes to [delegate].
 */
class NoOnionDns(private val delegate: Dns = Dns.SYSTEM) : Dns {
    override fun lookup(hostname: String): List<InetAddress> {
        if (OnionHosts.isOnionName(hostname)) throw UnknownHostException("An onion name resolves through Tor only")
        return delegate.lookup(hostname)
    }
}
