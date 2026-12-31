package com.nyx.nyxchat.data.transfer

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import java.net.Inet4Address

/**
 * The addresses a phone may listen on: its interfaces that are up and not on a cellular or VPN network.
 * `NetworkInterface` itself needs no permission; mapping an interface to its transport uses `ConnectivityManager`
 * (ACCESS_NETWORK_STATE, already declared). A hotspot the phone itself serves is not a `Network` of the phone, so it stays.
 */
object PhoneAddresses {
    /** An address source for [TransferServer] on a device. */
    fun source(context: Context): () -> List<Inet4Address> {
        val cm = context.applicationContext.getSystemService(ConnectivityManager::class.java)
        return { LocalAddresses.ipv4(excludedInterfaces = { transportInterfaces(cm) }) }
    }

    /** The networks a device has neighbours on, for a [TransferClient] of the link mode. */
    fun networks(context: Context): () -> List<LocalNetwork> {
        val cm = context.applicationContext.getSystemService(ConnectivityManager::class.java)
        return { LocalAddresses.networks(excludedInterfaces = { transportInterfaces(cm) }) }
    }

    @Suppress("DEPRECATION")
    private fun transportInterfaces(cm: ConnectivityManager?): Set<String> {
        if (cm == null) return emptySet()
        return cm.allNetworks.mapNotNull { n ->
            val caps = cm.getNetworkCapabilities(n)
            if (caps != null && (caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) || caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN))) {
                cm.getLinkProperties(n)?.interfaceName
            } else {
                null
            }
        }.toSet()
    }
}
