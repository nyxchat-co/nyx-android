package com.nyx.nyxchat.data.transfer

import java.net.Inet4Address
import java.net.NetworkInterface

/**
 * Which addresses a transfer may listen on or dial. The default, [PrivateLan], is what keeps a QR
 * code from making the new phone connect to an internet host: private IPv4 only. Tests inject a
 * policy that also lets loopback through.
 */
fun interface AddressPolicy {
    fun allows(address: Inet4Address): Boolean

    companion object {
        /** 10/8, 172.16/12, 192.168/16 and link-local 169.254/16. Nothing else, loopback included. */
        val PrivateLan = AddressPolicy { a ->
            val b = a.address
            val b0 = b[0].toInt() and 0xFF
            val b1 = b[1].toInt() and 0xFF
            b0 == 10 || (b0 == 172 && b1 in 16..31) || (b0 == 192 && b1 == 168) || (b0 == 169 && b1 == 254)
        }
    }
}

/** The IPv4 network an interface of this machine is on: its own [address] and the length of the [prefix] it shares with its neighbours. */
class LocalNetwork(private val address: Inet4Address, private val prefix: Int) {
    fun holds(other: Inet4Address): Boolean = prefix in NEIGHBOURS && (bits(address) xor bits(other)) ushr (Int.SIZE_BITS - prefix) == 0

    private fun bits(a: Inet4Address): Int = a.address.fold(0) { bits, byte -> bits shl 8 or (byte.toInt() and 0xFF) }

    private companion object {
        /** A shorter prefix is no home network, and a longer one has no neighbours. */
        val NEIGHBOURS = 8..30
    }
}

/** The IPv4 addresses of this machine's interfaces that are up, loopback excluded. */
object LocalAddresses {
    private val TUNNEL_NAMES = listOf("tun", "tap", "utun", "wg", "ppp", "ipsec", "zt", "feth", "rmnet", "ccmni")
    private val TUNNEL_WORDS = listOf("vpn", "tunnel", "wireguard", "wintun", "tap-windows", "tailscale", "zerotier")

    /** The networks this machine has neighbours on. A tunnel or a mobile network has none, whatever addresses it uses. [excludedInterfaces] as in [ipv4]. */
    fun networks(excludedInterfaces: () -> Set<String>): List<LocalNetwork> = up(excludedInterfaces)
        .filterNot(::isTunnel)
        .flatMap { it.interfaceAddresses }
        .mapNotNull { on -> (on.address as? Inet4Address)?.let { LocalNetwork(it, on.networkPrefixLength.toInt()) } }

    private fun isTunnel(on: NetworkInterface): Boolean = runCatching { on.isPointToPoint }.getOrDefault(true) ||
        TUNNEL_NAMES.any { on.name.lowercase().startsWith(it) } ||
        TUNNEL_WORDS.any { it in on.displayName.orEmpty().lowercase() }

    /** [excludedInterfaces] gives the names of the interfaces to skip. */
    fun ipv4(excludedInterfaces: () -> Set<String>): List<Inet4Address> = up(excludedInterfaces)
        .flatMap { it.inetAddresses.toList() }
        .filterIsInstance<Inet4Address>()
        .filterNot { it.isLoopbackAddress || it.isAnyLocalAddress }
        .distinct()

    private fun up(excludedInterfaces: () -> Set<String>): List<NetworkInterface> = try {
        val excluded = excludedInterfaces()
        NetworkInterface.getNetworkInterfaces().toList()
            .filter { it.name !in excluded && runCatching { it.isUp && !it.isLoopback }.getOrDefault(false) }
    } catch (_: java.net.SocketException) {
        emptyList()
    }
}
