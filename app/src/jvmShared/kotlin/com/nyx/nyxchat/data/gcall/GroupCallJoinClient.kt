package com.nyx.nyxchat.data.gcall

import com.nyx.nyxchat.BuildConfig
import com.nyx.nyxchat.data.attachments.transfer.BlobHttpClientFactory
import com.nyx.nyxchat.data.attachments.transfer.BlobUrlPolicy
import com.nyx.nyxchat.data.diag.DiagGroupJoin
import com.nyx.nyxchat.data.diag.DiagLog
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
import uniffi.navia_core.DiagCode
import uniffi.navia_core.DiagKey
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
 * and the call itself each [hold] the key while they ask about the room and [release] it after, and so does each request while it is
 * on its way; the port closes when the last holder gave it back, so nobody cuts the circuit from under another one's join.
 *
 * A peek takes [PEEK_BUDGET_MS] at most and a join [JOIN_ATTEMPT_MS]: the request is cancelled then, and the answer is unknown.
 * The first join of a call goes to the onion host that answered last, and each one after a failure to the next host: the others are
 * spares that may not be up, so a peek that failed does not send a join there.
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
    private val joinAttemptMs: Long = JOIN_ATTEMPT_MS,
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

    /** The onion host that answered last, and the one the next peek asks. */
    private val answeredHost = AtomicInteger(0)
    private val peekHost = AtomicInteger(0)

    /** How many hold each room's key, the rooms whose key has a port open, and how many joins of each held room failed in a row. */
    private val holders = HashMap<String, Int>()
    private val opened = HashSet<String>()
    private val failedJoins = HashMap<String, Int>()

    suspend fun join(room: String, auth: String, pid: String): GroupCallJoinResult = withContext(Dispatchers.IO) {
        val body = JSONObject().put("room", room).put("auth", auth).put("pid", pid).toString().toRequestBody(JSON)
        val failed = synchronized(holders) { failedJoins[room] ?: 0 }
        val answer = withTimeoutOrNull(joinAttemptMs) { send(room, JOIN_PATH, body, answeredHost.get() + failed) } ?: Answer.TIMED_OUT
        val grant = if (answer.code in 200..299) parseGrant(answer.text) else null
        if (grant != null) {
            synchronized(holders) { failedJoins.remove(room) }
            return@withContext GroupCallJoinResult.Granted(grant)
        }
        synchronized(holders) { if (room in holders) failedJoins[room] = failed + 1 }
        DiagLog.event(DiagCode.CALL_SETUP, DiagKey.OUTCOME to outcomeOf(answer), DiagKey.ICE to 0)
        GroupCallJoinResult.Failed(
            when (answer.code) {
                404 -> GroupCallFailure.GONE
                429 -> GroupCallFailure.RATE_LIMITED
                else -> GroupCallFailure.UNAVAILABLE
            },
        )
    }

    private fun outcomeOf(answer: Answer): Int = when {
        answer === Answer.TIMED_OUT -> DiagGroupJoin.TIMED_OUT
        answer === Answer.NO_TOR -> DiagGroupJoin.TOR_NOT_RUNNING
        answer === Answer.NONE -> DiagGroupJoin.NO_ANSWER
        answer.code >= 500 -> DiagGroupJoin.HTTP_5XX
        answer.code >= 400 -> DiagGroupJoin.HTTP_4XX
        else -> DiagGroupJoin.BAD_ANSWER
    }

    /**
     * How many are in [room] now (`POST /gcall/peek`), with the same proof as a join and no pseudonym. Only a whole `{"n": k}` is a
     * count, and anything else is unknown, with its `Retry-After` when it gave one. A 404 with the mediator's own body says that it
     * holds no such room; a proxy or a mediator without the route answers with another body.
     */
    suspend fun peek(room: String, auth: String): GroupCallPeek = withContext(Dispatchers.IO) {
        val body = JSONObject().put("room", room).put("auth", auth).toString().toRequestBody(JSON)
        val answer = withTimeoutOrNull(PEEK_BUDGET_MS) { send(room, PEEK_PATH, body, peekHost.get()) } ?: return@withContext GroupCallPeek(null)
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
    fun release(room: String) = synchronized(holders) {
        val left = (holders[room] ?: 0) - 1
        if (left > 0) {
            holders[room] = left
        } else {
            holders.remove(room)
            failedJoins.remove(room)
            // Under the lock: a holder that comes now opens the port after it closed, not before
            if (opened.remove(room)) releaseKey(isolationKey(room))
        }
    }

    private class Answer(val code: Int, val text: String? = null, val retryAfterSeconds: Long? = null) {
        companion object {
            /** No server answered: the connection failed, the time was up, or Tor carries nothing now. */
            val NONE = Answer(0)
            val TIMED_OUT = Answer(0)
            val NO_TOR = Answer(0)
        }
    }

    /** The answer to [body] at [path] on the route of the level, over Tor from the onion host at [host], counted round. */
    private suspend fun send(room: String, path: String, body: okhttp3.RequestBody, host: Int): Answer = if (route.isTor) sendOnion(room, path, body, host) else sendClearnet(path, body)

    private suspend fun sendClearnet(path: String, body: okhttp3.RequestBody): Answer {
        val url = origin?.newBuilder()?.encodedPath(path)?.query(null)?.fragment(null)?.build() ?: return Answer.NONE
        return post(clearnet, url, body)
    }

    private suspend fun sendOnion(room: String, path: String, body: okhttp3.RequestBody, host: Int): Answer {
        val hosts = onionHosts.hosts
        if (hosts.isEmpty()) return Answer.NONE
        hold(room)
        var client: OkHttpClient? = null
        try {
            client = onionClient(isolationKey(room))
            synchronized(holders) { opened.add(room) }
            val index = Math.floorMod(host, hosts.size)
            val answer = post(client, HttpUrl.Builder().scheme("http").host(hosts[index]).encodedPath(path).build(), body)
            if (answer.code in 200..299 || answer.code == 404 || answer.code == 429) {
                answeredHost.set(index)
                peekHost.set(index)
            } else if (path == PEEK_PATH) {
                peekHost.set(index + 1)
            }
            return answer
        } catch (e: TorNotRunningException) {
            return Answer.NO_TOR
        } catch (e: TorEngineException) {
            return Answer.NO_TOR
        } finally {
            client?.dispatcher?.executorService?.shutdown()
            client?.connectionPool?.evictAll()
            release(room)
        }
    }

    /** The answer to [body] at [url]; the request is cancelled with the caller, the body read included. */
    private suspend fun post(client: OkHttpClient, url: HttpUrl, body: okhttp3.RequestBody): Answer {
        val call = client.newCall(Request.Builder().url(url).post(body).header("Accept", "application/json").build())
        return suspendCancellableCoroutine { continuation ->
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(
                object : Callback {
                    override fun onFailure(call: Call, e: IOException) = continuation.resume(Answer.NONE)

                    override fun onResponse(call: Call, response: Response) {
                        val answer = try {
                            response.use(::answerOf)
                        } catch (e: IOException) {
                            Answer.NONE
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

        /** How long one join may take; a circuit that is still being built goes on without it, for the next one. */
        private const val JOIN_ATTEMPT_MS = 10_000L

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
