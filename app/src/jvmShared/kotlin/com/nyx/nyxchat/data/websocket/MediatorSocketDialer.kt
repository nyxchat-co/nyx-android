package com.nyx.nyxchat.data.websocket

import com.nyx.nyxchat.constants.AppConstants
import com.nyx.nyxchat.data.network.security.MediatorDialPolicy
import com.nyx.nyxchat.data.tor.MainOnionRoute
import com.nyx.nyxchat.data.tor.MediatorRoute
import com.nyx.nyxchat.data.tor.MediatorRouteStore
import com.nyx.nyxchat.utils.logging.Logger
import kotlinx.coroutines.CancellationException
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.lang.Math.floorMod
import javax.inject.Inject

/**
 * One dial of the main socket, made ready by a [MediatorSocketDialer]: the [route] it takes and the
 * way to open the socket on it.
 */
interface MediatorDial {
    val route: MediatorRoute

    /**
     * Opens the socket, reporting to [listener]. It only enqueues work, so the caller may hold its
     * state lock.
     */
    fun open(listener: WebSocketListener): WebSocket
}

/** The route the dial would take is not up yet (Tor is still starting): nothing was dialled, so nothing failed. */
class RouteNotReadyException : Exception("The route is not ready")

/**
 * How [WebSocketManager] gets its socket: the one place the main account's WebSocket is dialled,
 * and by the route the person chose ([MediatorRouteStore]). A test hands in a scripted one.
 */
interface MediatorSocketDialer {
    /**
     * Gets one dial ready, outside the manager's state lock: whatever the route needs first (the
     * onion route waits for Tor to be ready) is done here. [attempt] counts the failed tries since the
     * last good one, so a dead onion host is followed by the next.
     *
     * @return the dial, or null when this attempt cannot go (a refused URL), which the dial loop
     *   retries after its backoff; no other route is tried
     * @throws RouteNotReadyException when the route is not up yet, so no dial was made: the loop
     *   asks again shortly, and the wait is not counted as a failed try
     */
    suspend fun prepare(attempt: Int): MediatorDial?

    /** The socket of the last dial authenticated. */
    fun onAuthenticated()

    /** The session ended (a lock, a logout): what the onion route held is given back, unless a newer dial took it up. Returns at once. */
    fun endSession() = Unit

    /** The route is no longer the onion one: what it held is given back now. */
    suspend fun release() = Unit
}

/**
 * The clearnet route: [BASE_URL_WEBSOCKET][com.nyx.nyxchat.BuildConfig.BASE_URL_WEBSOCKET] on the app's
 * pinned client. With [requirePinned] the URL must be `wss` with a pin naming its host
 * ([MediatorDialPolicy]); a dial that fails the rule is not made, and is retried like any other.
 */
class ClearnetMediatorDialer(
    private val client: OkHttpClient,
    private val url: String,
    private val requirePinned: Boolean,
) : MediatorSocketDialer {

    override suspend fun prepare(attempt: Int): MediatorDial? {
        // OkHttp's pinner passes a host no pin names, so the socket is not dialled unless a pin
        // names the mediator's host
        if (requirePinned) {
            val refusal = MediatorDialPolicy.refusal(url, client.certificatePinner)
            if (refusal != null) {
                Logger.security(TAG, "Refusing to dial the mediator: $refusal")
                return null
            }
        }
        val request = Request.Builder().url(url).build()
        return object : MediatorDial {
            override val route = MediatorRoute.CLEARNET
            override fun open(listener: WebSocketListener): WebSocket = client.newWebSocket(request, listener)
        }
    }

    /** Nothing is kept between clearnet dials. */
    override fun onAuthenticated() = Unit

    private companion object {
        const val TAG = "MediatorDialer"
    }
}

/**
 * The onion route of "Use Tor for all chats": `ws://<onion host>/ws` on the client of
 * [MainOnionRoute.socketClient], once Tor is ready. The host is the build's `attempt % n`-th, so a
 * host that does not answer is followed by the next. Tor that is not ready within
 * [AppConstants.Mediator.ONION_TOR_WAIT_MS] is a [RouteNotReadyException] while it is still
 * starting, and the loop asks again without backing off, so the dial follows Tor's Ready; one that
 * could not be started gives no dial and backs off. The clearnet is never tried, and its client would refuse anyway
 * ([com.nyx.nyxchat.data.network.security.ClearnetGate]).
 */
class OnionMediatorDialer @Inject constructor(
    private val onion: MainOnionRoute,
) : MediatorSocketDialer {

    override suspend fun prepare(attempt: Int): MediatorDial? {
        if (!onion.awaitReady(AppConstants.Mediator.ONION_TOR_WAIT_MS)) {
            // A Tor that could not be started (or a build with no onion address) is a failed try like any other; one still starting is not
            if (!onion.isStarted) return null
            Logger.i(TAG, "Tor is not ready - the dial waits")
            throw RouteNotReadyException()
        }
        val client = try {
            onion.socketClient()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // The type only: the message of a Tor error can name a port or a key
            Logger.w(TAG, "The onion socket could not be made (${e.javaClass.simpleName})")
            return null
        }
        val hosts = onion.hosts
        if (hosts.isEmpty()) return null
        val request = Request.Builder().url("ws://${hosts[floorMod(attempt, hosts.size)]}/ws").build()
        return object : MediatorDial {
            override val route = MediatorRoute.ONION
            override fun open(listener: WebSocketListener): WebSocket = client.newWebSocket(request, listener)
        }
    }

    override fun onAuthenticated() = onion.socketAuthenticated()

    override fun endSession() = onion.endSession()

    override suspend fun release() = onion.release()

    private companion object {
        const val TAG = "MediatorDialer"
    }
}

/**
 * The dialer of the app: [onion] while the person's choice is Tor, [clearnet] otherwise, read at
 * each dial. A clearnet dial first gives back what the onion route still holds (a hold left by a dial
 * that the person's turning off overtook), so the client does not run on for a route nobody uses.
 */
class RoutedMediatorDialer(
    private val route: MediatorRouteStore,
    private val clearnet: MediatorSocketDialer,
    private val onion: MediatorSocketDialer,
) : MediatorSocketDialer {

    override suspend fun prepare(attempt: Int): MediatorDial? {
        if (route.isTor) return onion.prepare(attempt)
        onion.release()
        return clearnet.prepare(attempt)
    }

    override fun onAuthenticated() = onion.onAuthenticated()

    override fun endSession() = onion.endSession()

    override suspend fun release() = onion.release()
}
