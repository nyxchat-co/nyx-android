package com.nyx.nyxchat.data.attachments.transfer

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import com.nyx.nyxchat.utils.logging.Logger
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import javax.inject.Inject
import javax.inject.Singleton

/**
 * [DownloadConditions] from the platform (`docs/protocols/attachments.md`, "On the device"):
 *
 * - **Foreground**: true from the process's `ON_START` to its `ON_STOP` ([ProcessLifecycleOwner]),
 *   for the whole app rather than per Activity.
 * - **Network**: the default network's kind, from a default-network callback: unmetered when it has
 *   [NetworkCapabilities.NET_CAPABILITY_NOT_METERED], metered otherwise, and none once it is lost or,
 *   from API 29 on, while the system blocks this app's traffic on it.
 *
 * Built only with the automatic downloads, after a PIN; the observer and the callback are added then
 * and kept for the life of the process, one of each. Before the callback first reports, the network
 * is read once from [ConnectivityManager.getActiveNetwork].
 */
@Singleton
class PlatformDownloadConditions @Inject constructor(
    @ApplicationContext context: Context,
) : DownloadConditions {

    private val connectivityManager: ConnectivityManager? = context.getSystemService(ConnectivityManager::class.java)

    private val _foreground = MutableStateFlow(false)
    override val foreground: StateFlow<Boolean> = _foreground.asStateFlow()

    private val _network = MutableStateFlow(initialNetwork())
    override val network: StateFlow<DownloadNetwork> = _network.asStateFlow()

    /** The default network's last capabilities and blocked status; the callback's thread only. */
    private var capabilities: NetworkCapabilities? = null
    private var blocked = false

    private val lifecycleObserver = object : DefaultLifecycleObserver {
        override fun onStart(owner: LifecycleOwner) {
            _foreground.value = true
        }

        override fun onStop(owner: LifecycleOwner) {
            _foreground.value = false
        }
    }

    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
            capabilities = networkCapabilities
            report()
        }

        override fun onBlockedStatusChanged(network: Network, blocked: Boolean) {
            this@PlatformDownloadConditions.blocked = blocked
            report()
        }

        override fun onLost(network: Network) {
            capabilities = null
            blocked = false
            report()
        }
    }

    init {
        val mainLooper = Looper.getMainLooper()
        val observe = Runnable { ProcessLifecycleOwner.get().lifecycle.addObserver(lifecycleObserver) }
        if (mainLooper.isCurrentThread) observe.run() else Handler(mainLooper).post(observe)
        try {
            connectivityManager?.registerDefaultNetworkCallback(networkCallback)
        } catch (e: RuntimeException) {
            // The per-app callback limit, or a missing permission: the first reading stays. The type only.
            Logger.w(TAG, "Default network callback not registered (${e.javaClass.simpleName})")
        }
    }

    private fun report() {
        _network.value = if (blocked) DownloadNetwork.NONE else kindOf(capabilities)
    }

    private fun initialNetwork(): DownloadNetwork = try {
        kindOf(connectivityManager?.activeNetwork?.let { connectivityManager.getNetworkCapabilities(it) })
    } catch (e: RuntimeException) {
        DownloadNetwork.NONE
    }

    companion object {
        private const val TAG = "DownloadConditions"

        /** The kind of a network with [capabilities]; none for no network. */
        internal fun kindOf(capabilities: NetworkCapabilities?): DownloadNetwork = when {
            capabilities == null -> DownloadNetwork.NONE
            capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) -> DownloadNetwork.UNMETERED
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
                capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_TEMPORARILY_NOT_METERED) -> DownloadNetwork.UNMETERED
            else -> DownloadNetwork.METERED
        }
    }
}
