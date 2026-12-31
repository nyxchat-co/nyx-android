package com.nyx.nyxchat.desktop.update

import com.nyx.nyxchat.data.directory.MediatorOriginConfig
import com.nyx.nyxchat.data.tor.MediatorRouteStore
import com.nyx.nyxchat.data.tor.OnionHosts
import com.nyx.nyxchat.data.tor.TorController
import com.nyx.nyxchat.data.tor.TorEngineException
import com.nyx.nyxchat.data.tor.TorHttp
import com.nyx.nyxchat.data.tor.TorNotRunningException
import com.nyx.nyxchat.data.tor.TorStatus
import dagger.Lazy
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/**
 * How the update files reach this computer: `GET /update/v1/...` on the mediator. On Standard that is the app's pinned client.
 * At the levels that carry all chats over Tor it is the onion service through [TorHttp] on a key of its own, and nothing else:
 * a Tor that is not ready or an onion host that does not answer fails the request. The route is read at every request, and the
 * pinned client's own gate refuses a request of one that was made just as the level went up.
 *
 * A request carries no query and nothing that names this app's build or its user. It does not start Tor: the main socket holds
 * it for as long as there is a session to announce an update.
 *
 * One caller at a time.
 */
@Singleton
class UpdateTransport internal constructor(
    private val overTor: () -> Boolean,
    private val pinnedClient: () -> OkHttpClient,
    private val origin: String?,
    private val onionHosts: List<String>,
    private val torReady: suspend () -> Boolean,
    private val torHttp: TorHttp,
) {
    @Inject
    constructor(route: MediatorRouteStore, client: Lazy<OkHttpClient>, origin: MediatorOriginConfig, onionHosts: OnionHosts, tor: TorController, torHttp: TorHttp) : this(
        overTor = { route.isTor },
        pinnedClient = { client.get() },
        origin = origin.origin,
        onionHosts = onionHosts.hosts,
        torReady = { withTimeoutOrNull(TOR_WAIT_MS) { tor.status.first { it == TorStatus.Ready } } != null },
        torHttp = torHttp,
    )

    private var onionClient: OkHttpClient? = null

    /**
     * `GET [path]`, the bytes of [range] when one is given, and [read] run on the response on an IO thread. Redirects are not
     * followed. Cancelling the caller cancels the call.
     *
     * @throws IOException when no response came, or [read] could not read it
     */
    suspend fun <T> get(path: String, range: LongRange? = null, read: (Response) -> T): T {
        if (!overTor()) return call(standardClient(), request(origin ?: throw IOException("No mediator origin"), path, range), read)

        if (onionHosts.isEmpty() || !torReady()) throw IOException("Tor is not ready")
        val client = onionClient ?: newOnionClient().also { onionClient = it }
        var failure: IOException? = null
        for (host in onionHosts) {
            var answered = false
            try {
                return call(client, request("http://$host", path, range)) {
                    answered = true
                    read(it)
                }
            } catch (e: IOException) {
                currentCoroutineContext().ensureActive()
                failure = e
                // What was read of an answer is used; only a host that gave none is replaced by the next
                if (answered) break
            }
        }
        // The next request takes a new port, and with it a new circuit
        release()
        throw checkNotNull(failure)
    }

    /** Gives back the Tor port of this updater and closes its connections. */
    fun release() {
        val client = onionClient ?: return
        onionClient = null
        client.connectionPool.evictAll()
        client.dispatcher.executorService.shutdown()
        torHttp.release(ISOLATION_KEY)
    }

    private suspend fun newOnionClient(): OkHttpClient = try {
        torHttp.builder(ISOLATION_KEY).callTimeout(CALL_TIMEOUT_S, TimeUnit.SECONDS).build()
    } catch (e: TorNotRunningException) {
        throw IOException("Tor is not running")
    } catch (e: TorEngineException) {
        throw IOException("Tor refused a port (${e.code})")
    }

    // The builder keeps the pins, the gate, the fixed User-Agent and the dispatcher, whose calls a move to Tor cancels
    private fun standardClient(): OkHttpClient = pinnedClient().newBuilder()
        .followRedirects(false)
        .followSslRedirects(false)
        .callTimeout(CALL_TIMEOUT_S, TimeUnit.SECONDS)
        .build()

    private fun request(base: String, path: String, range: LongRange?): Request = Request.Builder()
        .url(base + path)
        .apply { if (range != null) header("Range", "bytes=${range.first}-${range.last}") }
        .build()

    private suspend fun <T> call(client: OkHttpClient, request: Request, read: (Response) -> T): T = coroutineScope {
        val call = client.newCall(request)
        // Unconfined and undispatched: its cancellation runs on the cancelling thread while the IO thread is still blocked
        val canceller = launch(Dispatchers.Unconfined, start = CoroutineStart.UNDISPATCHED) {
            try {
                awaitCancellation()
            } finally {
                call.cancel()
            }
        }
        try {
            withContext(Dispatchers.IO) { call.execute().use(read) }
        } finally {
            canceller.cancel()
        }
    }

    internal companion object {
        /** The isolation key of every update request over Tor, shared with nothing else. */
        const val ISOLATION_KEY = "nyx-update"

        const val TOR_WAIT_MS = 150_000L
        private const val CALL_TIMEOUT_S = 120L
    }
}
