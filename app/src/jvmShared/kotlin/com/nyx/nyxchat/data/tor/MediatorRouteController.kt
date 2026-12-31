package com.nyx.nyxchat.data.tor

import com.nyx.nyxchat.data.network.ClearnetTraffic
import com.nyx.nyxchat.data.websocket.WebSocketManager
import com.nyx.nyxchat.domain.tor.model.PrivacyLevel
import com.nyx.nyxchat.utils.logging.Logger
import dagger.Lazy
import okhttp3.OkHttpClient
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Moves the main account between the clearnet and Tor ("Use Tor for all chats",
 * `docs/protocols/whistles.md`, "Transport: one socket over Tor per whistle"): the only code that moves [MediatorRouteStore.setLevel] between the clearnet and Tor, and so
 * the only way the route goes back to the clearnet, which only the person asks for: behind a confirmation in
 * Settings, or by the button of the offer of Standard.
 *
 * A move is the whole migration: the choice is stored, the socket is retired and the new route is
 * dialled ([WebSocketManager.onRouteChanged]); the messages that waited stay in the outbox and go out
 * on the new connection, and the grants and transfers of an attachment follow the route through
 * [RoutedBlobTransfers].
 *
 * - **On.** The choice is stored first, which closes the [com.nyx.nyxchat.data.network.security.ClearnetGate]
 *   of every clearnet client; the calls those clients still have in flight are cancelled and their
 *   pooled connections closed (an idle HTTP/2 connection would keep pinging its host), so not a
 *   byte more leaves for a clearnet host; the clearnet socket is closed before the onion dial starts.
 * - **Off.** The choice is stored (an off that cannot be written leaves Tor on), the onion socket is
 *   closed and the clearnet dialled, and what the main account held of Tor, its two ports and its
 *   hold, is given back ([MainOnionRoute.release]).
 */
@Singleton
class MediatorRouteController @Inject constructor(
    private val store: MediatorRouteStore,
    private val sockets: Lazy<WebSocketManager>,
    private val onion: MainOnionRoute,
    private val onionHosts: OnionHosts,
    private val sharedClient: Lazy<OkHttpClient>,
    private val clearnetTraffic: Lazy<Set<@JvmSuppressWildcards ClearnetTraffic>>,
) {
    /** Whether this build can use the onion route: it carries an onion address. */
    val isAvailable: Boolean get() = !onionHosts.isEmpty

    /**
     * Moves from the clearnet to Tor, at [level] ([PrivacyLevel.TOR] or [PrivacyLevel.MAXIMUM]).
     *
     * @return whether the choice was stored; a build with no onion address stores nothing
     */
    suspend fun turnOn(level: PrivacyLevel = PrivacyLevel.TOR): Boolean {
        if (!isAvailable) return false
        val stored = store.setLevel(level)
        // The gate is shut now; what the clearnet clients had started is stopped, and the socket with it
        // The health probe builds on this client and shares its pool, so one eviction covers both
        sharedClient.get().let { client ->
            client.dispatcher.cancelAll()
            client.connectionPool.evictAll()
        }
        clearnetTraffic.get().forEach(ClearnetTraffic::cancelInFlight)
        sockets.get().onRouteChanged()
        return stored
    }

    /** Moves between the Tor and Maximum levels: the route stays on Tor, so only the choice is stored. @return whether it was stored */
    fun changeTorLevel(level: PrivacyLevel): Boolean = store.setLevel(level)

    /** @return whether the route is now the clearnet; false when the choice could not be written and Tor stays on */
    suspend fun turnOff(): Boolean {
        if (!store.setLevel(PrivacyLevel.STANDARD)) {
            Logger.w(TAG, "The route was not turned off: the choice could not be stored")
            return false
        }
        sockets.get().onRouteChanged()
        onion.release()
        return true
    }

    private companion object {
        const val TAG = "MediatorRouteController"
    }
}
