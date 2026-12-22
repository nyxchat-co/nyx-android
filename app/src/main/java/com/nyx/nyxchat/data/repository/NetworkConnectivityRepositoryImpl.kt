package com.nyx.nyxchat.data.repository

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Handler
import android.os.Looper
import androidx.annotation.VisibleForTesting
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import com.nyx.nyxchat.data.network.MediatorHealthProbe
import com.nyx.nyxchat.di.IoDispatcher
import com.nyx.nyxchat.domain.model.NetworkStatus
import com.nyx.nyxchat.domain.repository.NetworkConnectivityRepository
import com.nyx.nyxchat.utils.logging.Logger
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Implementation of NetworkConnectivityRepository
 * Uses Android's ConnectivityManager to monitor network connectivity
 *
 * The status is derived from this app's active network ([ConnectivityManager.getActiveNetwork]).
 * It is derived again on every report of [networkCallback], which hears every network with
 * internet capability that applies to this app, VPNs included, and each time the process returns
 * to the foreground ([processLifecycleObserver]).
 *
 * A network the system blocks for this app in the background is not "no internet". From API 29
 * on, [ConnectivityManager.NetworkCallback.onBlockedStatusChanged] reports when the system starts
 * or stops blocking this app's traffic on a network, as API 37 does a few seconds after the app
 * leaves the foreground, and while the default network is blocked
 * [ConnectivityManager.getActiveNetwork] returns null for this app although the device is online.
 * A check that finds the app blocked while the process is in the background leaves the status as
 * it was instead of reporting [NetworkStatus.NO_CONNECTION]. The status is derived again on the
 * return to the foreground and on the next report of [networkCallback], such as the block lifting.
 *
 * In the foreground a block is given [NETWORK_TRANSITION_DELAY_MS] to lift, counted from the
 * check that first found it there ([foregroundBlockGrace]), which covers the report that lifts
 * API 37's background block just after the return. Reports that find the block still in place do
 * not restart it, so however often the networks report, a block that holds past it is reported
 * as [NetworkStatus.NO_CONNECTION]: an always-on VPN that is down with connections
 * without VPN blocked, a per-app network restriction or restricted networking mode leave this app
 * with no network while the user looks on. That status stays until a check finds a usable
 * network: one that a report of [networkCallback] brings, or the one on the next return to the
 * foreground. For an always-on VPN in lockdown that report is the VPN network's own
 * [ConnectivityManager.NetworkCallback.onAvailable] when the VPN comes back: the Wi-Fi or
 * cellular it runs over can stay blocked for this app while the VPN is up, so their block need
 * not lift.
 */
@Singleton
class NetworkConnectivityRepositoryImpl
@Inject
constructor(
    @ApplicationContext private val context: Context,
    @IoDispatcher private val ioDispatcher: CoroutineDispatcher,
    private val mediatorProbe: MediatorHealthProbe,
) : NetworkConnectivityRepository {
    companion object {
        private const val TAG = "NetworkConnectivityRepository"
        private const val CONNECTIVITY_TIMEOUT_MS = 8000 // Increased timeout for poor connections
        private const val NETWORK_TRANSITION_DELAY_MS = 3000L // 3 seconds grace period
        private const val STATUS_CHECK_DEBOUNCE_MS = 1000L // Debounce rapid network callbacks
    }

    private val connectivityManager = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
    private val scope = CoroutineScope(SupervisorJob() + ioDispatcher)

    // Start with CONNECTED to avoid false "no internet" banners during initialization
    // The actual check will update this quickly if there's no connection
    private val _networkStatus = MutableStateFlow(NetworkStatus.CONNECTED)
    override val networkStatus: StateFlow<NetworkStatus> = _networkStatus.asStateFlow()

    private val _isConnected = MutableStateFlow(true)
    override val isConnected: StateFlow<Boolean> = _isConnected.asStateFlow()

    // Track pending check to debounce rapid network callbacks. checkNetworkStatus is synchronized:
    // the network callbacks and the process lifecycle call it on different threads.
    private var pendingCheckJob: Job? = null

    /**
     * The networks the system blocks for this app, as [networkCallback] last heard of each. Only
     * API 29 and later report it, so below that this stays empty. A VPN is listed only while the
     * system reports it blocked for this app as well, as in the background; the lockdown of an
     * always-on VPN blocks this app on the other networks, not on a VPN that applies to it. A
     * network leaves the set when its block lifts or the network is lost.
     */
    private val blockedNetworks: MutableSet<Network> = ConcurrentHashMap.newKeySet()

    /**
     * Whether the process is in the foreground, as [processLifecycleObserver] last heard. False
     * until the observer is added, which reports ON_START at once when the process has already
     * started.
     */
    @Volatile
    private var inForeground = false

    /**
     * The grace a block in the foreground has to lift, started by the first check that found this
     * app blocked in the foreground and running for [NETWORK_TRANSITION_DELAY_MS] from then. The
     * checks that later reports bring leave it running rather than starting it again, so frequent
     * capability updates, such as Wi-Fi's RSSI and link-bandwidth reports, cannot hold off the
     * status of a block that holds. When it ends it checks again at once. Null while no grace
     * runs. It is cleared, with [foregroundBlockGraceEnded], by a check that finds the app
     * unblocked and by each change of the process state. Guarded by this object's monitor.
     */
    private var foregroundBlockGrace: Job? = null

    /**
     * True once [foregroundBlockGrace] has run out with this app still in the foreground, from
     * then until it is cleared: a check that finds the app blocked in the foreground then reports
     * it. Guarded by this object's monitor.
     */
    private var foregroundBlockGraceEnded = false

    @VisibleForTesting
    internal val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            Logger.d(TAG, "Network interface available: $network")
            // Interface available - check if we have actual internet connectivity
            checkNetworkStatus()
        }

        override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
            Logger.d(TAG, "Network capabilities changed for: $network")
            // Capabilities changed - recheck status
            checkNetworkStatus()
        }

        override fun onBlockedStatusChanged(network: Network, blocked: Boolean) {
            // API 29 and later only: right after every onAvailable, and whenever the system
            // starts or stops blocking this app's traffic on the network.
            Logger.d(TAG, "Network access for this app ${if (blocked) "blocked" else "unblocked"} on: $network")
            if (blocked) blockedNetworks.add(network) else blockedNetworks.remove(network)
            checkNetworkStatus()
        }

        override fun onLost(network: Network) {
            Logger.d(TAG, "Network interface lost: $network")
            blockedNetworks.remove(network)
            // Interface lost - check if we still have any interfaces
            checkNetworkStatus()
        }
    }

    /**
     * Tracks whether the process is in the foreground, and derives the status again, at once, each
     * time it returns there. The status the banner shows may have been derived in the background,
     * and the network callbacks need not bring a new check when the app returns: the block that
     * API 37 lifts on the return can be reported only after it, and an unchanged network reports
     * nothing. Without this, a stale "No internet connection" banner stayed up until the next
     * capability change, about a minute on the API 37 emulator. A check that still finds the app
     * blocked starts the grace from the return ([foregroundBlockGrace]). A report of
     * [networkCallback] in that time whose check finds the app unblocked, such as the block
     * lifting or a VPN coming up, ends the grace and derives the status; reports that find the
     * block still in place leave the grace running, and a block that holds to its end is
     * reported as no connection. Leaving the foreground ends the grace, and the status is left as
     * it was.
     */
    @VisibleForTesting
    internal val processLifecycleObserver = object : DefaultLifecycleObserver {
        override fun onStart(owner: LifecycleOwner) {
            setInForeground(true)
            checkNetworkStatus(debounceMs = 0L)
        }

        override fun onStop(owner: LifecycleOwner) {
            setInForeground(false)
        }
    }

    /** Records the process state, and clears any grace a block had in the previous one. */
    @Synchronized
    private fun setInForeground(foreground: Boolean) {
        inForeground = foreground
        clearForegroundBlockGrace()
    }

    private var isMonitoring = false

    init {
        // Start monitoring automatically when repository is created
        try {
            startMonitoringInternal()
            // Initial network status check
            checkNetworkStatus()
        } catch (e: Exception) {
            Logger.e(TAG, "Failed to auto-start network monitoring", e)
            // Keep pessimistic state on initialization failure
            _networkStatus.value = NetworkStatus.NO_CONNECTION
            _isConnected.value = false
        }
        observeProcessLifecycle()
    }

    /**
     * Adds [processLifecycleObserver] to the process lifecycle. [ProcessLifecycleOwner] takes
     * observers on the main thread only, and Hilt can build this repository on any thread, so
     * off the main thread the registration is posted to it.
     */
    private fun observeProcessLifecycle() {
        val observe = Runnable { ProcessLifecycleOwner.get().lifecycle.addObserver(processLifecycleObserver) }
        val mainLooper = Looper.getMainLooper()
        if (mainLooper.isCurrentThread) observe.run() else Handler(mainLooper).post(observe)
    }

    private fun startMonitoringInternal() {
        if (isMonitoring) {
            Logger.d(TAG, "Network monitoring already active")
            return
        }

        Logger.d(TAG, "Starting network connectivity monitoring")
        try {
            // Every network with internet capability that applies to this app, VPNs included; we
            // verify internet connectivity ourselves. A default NetworkRequest.Builder asks for
            // NOT_VPN, which hid the VPN, and with it the only report that an always-on VPN in
            // lockdown is back: the Wi-Fi or cellular it runs over can stay blocked for this app
            // while the VPN is up, and then reports nothing when the VPN returns. The platform
            // reports to this app only the VPNs that apply to it.
            val networkRequest = NetworkRequest.Builder()
                .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .removeCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
                .build()

            connectivityManager.registerNetworkCallback(networkRequest, networkCallback)
            isMonitoring = true
        } catch (e: Exception) {
            Logger.e(TAG, "Failed to start network monitoring", e)
        }
    }

    /**
     * Comprehensive network status check with debouncing
     * 1. Cancel any pending check to avoid rapid updates
     * 2. While the system blocks this app's traffic, leave the status alone in the background,
     *    and in the foreground until the block's grace has ended ([leavesStatusWhileBlocked])
     * 3. Check if network interfaces (LTE/WiFi) are available
     * 4. If interfaces exist, test actual internet reachability
     * 5. Set appropriate status based on results
     *
     * @param debounceMs how long to wait for more callbacks before checking; 0 checks at once
     */
    @Synchronized
    private fun checkNetworkStatus(debounceMs: Long = STATUS_CHECK_DEBOUNCE_MS) {
        // Cancel any pending check to debounce rapid callbacks
        pendingCheckJob?.cancel()

        pendingCheckJob = scope.launch {
            // Small delay to debounce rapid network callbacks
            delay(debounceMs)

            if (isBlockedForThisApp()) {
                if (leavesStatusWhileBlocked()) return@launch
            } else {
                clearForegroundBlockGrace()
            }

            val hasNetworkInterface = hasNetworkInterface()
            Logger.d(TAG, "Network interface available: $hasNetworkInterface")

            if (!hasNetworkInterface) {
                // No LTE or WiFi - definitely no connection
                Logger.d(TAG, "No network interfaces available")
                _networkStatus.value = NetworkStatus.NO_CONNECTION
                _isConnected.value = false
                return@launch
            }

            // We have network interface(s) - check if system validates the connection
            // Use NET_CAPABILITY_VALIDATED if available, otherwise fall back to HTTP check
            val hasValidatedConnection = hasValidatedConnection()

            if (hasValidatedConnection) {
                // System says connection is validated - trust it
                Logger.d(TAG, "System reports validated connection")
                _networkStatus.value = NetworkStatus.CONNECTED
                _isConnected.value = true
                return@launch
            }

            // Fall back to HTTP check if system validation not available
            val hasInternetReachability = performInternetConnectivityCheck()
            Logger.d(TAG, "Internet reachability: $hasInternetReachability")

            val newStatus = if (hasInternetReachability) {
                NetworkStatus.CONNECTED
            } else {
                NetworkStatus.POOR_CONNECTION
            }

            _networkStatus.value = newStatus
            _isConnected.value = (newStatus == NetworkStatus.CONNECTED)
        }
    }

    /**
     * Decides for a check that found this app blocked whether it leaves the status as it was.
     *
     * In the background it does: the device is online, but not for this backgrounded app right
     * now, which is not what the banner is about. The status is derived again on the return to
     * the foreground and on the next report of [networkCallback], such as the block lifting.
     *
     * In the foreground it does while [foregroundBlockGrace] runs, and the first such check starts
     * it: the report that lifts API 37's background block comes a moment after the return, and
     * its check derives the status. Later checks leave the grace running, so it ends
     * [NETWORK_TRANSITION_DELAY_MS] after the block was first seen in the foreground. Once it has
     * ended with the block in place, this app has had no network while the user looks on, and the
     * check goes on and reports it.
     */
    @Synchronized
    private fun leavesStatusWhileBlocked(): Boolean {
        if (!inForeground) {
            Logger.d(TAG, "Network access blocked for this app in the background - status left as it was")
            return true
        }
        if (foregroundBlockGraceEnded) return false
        if (foregroundBlockGrace == null) {
            Logger.d(TAG, "Network access blocked for this app in the foreground - grace started")
            foregroundBlockGrace = scope.launch {
                delay(NETWORK_TRANSITION_DELAY_MS)
                endForegroundBlockGrace(coroutineContext.job)
            }
        }
        return true
    }

    /**
     * Called by [grace] as it runs out: unless it was cleared in the meantime, marks the grace
     * ended and derives the status at once.
     */
    @Synchronized
    private fun endForegroundBlockGrace(grace: Job) {
        if (foregroundBlockGrace !== grace) return
        foregroundBlockGrace = null
        foregroundBlockGraceEnded = true
        checkNetworkStatus(debounceMs = 0L)
    }

    /** Ends any grace a block in the foreground has, so the next block starts one of its own. */
    @Synchronized
    private fun clearForegroundBlockGrace() {
        foregroundBlockGrace?.cancel()
        foregroundBlockGrace = null
        foregroundBlockGraceEnded = false
    }

    /**
     * True when the system withholds the default network from this app rather than the device
     * having none: there is no active network for this app, which is what
     * [ConnectivityManager.getActiveNetwork] returns for a default network blocked for the caller,
     * while a network reported as blocked for this app is still up.
     */
    private fun isBlockedForThisApp(): Boolean = try {
        blockedNetworks.isNotEmpty() && connectivityManager.activeNetwork == null
    } catch (e: RuntimeException) {
        Logger.w(TAG, "Active network unreadable (${e.javaClass.simpleName})")
        false
    }

    /**
     * Check if the system has validated the connection (has actual internet access)
     * This is faster and more reliable than doing our own HTTP check
     */
    private fun hasValidatedConnection(): Boolean {
        return try {
            val activeNetwork = connectivityManager.activeNetwork ?: return false
            val capabilities = connectivityManager.getNetworkCapabilities(activeNetwork) ?: return false

            // NET_CAPABILITY_VALIDATED means the system has verified internet access
            val isValidated = capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
            Logger.d(TAG, "Network validated by system: $isValidated")
            isValidated
        } catch (e: Exception) {
            Logger.e(TAG, "Error checking validated connection", e)
            false
        }
    }

    /**
     * Check if device has any network interfaces (LTE/WiFi)
     * This is the FIRST check - are there any network interfaces available?
     */
    private fun hasNetworkInterface(): Boolean {
        return try {
            val activeNetwork = connectivityManager.activeNetwork
            if (activeNetwork == null) {
                Logger.d(TAG, "No active network")
                return false
            }

            val networkCapabilities = connectivityManager.getNetworkCapabilities(activeNetwork)
            if (networkCapabilities == null) {
                Logger.d(TAG, "No network capabilities")
                return false
            }

            val hasWifi = networkCapabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
            val hasCellular = networkCapabilities.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)
            val hasInternet = networkCapabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)

            Logger.d(TAG, "Network interface check - WiFi: $hasWifi, Cellular: $hasCellular, Internet capability: $hasInternet")

            (hasWifi || hasCellular) && hasInternet
        } catch (e: Exception) {
            Logger.e(TAG, "Error checking network interfaces", e)
            false
        }
    }

    /**
     * Test actual reachability by asking the mediator's `/health` ([MediatorHealthProbe]).
     * This is the SECOND check, only called if network interfaces are available and the system has
     * not validated the network. The mediator is the one host the app needs, so no third party sees
     * the probe.
     */
    private suspend fun performInternetConnectivityCheck(): Boolean = withContext(ioDispatcher) {
        try {
            Logger.d(TAG, "Testing mediator reachability...")
            val isReachable = mediatorProbe.isReachable(CONNECTIVITY_TIMEOUT_MS)
            Logger.d(TAG, "Mediator reachability test result: reachable: $isReachable")
            isReachable
        } catch (e: Exception) {
            Logger.e(TAG, "Unexpected error during reachability check", e)
            false
        }
    }
}
