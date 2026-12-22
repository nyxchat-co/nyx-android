package com.nyx.nyxchat.data.whistle

import com.nyx.nyxchat.constants.AppConstants
import com.nyx.nyxchat.data.tor.OnionHosts
import com.nyx.nyxchat.data.tor.TorHttp
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/**
 * How a whistle link gets its socket: the only place that dials for a whistle, and the only thing the
 * links reach the network by. A test hands in a scripted one.
 */
interface WhistleSocketFactory {
    /**
     * Opens the WebSocket of the account [whistleDid] to the mediator's onion service, reporting to
     * [listener]. [attempt] counts the failed tries since the last good one: attempt `n` goes to host
     * `n % hostCount`, so a dead host is followed by the next.
     *
     * @throws com.nyx.nyxchat.data.tor.TorNotRunningException when Tor does not run
     * @throws com.nyx.nyxchat.data.tor.TorEngineException when the native client refuses the port
     * @throws IllegalStateException when the build has no onion host
     */
    suspend fun open(whistleDid: String, attempt: Int, listener: WebSocketListener): WebSocket

    /** Gives back whatever [whistleDid]'s dials held: its Tor port and its client. The whistle is over. */
    fun release(whistleDid: String)
}

/**
 * [WhistleSocketFactory] over [TorHttp]: `ws://<onion host>/ws` on a client whose isolation key is
 * the whistle DID, with no read timeout (the mediator pings every 20 s and drops a socket silent for
 * 50 s) and a ping of its own. The client's fixed headers, its dial policy and its throwing DNS are
 * [TorHttp]'s, so the upgrade request carries `User-Agent: nyx` and `Accept-Language: en` only and
 * the host is handed to Tor unresolved.
 */
@Singleton
class TorWhistleSocketFactory @Inject constructor(
    private val torHttp: TorHttp,
    private val onionHosts: OnionHosts,
) : WhistleSocketFactory {

    private val clients = ConcurrentHashMap<String, OkHttpClient>()

    override suspend fun open(whistleDid: String, attempt: Int, listener: WebSocketListener): WebSocket {
        val hosts = onionHosts.hosts
        check(hosts.isNotEmpty()) { "No onion host" }
        val client = torHttp.builder(whistleDid)
            .readTimeout(0, TimeUnit.MILLISECONDS)
            .pingInterval(AppConstants.Whistle.PING_INTERVAL_S, TimeUnit.SECONDS)
            .build()
        clients.put(whistleDid, client)?.let(::shutDown)
        val request = Request.Builder().url("ws://${hosts[Math.floorMod(attempt, hosts.size)]}/ws").build()
        return client.newWebSocket(request, listener)
    }

    override fun release(whistleDid: String) {
        clients.remove(whistleDid)?.let(::shutDown)
        torHttp.release(whistleDid)
    }

    private fun shutDown(client: OkHttpClient) {
        client.dispatcher.executorService.shutdown()
        client.connectionPool.evictAll()
    }
}
