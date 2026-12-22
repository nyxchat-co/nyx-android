package com.nyx.nyxchat.data.websocket

import com.nyx.nyxchat.constants.AppConstants
import com.nyx.nyxchat.data.websocket.WebSocketManager.Companion.TAG
import com.nyx.nyxchat.utils.logging.Logger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * What the socket knows of the device's default network: which one it is, whether the system
 * blocks this app's traffic on it, and which one the current socket was dialled on. It decides
 * when a change of network redials the socket, and tells the dial loop when no network is usable.
 *
 * All state is guarded by [lock], the connection state lock of the manager that owns the tracker;
 * the methods are called with it held or take it themselves, as noted.
 *
 * @param lock the manager's state lock
 * @param isWanted whether a connection is wanted at all
 * @param hasSocket whether a socket is held, authenticated or not
 * @param dialNow dials at once with the backoff reset, unless a dial is already packing; called
 * with [lock] held and no socket
 * @param redial closes (or, for [cancelSocket], cancels) the current socket and dials a new one at
 * once; called with [lock] held
 */
internal class DefaultNetworkTracker(
    private val lock: Any,
    private val scope: CoroutineScope,
    private val isWanted: () -> Boolean,
    private val hasSocket: () -> Boolean,
    private val dialNow: (reason: String) -> Unit,
    private val redial: (reason: String, cancelSocket: Boolean) -> Unit,
) {
    /** The debounced reaction to the last default-network change, started by [onChanged]. */
    @Volatile
    private var redialJob: Job? = null

    /**
     * Handle of the current default network as last reported, or null while there is none or it is
     * unknown: until the first report, and again after [reset].
     */
    @Volatile
    private var defaultHandle: Long? = null

    /**
     * Handle of the default network when the current socket was dialled, or null when that was
     * unknown. Compared with [defaultHandle] to tell a socket stranded on an old network.
     */
    @Volatile
    private var socketHandle: Long? = null

    /**
     * True from the loss of the default network until a new one is reported. False until the
     * first loss, so a process whose network callback never registered dials as it always has,
     * and false again after [reset], so a loss in one session holds no dial of the next.
     */
    @Volatile
    private var lost = false

    /**
     * True while the system blocks this app's traffic on the default network, as last reported
     * to [onBlockedChanged]. Always false below API 31, where it is not reported, and false again
     * after [reset].
     */
    @Volatile
    private var blocked = false

    /**
     * Caller holds [lock]. Whether a dial could not reach the mediator now: the system blocks this
     * app's traffic on the default network, or the default network was lost and no new one has
     * been reported. Current only in the foreground, see [WebSocketManager].
     */
    val isUnusable: Boolean get() = blocked || lost

    /**
     * Reports the device's default network, by its [android.net.Network.getNetworkHandle], or
     * null once it is lost. Called on the ConnectivityManager's callback thread.
     *
     * A socket stays bound to the network it was dialled on, and after a handover (Wi-Fi coming
     * back while on cellular, say) that network can linger long after the traffic moved away. So
     * once [AppConstants.WebSocket.NETWORK_CHANGE_REDIAL_DEBOUNCE_MS] passes with no further change:
     * - with no socket, a dial starts at once, with the backoff reset, unless one is already
     *   packing;
     * - a socket dialled before any default network was known takes the new default as its own;
     * - a socket dialled on another default network is closed and redialled;
     * - otherwise nothing happens.
     *
     * The loss of the default network (null) pauses the dial loop until the next default network
     * is reported, whose settled change then acts as above. It cancels at once only a socket
     * dialled on the network lost, see [onLostLocked].
     */
    fun onChanged(handle: Long?) {
        synchronized(lock) {
            val previousHandle = defaultHandle
            defaultHandle = handle
            lost = handle == null
            redialJob?.cancel()
            if (handle == null) {
                redialJob = null
                // The block went with the network. The next default network reports its own
                // status right after it is reported.
                blocked = false
                onLostLocked(lostHandle = previousHandle)
                return
            }
            redialJob = scope.launch {
                delay(AppConstants.WebSocket.NETWORK_CHANGE_REDIAL_DEBOUNCE_MS)
                // A newer change can cancel this job after the delay returned but before the lock
                // was free. That change owns the reaction now, and acting here as well would skip
                // its debounce.
                synchronized(lock) { if (isActive) onSettledLocked() }
            }
        }
    }

    /**
     * Reports whether the system blocks this app's traffic on the default network. Called on the
     * ConnectivityManager's callback thread, from API 31 on: right after each new default network
     * is reported, and whenever the block starts or ends, as when API 37 blocks a backgrounded app
     * a few seconds after it leaves the foreground and lifts the block as it returns.
     *
     * While blocked, the dial loop pauses rather than failing attempt after attempt with a growing
     * backoff ([isUnusable]). A socket is left as it is: it may carry on once the block lifts, and
     * one that does not is failed by OkHttp's ping or the foreground liveness check. When the block
     * lifts with no socket, a dial starts at once with the backoff reset, rather than after the
     * backoff or the next change of the default network.
     */
    fun onBlockedChanged(isBlocked: Boolean) {
        synchronized(lock) {
            if (blocked == isBlocked) return
            blocked = isBlocked
            if (isBlocked) {
                Logger.i(TAG, "Network access blocked for this app - dialling pauses")
                return
            }
            if (!isWanted() || hasSocket()) return
            dialNow("Network access unblocked")
        }
    }

    /** Caller holds [lock]. The socket just dialled runs on the default network on record. */
    fun onSocketDialled() {
        socketHandle = defaultHandle
    }

    /** Caller holds [lock]. The socket is gone, so no network is on record for it. */
    fun onSocketEnded() {
        socketHandle = null
    }

    /** Caller holds [lock]. Drops the pending reaction to a change, so no network redial follows. */
    fun cancelRedial() {
        redialJob?.cancel()
        redialJob = null
    }

    /**
     * Caller holds [lock]. The default network goes back to unknown, as in a fresh process.
     * WebSocketLivenessMonitor stops reporting it when the session closes and reports it afresh at
     * the next PIN, so a network or a block on record from this session would only hold back, or
     * force a redial of, the next session's first socket.
     */
    fun reset() {
        cancelRedial()
        socketHandle = null
        defaultHandle = null
        lost = false
        blocked = false
    }

    /**
     * Caller holds [lock]. Acts on a default-network change once it has settled.
     *
     * A socket dialled before any default network was reported, such as a backoff dial that fired
     * just before the first callback, has no network of its own on record. It adopts the default
     * reported now, the one it most likely runs on, so that a later handover still redials it.
     */
    private fun onSettledLocked() {
        if (!isWanted()) return
        val dialledOn = socketHandle
        val current = defaultHandle
        when {
            !hasSocket() -> dialNow("Default network changed with no socket")
            dialledOn == null -> socketHandle = current
            current != null && dialledOn != current -> redial("Default network changed", false)
            else -> Unit
        }
    }

    /**
     * Caller holds [lock]. The default network [lostHandle] is gone; null when no default
     * network was on record.
     *
     * The loss says nothing about the other networks. When the default network disconnects,
     * ConnectivityService reports it LOST to a default-network callback even while another
     * network is up to take its place, and reports that network AVAILABLE just after. So a socket
     * dialled on another network may still work, and its network may be about to be the default
     * again: in a Wi-Fi flap shorter than the debounce, cellular, which the socket still runs on,
     * is reported again right after Wi-Fi is lost. Such a socket is left to the settled
     * change of the next default network ([onSettledLocked]), which keeps it on
     * that network and closes and redials it on any other. When its network is gone too, the
     * socket fails on its own, and its reconnect waits for the next default network.
     *
     * A socket dialled on the lost network, or dialled before any default network was known and
     * so most likely on the one lost, can no longer carry a frame, yet OkHttp takes up to a ping
     * interval and its timeout to fail it, and every send or ACK written meanwhile is lost with
     * the socket. So it is cancelled now, the way a probe redial drops a dead socket: the
     * connection counts as down, so sends are refused as not connected, the waiters fail, and the
     * new generation leaves the old socket's late callbacks superseded. The frames it already
     * queued are still decoded and handled, as after any redial, but their ACKs never reach the
     * mediator on that socket: an ACK sent while no socket is open is dropped ([MediatorSender.sendAck]),
     * and one sent once the next socket is open goes out on that socket, where the mediator does
     * not match it. The mediator redelivers what stays unACKed, and the de-duplication absorbs the
     * copy. The dial this starts pauses at once, as there is no network ([isUnusable]), and
     * the next default network dials when its change settles.
     */
    private fun onLostLocked(lostHandle: Long?) {
        if (!isWanted() || !hasSocket()) return
        val dialledOn = socketHandle
        if (dialledOn != null && dialledOn != lostHandle) {
            Logger.d(TAG, "Default network lost - the socket runs on another network, left to the next default")
            return
        }
        redial("Default network lost", true)
    }
}
