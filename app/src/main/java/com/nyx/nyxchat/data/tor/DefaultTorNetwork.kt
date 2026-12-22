package com.nyx.nyxchat.data.tor

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import com.nyx.nyxchat.utils.logging.Logger
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import javax.inject.Inject
import javax.inject.Singleton

/**
 * [TorNetwork] over the default-network callback of [ConnectivityManager]. The callback is
 * registered on the first read of [online] or [changes], never when the object is built. Network
 * handles are compared in memory and never stored.
 */
@Singleton
class DefaultTorNetwork @Inject constructor(
    @ApplicationContext private val context: Context,
) : TorNetwork {
    private val _online = MutableStateFlow(true)
    private val _changes = MutableSharedFlow<Unit>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    private val registration = lazy { register() }

    override val online: StateFlow<Boolean>
        get() {
            registration.value
            return _online.asStateFlow()
        }

    override val changes: Flow<Unit>
        get() {
            registration.value
            return _changes.asSharedFlow()
        }

    private fun register() {
        val manager = context.getSystemService(ConnectivityManager::class.java) ?: return
        // No callback comes while there is no default network, so the start is read here
        val active = manager.activeNetwork
        val capabilities = active?.let { manager.getNetworkCapabilities(it) }
        val startCapable = capabilities != null &&
            capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
            !capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_CAPTIVE_PORTAL)
        _online.value = startCapable
        val callback = object : ConnectivityManager.NetworkCallback() {
            private var seen: Long? = active?.networkHandle
            private var current: Long? = active?.networkHandle
            private var capable = startCapable
            private var blocked = false

            override fun onAvailable(network: Network) {
                val handle = network.networkHandle
                if (seen != null && seen != handle) _changes.tryEmit(Unit)
                seen = handle
                current = handle
                blocked = false
            }

            override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
                capable = capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                    !capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_CAPTIVE_PORTAL)
                publish()
            }

            override fun onBlockedStatusChanged(network: Network, blocked: Boolean) {
                this.blocked = blocked
                publish()
            }

            override fun onLost(network: Network) {
                if (network.networkHandle == current) {
                    current = null
                    capable = false
                    publish()
                }
            }

            private fun publish() {
                _online.value = current != null && capable && !blocked
            }
        }
        try {
            manager.registerDefaultNetworkCallback(callback)
        } catch (e: RuntimeException) {
            Logger.w(TAG, "The network callback was not registered: ${e.javaClass.simpleName}")
            _online.value = true
        }
    }

    private companion object {
        const val TAG = "TorNetwork"
    }
}
