package com.nyx.nyxchat.data.linkpreview

import com.nyx.nyxchat.data.tor.OnionHosts
import okhttp3.Dns
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.UnknownHostException

/**
 * The resolver of the link preview client: the system's answer, refused whole when any address in
 * it is one a page on the internet has no business at (`docs/protocols/whistles.md`, "Messages, receipts and the ratchet"). Without it, a
 * link such as `https://router.lan/` or a name that resolves to `127.0.0.1` would make the
 * sender's own phone send a request into its network.
 *
 * Refused, for IPv4 and for the IPv4 inside an IPv4-mapped, IPv4-compatible, NAT64 or 6to4 IPv6
 * address alike:
 * - this network and the unspecified address (`0.0.0.0/8`, `::`), loopback (`127/8`, `::1`);
 * - private ranges (`10/8`, `172.16/12`, `192.168/16`) and IPv6 unique local (`fc00::/7`), plus
 *   the deprecated site-local `fec0::/10`;
 * - link-local (`169.254/16`, `fe80::/10`);
 * - carrier-grade NAT (`100.64/10`);
 * - multicast (`224/4`, `ff00::/8`) and the reserved `240/4`, which holds the broadcast address;
 * - the documentation, benchmarking and protocol-assignment blocks, which route nowhere.
 *
 * One address in a refused range refuses the name, since the client may try any of them. A `.onion`
 * name is refused before the resolver is asked: only Tor resolves it, and the phone's DNS server must
 * not learn which onion address a chat linked to. The exception's message carries no host name.
 *
 * @param delegate the resolver whose answer is checked; the system's outside tests.
 */
internal class GuardedDns(private val delegate: Dns = Dns.SYSTEM) : Dns {

    override fun lookup(hostname: String): List<InetAddress> {
        // An onion name is for Tor alone: the resolver would learn which onion address a chat linked to
        if (OnionHosts.isOnionName(hostname)) throw UnknownHostException("Address refused")
        val addresses = delegate.lookup(hostname)
        if (addresses.isEmpty() || addresses.any(::isRefused)) throw UnknownHostException("Address refused")
        return addresses
    }

    companion object {
        /** Whether a request to [address] is refused. */
        fun isRefused(address: InetAddress): Boolean {
            if (address.isAnyLocalAddress ||
                address.isLoopbackAddress ||
                address.isLinkLocalAddress ||
                address.isSiteLocalAddress ||
                address.isMulticastAddress
            ) {
                return true
            }
            val bytes = address.address
            return when {
                address is Inet4Address || bytes.size == IPV4_SIZE -> isRefusedV4(bytes)
                address is Inet6Address || bytes.size == IPV6_SIZE -> isRefusedV6(bytes)
                else -> true
            }
        }

        private fun isRefusedV4(bytes: ByteArray): Boolean {
            val a = bytes[0].toInt() and 0xFF
            val b = bytes[1].toInt() and 0xFF
            val c = bytes[2].toInt() and 0xFF
            return when {
                a == 0 || a == 10 || a == 127 -> true
                a == 100 && b in 64..127 -> true
                a == 169 && b == 254 -> true
                a == 172 && b in 16..31 -> true
                a == 192 && b == 168 -> true
                a == 192 && b == 0 && (c == 0 || c == 2) -> true
                a == 198 && (b == 18 || b == 19) -> true
                a == 198 && b == 51 && c == 100 -> true
                a == 203 && b == 0 && c == 113 -> true
                a >= 224 -> true
                else -> false
            }
        }

        private fun isRefusedV6(bytes: ByteArray): Boolean {
            val first = bytes[0].toInt() and 0xFF
            val second = bytes[1].toInt() and 0xFF
            return when {
                // fc00::/7 unique local, fe80::/10 link-local, fec0::/10 site-local, ff00::/8 multicast
                (first and 0xFE) == 0xFC -> true
                first == 0xFE && (second and 0x80) != 0 -> true
                first == 0xFF -> true
                // 2001:db8::/32 documentation
                first == 0x20 && second == 0x01 && bytes[2].toInt() == 0x0D && (bytes[3].toInt() and 0xFF) == 0xB8 -> true
                // ::ffff:a.b.c.d mapped and ::a.b.c.d compatible: the IPv4 inside decides
                bytes.take(MAPPED_ZERO_BYTES).all { it.toInt() == 0 } && bytes[10].toInt() == -1 && bytes[11].toInt() == -1 -> isRefusedV4(bytes.copyOfRange(12, 16))
                bytes.take(COMPATIBLE_ZERO_BYTES).all { it.toInt() == 0 } -> isRefusedV4(bytes.copyOfRange(12, 16))
                // 64:ff9b::/96 NAT64: the IPv4 inside decides; 64:ff9b:1::/48 is local-use, refused whole
                first == 0x00 && second == 0x64 && (bytes[2].toInt() and 0xFF) == 0xFF && (bytes[3].toInt() and 0xFF) == 0x9B -> {
                    val local = bytes[4].toInt() == 0 && bytes[5].toInt() == 1
                    local || isRefusedV4(bytes.copyOfRange(12, 16))
                }
                // 2002::/16 6to4: the IPv4 in bytes 2..5 decides
                first == 0x20 && second == 0x02 -> isRefusedV4(bytes.copyOfRange(2, 6))
                else -> false
            }
        }

        private const val IPV4_SIZE = 4
        private const val IPV6_SIZE = 16
        private const val MAPPED_ZERO_BYTES = 10
        private const val COMPATIBLE_ZERO_BYTES = 12
    }
}
