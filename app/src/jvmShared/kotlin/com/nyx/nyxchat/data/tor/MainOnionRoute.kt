package com.nyx.nyxchat.data.tor

import com.nyx.nyxchat.constants.AppConstants
import com.nyx.nyxchat.di.WebSocketScope
import com.nyx.nyxchat.utils.logging.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import javax.inject.Singleton

/**
 * What the main account needs of Tor while "Use Tor for all chats" is on ([MediatorRouteStore]):
 * the client that runs, and the two isolated ways out, one for the WebSocket and one for the
 * blobs. The main socket and the main blobs go to the mediator's onion service, never to the
 * clearnet host, so every dial and every transfer of the account comes through here.
 *
 * - **The hold.** [awaitReady] holds [TorHold.MAIN] before it starts Tor with the saved bridges, so
 *   a release by another holder (a whistle, the Tor screen) does not stop the client under the
 *   socket, and the client stays awake in the background ([TorController.setDormant]). The hold
 *   lasts until the session ends ([endSession]) or the route is turned off ([release]).
 * - **The keys.** The socket's client is made for [KEY_SOCKET] and a blob call's for [KEY_BLOB]: two
 *   circuits, so a transfer cannot starve the socket's pings or hit the onion service's stream
 *   limit. Neither is a DID and neither is a whistle's or the directory's key, so the circuits of
 *   the main account are shared with nothing else ([TorHttp]). After
 *   [AppConstants.Mediator.ONION_DIALS_PER_CIRCUIT] dials that did not authenticate the socket's
 *   port is given back and opened again, which gives the next dial another circuit.
 *
 * [endSession] and [release] are the ends of that state: the session (a lock, a logout, a device
 * wipe, which stops Tor itself) and the person turning the route off. A dial that began after
 * [endSession] keeps the hold: the ending applies only while nothing newer has taken it up.
 */
@Singleton
class MainOnionRoute @Inject constructor(
    private val tor: TorController,
    private val bridges: TorBridgeStore,
    private val torHttp: TorHttp,
    private val onionHosts: OnionHosts,
    @WebSocketScope private val scope: CoroutineScope,
) {
    private val lifecycle = Mutex()

    /** Moved by every start of a dial and every [endSession], so an ending queued earlier can tell a newer dial took the hold up. */
    private val sessions = AtomicLong()

    @Volatile
    private var holding = false

    @Volatile
    private var socketClient: OkHttpClient? = null

    /** The sockets made since the last one that authenticated. */
    private val unanswered = AtomicInteger()

    /** The baked onion hosts, in the order a dial tries them. */
    val hosts: List<String> get() = onionHosts.hosts

    /**
     * Holds [TorHold.MAIN], starts Tor with the saved bridges and waits up to [timeoutMs] for it to be
     * ready. False when the build has no onion host or Tor was not ready in time ([isStarted] tells
     * a slow start from a failed one); the dial is then tried again. Nothing falls back to another route.
     */
    suspend fun awaitReady(timeoutMs: Long): Boolean {
        if (onionHosts.isEmpty) return false
        lifecycle.withLock {
            sessions.incrementAndGet()
            holding = true
            tor.start(bridges::choice, TorHold.MAIN)
        }
        return withTimeoutOrNull(timeoutMs) { tor.status.first { it == TorStatus.Ready } } != null
    }

    /** Whether a client runs: false when the start failed or none was asked for. One that runs may still be on its way to ready. */
    val isStarted: Boolean get() = tor.runningBridges != null

    /**
     * The client of the main socket: [TorHttp]'s for [KEY_SOCKET], with no read timeout (the
     * mediator pings every 20 s and drops a socket silent for 50 s), a ping of its own, and a call
     * timeout, which OkHttp applies to the open alone and lifts once the socket is upgraded. The
     * client of an earlier dial is shut down. It is asked for once per dial.
     *
     * @throws TorNotRunningException when Tor does not run
     * @throws TorEngineException when the native client refuses the port
     */
    suspend fun socketClient(): OkHttpClient {
        if (unanswered.get() >= AppConstants.Mediator.ONION_DIALS_PER_CIRCUIT) {
            socketClient?.let(::shutDown)
            socketClient = null
            torHttp.release(KEY_SOCKET)
            unanswered.set(0)
        }
        val client = torHttp.builder(KEY_SOCKET)
            .readTimeout(0, TimeUnit.MILLISECONDS)
            .callTimeout(AppConstants.Mediator.ONION_OPEN_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            .pingInterval(AppConstants.Mediator.ONION_PING_INTERVAL_S, TimeUnit.SECONDS)
            .build()
        socketClient?.let(::shutDown)
        socketClient = client
        unanswered.incrementAndGet()
        return client
    }

    /** A socket of the last [socketClient] authenticated: its circuit works. */
    fun socketAuthenticated() = unanswered.set(0)

    /**
     * A client for one blob call: [TorHttp]'s for [KEY_BLOB], with no call timeout. The caller shuts
     * it down after the call, as [com.nyx.nyxchat.data.attachments.transfer.TorBlobTransfers] does.
     *
     * @throws TorNotRunningException when Tor does not run
     * @throws TorEngineException when the native client refuses the port
     */
    suspend fun blobClient(): OkHttpClient = torHttp.builder(KEY_BLOB).callTimeout(0, TimeUnit.MILLISECONDS).build()

    /**
     * The session ended: after the call in flight, and only if no newer dial has taken the route up
     * since, the client is shut down, both ports are given back and the hold ends. Returns at once.
     */
    fun endSession() {
        if (!holding && socketClient == null) return
        val ended = sessions.incrementAndGet()
        scope.launch(NonCancellable) {
            lifecycle.withLock { if (sessions.get() == ended) drop() }
        }
    }

    /** The person turned the route off: the client is shut down, both ports are given back and the hold ends. */
    suspend fun release() {
        if (!holding && socketClient == null) return
        lifecycle.withLock { drop() }
    }

    private suspend fun drop() {
        socketClient?.let(::shutDown)
        socketClient = null
        unanswered.set(0)
        torHttp.release(KEY_SOCKET)
        torHttp.release(KEY_BLOB)
        if (holding) {
            holding = false
            try {
                tor.release(TorHold.MAIN)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.w(TAG, "Tor was not released (${e.javaClass.simpleName})")
            }
        }
    }

    private fun shutDown(client: OkHttpClient) {
        client.dispatcher.executorService.shutdown()
        client.connectionPool.evictAll()
    }

    companion object {
        private const val TAG = "MainOnionRoute"

        /** The isolation key of the main WebSocket; the circuits of nothing else. */
        const val KEY_SOCKET = "nyx-main-socket"

        /** The isolation key of the main account's blob transfers. */
        const val KEY_BLOB = "nyx-main-blob"
    }
}
