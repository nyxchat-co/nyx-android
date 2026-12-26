package com.nyx.nyxchat.data.gcall

import com.nyx.nyxchat.BuildConfig
import com.nyx.nyxchat.data.attachments.transfer.BlobHttpClientFactory
import com.nyx.nyxchat.data.attachments.transfer.BlobUrlPolicy
import com.nyx.nyxchat.data.directory.MediatorOriginConfig
import com.nyx.nyxchat.data.network.security.ClearnetGate
import com.nyx.nyxchat.data.tor.MediatorRouteStore
import com.nyx.nyxchat.data.tor.OnionHosts
import com.nyx.nyxchat.data.tor.TorEngineException
import com.nyx.nyxchat.data.tor.TorHttp
import com.nyx.nyxchat.data.tor.TorNotRunningException
import com.nyx.nyxchat.domain.gcall.GroupCallFailure
import com.nyx.nyxchat.domain.gcall.GroupCallGrant
import com.nyx.nyxchat.domain.gcall.GroupCallIceServer
import com.nyx.nyxchat.domain.gcall.GroupCallJoinResult
import com.nyx.nyxchat.domain.gcall.GroupCallPeek
import com.nyx.nyxchat.domain.gcall.PEEK_BUDGET_MS
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.resume

/**
 * `POST /gcall/join` (`docs/protocols/group-calls.md`, "Mediator"): an anonymous request that proves knowledge of the
 * call's secret and gets the SFU's address, a room token and relay servers back. It is never made on an
 * authenticated socket and carries no account, DID or session.
 *
 * The route is the main account's: the pinned clearnet origin through the blob client's rules (HTTPS, no
 * redirect, no cookie, no logging) while the route is the clearnet, the mediator's onion listener through
 * Tor while it is Tor. A call that leaves the route, as the IP sheet says, is the media; this request follows the level.
 * Over Tor, the join and the peek of a room have a Tor isolation key of their own, [isolationKey], shared with nothing else:
 * the blob key is an account's, and a request on its circuit would tie the room to the account. The strip, the ring watch, a tap
 * and the call itself each [hold] the key while they ask about the room and [release] it after; the port closes when the last
 * holder gave it back, so no holder cuts the circuit from under another one's join. A request made with no holder closes the
 * port when it is done.
 *
 * A peek takes [PEEK_BUDGET_MS] at most: the request is cancelled then, and the answer is unknown.
 * Nothing here logs a URL, a room or a token.
 */
@Singleton
class GroupCallJoinClient internal constructor(
    private val route: MediatorRouteStore,
    private val clearnet: OkHttpClient,
    private val origin: HttpUrl?,
    private val onionClient: suspend (isolationKey: String) -> OkHttpClient,
    private val releaseKey: (isolationKey: String) -> Unit,
    private val onionHosts: OnionHosts,
) {
    @Inject
    constructor(
        route: MediatorRouteStore,
        originConfig: MediatorOriginConfig,
        gate: ClearnetGate,
        torHttp: TorHttp,
        onionHosts: OnionHosts,
    ) : this(
        route,
        BlobHttpClientFactory.create(BlobUrlPolicy(originConfig.origin), BlobHttpClientFactory.pins(debug = BuildConfig.DEBUG), gate),
        originConfig.origin?.toHttpUrlOrNull()?.takeIf { it.isHttps },
        { key -> torHttp.client(key) },
        torHttp::release,
        onionHosts,
    )

    private val hostIndex = AtomicInteger(0)

    /** How many hold each room's key, and the rooms whose key has a port open. */
    private val holders = HashMap<String, Int>()
    private val opened = HashSet<String>()

    suspend fun join(room: String, auth: String, pid: String): GroupCallJoinResult = withContext(Dispatchers.IO) {
        val body = JSONObject().put("room", room).put("auth", auth).put("pid", pid).toString().toRequestBody(JSON)
        val answer = send(room, JOIN_PATH, body)
        when {
            answer == null -> GroupCallJoinResult.Failed(GroupCallFailure.UNAVAILABLE)
            answer.code == 404 -> GroupCallJoinResult.Failed(GroupCallFailure.GONE)
            answer.code == 429 -> GroupCallJoinResult.Failed(GroupCallFailure.RATE_LIMITED)
            answer.code !in 200..299 -> GroupCallJoinResult.Failed(GroupCallFailure.UNAVAILABLE)
            else -> parseGrant(answer.text)?.let { GroupCallJoinResult.Granted(it) } ?: GroupCallJoinResult.Failed(GroupCallFailure.UNAVAILABLE)
        }
    }

    /**
     * How many are in [room] now (`POST /gcall/peek`), with the same proof as a join and no pseudonym. Only a whole `{"n": k}` is a
     * count, and anything else is unknown, with its `Retry-After` when it gave one. A 404 with the mediator's own body says that it
     * holds no such room; a proxy or a mediator without the route answers with another body.
     */
    suspend fun peek(room: String, auth: String): GroupCallPeek = withContext(Dispatchers.IO) {
        val body = JSONObject().put("room", room).put("auth", auth).toString().toRequestBody(JSON)
        val answer = withTimeoutOrNull(PEEK_BUDGET_MS) { send(room, PEEK_PATH, body) } ?: return@withContext GroupCallPeek(null)
        when (answer.code) {
            in 200..299 -> GroupCallPeek(parseCount(answer.text))
            else -> GroupCallPeek(null, answer.retryAfterSeconds?.let { it * 1_000L }, notFound = answer.code == 404 && isNotFound(answer.text))
        }
    }

    /** One more holder of [room]'s isolation key: it stays open until every holder gave it back. */
    fun hold(room: String) {
        synchronized(holders) { holders[room] = (holders[room] ?: 0) + 1 }
    }

    /** A holder of [room]'s key gives it back: the call ended, or it stopped asking. The last one closes the port. */
    fun release(room: String) {
        val close = synchronized(holders) {
            val left = (holders[room] ?: 0) - 1
            if (left > 0) {
                holders[room] = left
                false
            } else {
                holders.remove(room)
                opened.remove(room)
            }
        }
        if (close) releaseKey(isolationKey(room))
    }

    private class Answer(val code: Int, val text: String?, val retryAfterSeconds: Long? = null)

    /** The answer to [body] at [path] on the route of the level, or null when no server answered. */
    private suspend fun send(room: String, path: String, body: okhttp3.RequestBody): Answer? = if (route.isTor) sendOnion(room, path, body) else sendClearnet(path, body)

    private suspend fun sendClearnet(path: String, body: okhttp3.RequestBody): Answer? {
        val url = origin?.newBuilder()?.encodedPath(path)?.query(null)?.fragment(null)?.build() ?: return null
        return post(clearnet, url, body)
    }

    private suspend fun sendOnion(room: String, path: String, body: okhttp3.RequestBody): Answer? {
        val hosts = onionHosts.hosts
        if (hosts.isEmpty()) return null
        val client = try {
            onionClient(isolationKey(room)).also { synchronized(holders) { opened.add(room) } }
        } catch (e: TorNotRunningException) {
            return null
        } catch (e: TorEngineException) {
            return null
        }
        try {
            val url = HttpUrl.Builder().scheme("http").host(hosts[Math.floorMod(hostIndex.get(), hosts.size)]).encodedPath(path).build()
            val answer = post(client, url, body)
            // A host that did not answer is followed by the next one on the next attempt
            if (answer == null || (answer.code !in 200..299 && answer.code != 404 && answer.code != 429)) hostIndex.incrementAndGet()
            return answer
        } finally {
            client.dispatcher.executorService.shutdown()
            client.connectionPool.evictAll()
            val unheld = synchronized(holders) { room !in holders && opened.remove(room) }
            if (unheld) releaseKey(isolationKey(room))
        }
    }

    /** The answer to [body] at [url]; the request is cancelled with the caller, the body read included. */
    private suspend fun post(client: OkHttpClient, url: HttpUrl, body: okhttp3.RequestBody): Answer? {
        val call = client.newCall(Request.Builder().url(url).post(body).header("Accept", "application/json").build())
        return suspendCancellableCoroutine { continuation ->
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(
                object : Callback {
                    override fun onFailure(call: Call, e: IOException) = continuation.resume(null)

                    override fun onResponse(call: Call, response: Response) {
                        val answer = try {
                            response.use(::answerOf)
                        } catch (e: IOException) {
                            null
                        }
                        continuation.resume(answer)
                    }
                },
            )
        }
    }

    private fun answerOf(response: Response): Answer {
        val text = if (!response.isSuccessful && response.code != 404) {
            null
        } else {
            response.body?.source()?.let { source ->
                source.request(MAX_RESPONSE_BYTES + 1)
                if (source.buffer.size > MAX_RESPONSE_BYTES) null else source.buffer.readUtf8()
            }
        }
        return Answer(response.code, text, response.header("Retry-After")?.trim()?.toLongOrNull()?.takeIf { it >= 0 }?.coerceAtMost(MAX_RETRY_AFTER_S))
    }

    companion object {
        /** The Tor isolation key of one room's join and peek; nothing else uses it. */
        internal fun isolationKey(room: String) = "nyx-gcall-$room"

        private const val JOIN_PATH = "/gcall/join"
        private const val PEEK_PATH = "/gcall/peek"
        private const val MAX_RETRY_AFTER_S = 3_600L
        private const val MAX_RESPONSE_BYTES = 16L * 1024
        private val JSON = "application/json".toMediaType()

        /** Whether [text] is the mediator's `{"error":"not_found"}`. */
        internal fun isNotFound(text: String?): Boolean = try {
            text != null && JSONObject(text).opt("error") == "not_found"
        } catch (e: org.json.JSONException) {
            false
        }

        /** The participant count [text] holds, or null for anything that is not `{"n": <count>}`. */
        internal fun parseCount(text: String?): Int? {
            if (text == null) return null
            return try {
                JSONObject(text).optInt("n", -1).takeIf { it >= 0 }
            } catch (e: org.json.JSONException) {
                null
            }
        }

        /**
         * The grant [text] holds, or null for anything else: a relay-only policy is the one this app takes, and an
         * answer that names another is refused whole.
         */
        internal fun parseGrant(text: String?): GroupCallGrant? {
            if (text == null) return null
            return try {
                val json = JSONObject(text)
                if (json.optString("ice_transport_policy") != "relay") return null
                val sfu = json.optString("sfu").takeIf { it.startsWith("wss://") } ?: return null
                val token = json.optString("token").takeIf { it.isNotBlank() } ?: return null
                val servers = json.optJSONArray("ice_servers")?.let(::iceServersOf) ?: return null
                if (servers.isEmpty()) return null
                GroupCallGrant(sfu, token, servers, json.optInt("ttl_s", 600))
            } catch (e: JSONException) {
                null
            }
        }

        private fun iceServersOf(array: JSONArray): List<GroupCallIceServer>? = (0 until array.length()).map { index ->
            val item = array.optJSONObject(index) ?: return null
            val urls = item.opt("urls").let { value ->
                when (value) {
                    is String -> listOf(value)
                    is JSONArray -> (0 until value.length()).map { value.optString(it) }
                    else -> return null
                }
            }
            if (urls.isEmpty() || urls.any { it.isBlank() }) return null
            GroupCallIceServer(urls, item.optString("username").ifBlank { null }, item.optString("credential").ifBlank { null })
        }
    }
}
