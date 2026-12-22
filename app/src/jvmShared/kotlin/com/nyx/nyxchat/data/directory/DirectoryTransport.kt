package com.nyx.nyxchat.data.directory

import com.nyx.nyxchat.data.tor.OnionHosts
import com.nyx.nyxchat.data.tor.TorBridgeStore
import com.nyx.nyxchat.data.tor.TorController
import com.nyx.nyxchat.data.tor.TorEngineException
import com.nyx.nyxchat.data.tor.TorHold
import com.nyx.nyxchat.data.tor.TorHttp
import com.nyx.nyxchat.data.tor.TorNotRunningException
import com.nyx.nyxchat.data.tor.TorStatus
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.net.SocketException
import javax.inject.Inject
import javax.inject.Singleton

/**
 * How the signed organisation directory and an organisation's logo reach the mediator
 * (`docs/protocols/whistles.md`, "Signed directory"). The only implementation, [TorDirectoryTransport], goes through Tor to
 * the mediator's onion service; nothing here is the app's pinned clearnet client, so a request that
 * names an organisation, or the one `GET /orgs/{id}` made just before a whistle opens, never leaves
 * from the phone's own address.
 */
interface DirectoryTransport {
    /**
     * `GET [path]` (an absolute path, a query included) with [headers] added, and [read] run on the
     * response, on an IO thread. Redirects are not followed, so a `3xx` is the response [read] sees.
     * When Tor refuses the dial to every host, the hosts are tried again after a short pause, twice at most.
     * Cancelling the caller cancels the call.
     *
     * @throws IOException when the request could not be made: Tor is not ready or kept refusing the dial, no onion host answered, the connection failed
     */
    suspend fun <T> get(path: String, headers: Map<String, String> = emptyMap(), read: (Response) -> T): T
}

/** Tor could not carry a directory request: it did not become ready, or the build has no onion host. The message is the reason only. */
class DirectoryTorException(reason: String) : IOException(reason)

/**
 * [DirectoryTransport] over [TorHttp], on an isolation key of its own ([ISOLATION_KEY]) that no
 * whistle shares: the directory's circuits are never the ones a whistle's frames use, and the
 * organisation a device looks at is not seen next to a whistle account. The request goes to
 * `http://<onion host>`, the hosts in the order the build lists them, and the next host is tried
 * when one cannot be connected to. Every client rule is [TorHttp]'s: remote DNS, no redirect, the
 * fixed headers, only a baked onion host.
 *
 * It asks Tor to start with the saved bridge choice, and to wake if it sleeps, and waits up to
 * [READY_WAIT_MS] for it to be ready: the directory is opened by a person on screen, which is one of
 * the three cases that may start Tor. A request is made only when the list has to be fetched (an
 * empty cache, or one older than the revalidation window), so showing a list that is fresh asks
 * nothing of Tor.
 */
@Singleton
class TorDirectoryTransport internal constructor(
    private val torHttp: TorHttp,
    private val onionHosts: OnionHosts,
    private val torReady: suspend () -> Boolean,
    private val retryPauses: List<Long> = RETRY_PAUSES_MS,
) : DirectoryTransport {

    @Inject
    constructor(torHttp: TorHttp, onionHosts: OnionHosts, tor: TorController, bridges: TorBridgeStore) : this(torHttp, onionHosts, { readyOf(tor, bridges) })

    override suspend fun <T> get(path: String, headers: Map<String, String>, read: (Response) -> T): T {
        val hosts = onionHosts.hosts
        if (hosts.isEmpty()) throw DirectoryTorException("No onion host")
        if (!torReady()) throw DirectoryTorException("Tor is not ready")
        val client = try {
            torHttp.builder(ISOLATION_KEY).build()
        } catch (e: TorNotRunningException) {
            throw DirectoryTorException("Tor is not running")
        } catch (e: TorEngineException) {
            throw DirectoryTorException("Tor refused a port (${e.code})")
        }
        try {
            var failure: IOException? = null
            for (pause in listOf(0L) + retryPauses) {
                delay(pause)
                for (host in hosts) {
                    val url = "http://$host$path".toHttpUrlOrNull() ?: throw DirectoryTorException("The path is not a URL")
                    val request = Request.Builder().url(url).get().apply { headers.forEach { (name, value) -> header(name, value) } }.build()
                    try {
                        return call(client, request, read)
                    } catch (e: IOException) {
                        // A cancelled call fails as an IOException: it ends the request, it does not move on to the next host
                        currentCoroutineContext().ensureActive()
                        failure = e
                    }
                }
                // A SOCKS reply other than success reaches OkHttp as a SocketException; a timeout is not one
                if (failure !is SocketException) break
            }
            if (failure is SocketException) throw DirectoryTorException("Tor could not reach the onion service")
            throw failure ?: DirectoryTorException("No onion host answered")
        } finally {
            client.dispatcher.executorService.shutdown()
            client.connectionPool.evictAll()
        }
    }

    private suspend fun <T> call(client: OkHttpClient, request: Request, read: (Response) -> T): T = coroutineScope {
        val call = client.newCall(request)
        // Unconfined and undispatched: it waits at once, and its cancellation runs on the cancelling
        // thread while the IO thread is still blocked in execute() or in [read]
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

    companion object {
        /** The isolation key of every directory and logo request: one, shared by no whistle. */
        const val ISOLATION_KEY = "nyx-directory"

        /** The pauses before the second and third pass over the hosts, in milliseconds. */
        val RETRY_PAUSES_MS = listOf(2_000L, 4_000L)

        /** How long a request waits for Tor to bootstrap, in milliseconds. */
        const val READY_WAIT_MS = 150_000L

        internal suspend fun readyOf(tor: TorController, bridges: TorBridgeStore): Boolean {
            // The directory's own hold, kept until the session ends: the Tor screen's release never stops a list that is being fetched
            // With the bridges the person chose, as every other start: a client that runs with them is not restarted without
            tor.start(bridges::choice, TorHold.DIRECTORY)
            tor.setDormant(false)
            return withTimeoutOrNull(READY_WAIT_MS) { tor.status.first { it == TorStatus.Ready } } != null
        }
    }
}
