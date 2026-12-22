package com.nyx.nyxchat.data.websocket

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Build
import android.os.SystemClock
import androidx.annotation.VisibleForTesting
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import com.nyx.nyxchat.data.diag.DiagLog
import com.nyx.nyxchat.domain.auth.AuthenticationStateManager
import com.nyx.nyxchat.utils.logging.Logger
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import uniffi.navia_core.DiagCode
import uniffi.navia_core.DiagKey
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Tells [WebSocketManager] when to check whether its socket is still alive.
 *
 * OkHttp's 30 s pings notice a dead peer only while the process runs. A process that was frozen
 * or Dozing ran no pings, and the mediator drops a socket that went silent for 50 s without
 * sending a Close frame, so after a spell in the background the app can sit on a socket nobody
 * serves. This class supplies the two moments worth checking:
 *
 * - **ON_START of the process** ([onStart]): the app is back in the foreground, the user is about
 *   to send, and the process has just thawed. [ProcessLifecycleOwner] dispatches it once for the
 *   whole app, not per Activity, and not for a configuration change.
 *   [WebSocketManager.checkLiveness] dials at once when there is no socket, and probes an
 *   authenticated one only when the app was away for at least
 *   [com.nyx.nyxchat.constants.AppConstants.WebSocket.LIVENESS_PROBE_MIN_BACKGROUND_MS]. The
 *   mediator logs each probe against the user, so a probe on every return would tell it about
 *   every app open, a few seconds in the camera or the share sheet included. [onStop] records
 *   when the app left, on the monotonic clock, and [onStart] passes how long it was away, or
 *   null before the first [onStop] of the process, which probes.
 * - **A change of the default network** ([defaultNetworkCallback]): the default network is the one
 *   a new socket is dialled on. A socket stays on the network it was dialled on, and when Wi-Fi
 *   returns while on cellular that network can linger long after traffic moved away, so the
 *   manager redials onto the new default. The loss of the default network is reported too: the
 *   manager drops at once a socket dialled on the network lost and dials again on the next
 *   default network, which the platform can report right after the loss.
 *   Other networks coming and going, and capability changes of the current one, are not
 *   reported: they do not move a new socket.
 * - **The blocked status of the default network** ([defaultNetworkCallback], API 31 and later):
 *   whether the system blocks this app's traffic on it, as API 37 does a few seconds after the
 *   app leaves the foreground, and as Data Saver, battery saver or an always-on VPN that is down
 *   can. The manager's dial loop pauses while blocked instead of spending attempts that cannot
 *   succeed, and dials at once when the block lifts. Below API 29 the platform never calls
 *   [ConnectivityManager.NetworkCallback.onBlockedStatusChanged]; API 29 and 30 call it but do not
 *   report the end of an always-on VPN's lockdown, so their reports are not passed on. On those
 *   versions the loop dials as before.
 *
 * Only a session needs a socket (`docs/protocols/push.md`). The default-network callback is
 * registered while [AuthenticationStateManager] reports the session open (setup completed and
 * authenticated) and unregistered when it closes, and neither [onStart] nor a callback that still
 * arrives resolves the manager outside a session. Each session starts from what the platform
 * reports when the callback is registered: nothing remembered from the last one is passed on.
 *
 * In the background the callbacks reach the manager with nothing that could dial (decision A):
 * they only remember the latest default network and its blocked status. [onStart] passes on what
 * the manager has not seen, the network first and then the status, before it asks for the check,
 * since the manager's dial loop pauses on exactly those reports and would otherwise stay paused
 * on a loss it was told of in the foreground. A socket opened in the foreground is left to carry
 * on in the background; the manager itself withholds the redial of a lost one until the app
 * returns.
 *
 * [WebSocketManager] is injected through [dagger.Lazy] on purpose. The Application's field
 * injection runs inside `super.onCreate()`, before SQLCipher's native library is loaded and before
 * any PIN, and an eager manager would build its graph right there, on the main thread. The Lazy
 * defers that to the first [onStart] or callback of a session.
 */
@Singleton
class WebSocketLivenessMonitor
@Inject
constructor(
    @ApplicationContext private val context: Context,
    private val webSocketManager: dagger.Lazy<WebSocketManager>,
    private val authStateManager: AuthenticationStateManager,
) : DefaultLifecycleObserver {
    private companion object {
        const val TAG = "WebSocketLivenessMonitor"
    }

    private val started = AtomicBoolean(false)

    /** Follows the session. It lives as long as the process, as this singleton does. */
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    /**
     * Guards the session, foreground and network state below, and every report to the manager, so
     * a callback on the ConnectivityManager's thread and [onStart] on the main thread cannot pass
     * each other: a callback either reports before [onStart] replays, or is replayed by it.
     */
    private val lock = Any()

    /** True while the session is open; see the class comment. */
    private var sessionOpen = false

    /** True from [onStart] until [onStop]. */
    private var foreground = false

    /** True while [defaultNetworkCallback] is registered. Main thread only. */
    private var registered = false

    /** The current default network, as last reported to [defaultNetworkCallback] in this session. */
    private var current: Network? = null

    /** True when [current], or its loss, changed in the background and the manager has not been told. */
    private var networkUnreported = false

    /** The blocked status of [current] the manager has not been told, or null when there is none. */
    private var blockedUnreported: Boolean? = null

    /**
     * The monotonic clock the time in the background is measured on: [SystemClock.elapsedRealtime],
     * which keeps counting through deep sleep and cannot be set back. Tests set their own.
     */
    @VisibleForTesting
    internal var elapsedRealtimeMs: () -> Long = SystemClock::elapsedRealtime

    /** [elapsedRealtimeMs] at the last [onStop], or null while the process has not had one yet. */
    @Volatile
    private var stoppedAtMs: Long? = null

    /**
     * Reports each new default network to the manager by its handle, the loss of the current one
     * as null, and whether the system blocks this app's traffic on the current one, while a
     * session is open and the app is in the foreground; remembers them in the background. Called on
     * the ConnectivityManager's callback thread, one callback at a time.
     */
    @VisibleForTesting
    internal val defaultNetworkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            synchronized(lock) {
                if (!sessionOpen) return
                current = network
                val transports = context.getSystemService(ConnectivityManager::class.java)?.getNetworkCapabilities(network)
                DiagLog.event(
                    DiagCode.NET_CHANGE,
                    DiagKey.TYPE to when {
                        transports == null -> 0
                        transports.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> 1
                        transports.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> 2
                        transports.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> 3
                        transports.hasTransport(NetworkCapabilities.TRANSPORT_VPN) -> 4
                        else -> 5
                    },
                )
                // The status that follows belongs to this network.
                blockedUnreported = null
                if (foreground) {
                    webSocketManager.get().onDefaultNetworkChanged(network.networkHandle)
                } else {
                    networkUnreported = true
                }
            }
        }

        override fun onLost(network: Network) {
            synchronized(lock) {
                if (!sessionOpen) return
                // Only the loss of the network last reported as the default leaves the device
                // without one. A switch to a new default arrives as onAvailable alone, so a loss of
                // any other network must not clear the newer default the manager already has.
                if (network != current) return
                current = null
                DiagLog.event(DiagCode.NET_OFFLINE)
                // The manager drops the block with the network.
                blockedUnreported = null
                if (foreground) {
                    webSocketManager.get().onDefaultNetworkChanged(null)
                } else {
                    networkUnreported = true
                }
            }
        }

        override fun onBlockedStatusChanged(network: Network, blocked: Boolean) {
            synchronized(lock) {
                if (!sessionOpen) return
                // API 29 and later only; the platform calls it right after every onAvailable and
                // whenever the block starts or ends. The status of any network other than the
                // current default says nothing about the one a dial uses.
                if (network != current) return
                // API 29 and 30 report an always-on VPN's lockdown as a block but send nothing when
                // lockdown is switched off, so a pause taken there could outlast the block for good.
                // They keep the backoff loop instead; from API 31 every unblock is reported.
                if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
                if (foreground) {
                    webSocketManager.get().onDefaultNetworkBlockedChanged(blocked)
                } else {
                    blockedUnreported = blocked
                }
            }
        }
    }

    /**
     * Starts observing the process lifecycle and the session, which registers the default-network
     * callback while it is open. Idempotent; call once from the Application, on the main thread,
     * which [ProcessLifecycleOwner] requires.
     */
    fun start() {
        if (!started.compareAndSet(false, true)) return

        ProcessLifecycleOwner.get().lifecycle.addObserver(this)

        scope.launch {
            authStateManager.isSetupCompleted
                .combine(authStateManager.isAuthenticated) { setupCompleted, authenticated -> setupCompleted && authenticated }
                .distinctUntilChanged()
                .collect { open -> if (open) onSessionOpened() else onSessionClosed() }
        }
    }

    private fun onSessionOpened() {
        synchronized(lock) { sessionOpen = true }
        registerDefaultNetworkCallback()
    }

    /** Forgets this session's network state, so the next one starts from the platform's reports. */
    private fun onSessionClosed() {
        synchronized(lock) {
            sessionOpen = false
            current = null
            networkUnreported = false
            blockedUnreported = null
        }
        unregisterDefaultNetworkCallback()
    }

    private fun registerDefaultNetworkCallback() {
        if (registered) return
        try {
            val connectivityManager = context.getSystemService(ConnectivityManager::class.java)
            if (connectivityManager == null) {
                Logger.w(TAG, "No ConnectivityManager - network changes will not trigger a redial")
                return
            }
            connectivityManager.registerDefaultNetworkCallback(defaultNetworkCallback)
            registered = true
        } catch (e: RuntimeException) {
            // A missing permission or the per-app callback limit. The foreground check still
            // works, and a socket on a lost network still fails on its own.
            Logger.w(TAG, "Default network callback not registered (${e.javaClass.simpleName})")
        }
    }

    private fun unregisterDefaultNetworkCallback() {
        if (!registered) return
        registered = false
        try {
            context.getSystemService(ConnectivityManager::class.java)?.unregisterNetworkCallback(defaultNetworkCallback)
        } catch (e: RuntimeException) {
            Logger.w(TAG, "Default network callback not unregistered (${e.javaClass.simpleName})")
        }
    }

    override fun onStop(owner: LifecycleOwner) {
        stoppedAtMs = elapsedRealtimeMs()
        synchronized(lock) { foreground = false }
    }

    override fun onStart(owner: LifecycleOwner) {
        val backgroundForMs = stoppedAtMs?.let { elapsedRealtimeMs() - it }
        synchronized(lock) {
            foreground = true
            if (!sessionOpen) return
            val manager = webSocketManager.get()
            if (networkUnreported) {
                networkUnreported = false
                manager.onDefaultNetworkChanged(current?.networkHandle)
            }
            blockedUnreported?.let { blocked ->
                blockedUnreported = null
                manager.onDefaultNetworkBlockedChanged(blocked)
            }
            manager.checkLiveness(backgroundForMs)
        }
    }
}
