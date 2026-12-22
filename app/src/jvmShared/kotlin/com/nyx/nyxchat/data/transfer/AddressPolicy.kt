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

/** The IPv4 addresses of this machine's interfaces that are up, loopback excluded. */
object LocalAddresses {
    /** [excludedInterfaces] gives the names of the interfaces to skip. */
    fun ipv4(excludedInterfaces: () -> Set<String>): List<Inet4Address> = try {
        val excluded = excludedInterfaces()
        NetworkInterface.getNetworkInterfaces().toList()
            .filter { it.name !in excluded && runCatching { it.isUp && !it.isLoopback }.getOrDefault(false) }
            .flatMap { it.inetAddresses.toList() }
            .filterIsInstance<Inet4Address>()
            .filterNot { it.isLoopbackAddress || it.isAnyLocalAddress }
            .distinct()
    } catch (_: java.net.SocketException) {
        emptyList()
    }
}
