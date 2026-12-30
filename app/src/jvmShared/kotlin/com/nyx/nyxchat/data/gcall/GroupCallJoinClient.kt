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
 * A peek takes [PEEK_BUDGET_MS] at most, and a patient one, as a join, [JOIN_ATTEMPT_MS]: the request is cancelled then, and the
 * answer is unknown. The joins of a call go to the onion host that answered last, and every third one after failures to a spare, which
 * may not be up; so do the peeks, counted apart. After a failed join, and a patient peek that got no answer, the room goes on under a
 * key of its own again: Arti keeps a circuit it does not know to be dead, and a connection that is stuck, for the next request with the
 * same key. After [KEYS_PER_ROOM] keys the first one comes round again.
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
    private val peekBudgetMs: Long = PEEK_BUDGET_MS,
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

    /** The onion host that answered last. */
    private val answeredHost = AtomicInteger(0)

    /** The peeks in a row that failed. */
    private val failedPeeks = AtomicInteger(0)

    /** A room somebody asks about. */
    private class HeldRoom {
        var holders = 0

        /** The joins that failed and the patient peeks without an answer. */
        var lostRequests = 0

        /** The keys whose port may be open. */
        val opened = LinkedHashSet<String>()
    }

    private val held = HashMap<String, HeldRoom>()

    /** A seat in [room], after [failed] requests of the same call in a row: a call that begins knows of no failure of the one before. */
    suspend fun join(room: String, auth: String, pid: String, failed: Int = 0): GroupCallJoinResult = withContext(Dispatchers.IO) {
        val body = JSONObject().put("room", room).put("auth", auth).put("pid", pid).toString().toRequestBody(JSON)
        val answer = withTimeoutOrNull(joinAttemptMs) { send(room, JOIN_PATH, body, answeredHost.get() + spareOf(failed)) } ?: Answer.TimedOut
        val grant = if (answer.code in 200..299) parseGrant(answer.text) else null
        if (grant != null) return@withContext GroupCallJoinResult.Granted(grant)
        synchronized(held) { held[room]?.let { it.lostRequests++ } }
        DiagLog.event(DiagCode.CALL_SETUP, DiagKey.OUTCOME to outcomeOf(answer), DiagKey.ICE to 0)
        GroupCallJoinResult.Failed(
            when (answer.code) {
                404 -> GroupCallFailure.GONE
                429 -> GroupCallFailure.RATE_LIMITED
                else -> GroupCallFailure.UNAVAILABLE
            },
        )
    }

    /** How many places after the host that answered last the request after [failed] others goes: none, but for each third one. */
    private fun spareOf(failed: Int): Int {
        val spares = onionHosts.hosts.size - 1
        return if (spares < 1 || failed % 3 != 2) 0 else 1 + failed / 3 % spares
    }

    private fun outcomeOf(answer: Answer): Int = when {
        answer == Answer.TimedOut -> DiagGroupJoin.TIMED_OUT
        answer == Answer.NoTor -> DiagGroupJoin.TOR_NOT_RUNNING
        answer == Answer.None -> DiagGroupJoin.NO_ANSWER
        answer.code >= 500 -> DiagGroupJoin.HTTP_5XX
        answer.code >= 400 -> DiagGroupJoin.HTTP_4XX
        else -> DiagGroupJoin.BAD_ANSWER
    }

    /**
     * How many are in [room] now (`POST /gcall/peek`), with the same proof as a join and no pseudonym. Only a whole `{"n": k}` is a
     * count, and anything else is unknown, with its `Retry-After` when it gave one. A 404 with the mediator's own body says that it
     * holds no such room; a proxy or a mediator without the route answers with another body. A [patient] one has the time of a join,
     * in which a new circuit can come up, and leaves a circuit that gave no answer.
     */
    suspend fun peek(room: String, auth: String, patient: Boolean): GroupCallPeek = withContext(Dispatchers.IO) {
        val body = JSONObject().put("room", room).put("auth", auth).toString().toRequestBody(JSON)
        val host = answeredHost.get() + spareOf(failedPeeks.get())
        val answer = withTimeoutOrNull(if (patient) joinAttemptMs else peekBudgetMs) { send(room, PEEK_PATH, body, host) } ?: Answer.TimedOut
        val lost = answer == Answer.TimedOut || answer == Answer.None
        if (lost || answer.code >= 500) failedPeeks.incrementAndGet()
        if (lost && patient) synchronized(held) { held[room]?.let { it.lostRequests++ } }
        when (answer.code) {
            in 200..299 -> GroupCallPeek(parseCount(answer.text))
            else -> GroupCallPeek(null, answer.retryAfterSeconds?.let { it * 1_000L }, notFound = answer.code == 404 && isNotFound(answer.text))
        }
    }

    /** One more holder of [room]'s isolation key: it stays open until every holder gave it back. */
    fun hold(room: String) {
        synchronized(held) { held.getOrPut(room, ::HeldRoom).holders++ }
    }

    /** A holder of [room]'s key gives it back: the call ended, or it stopped asking. The last one closes the port. */
    fun release(room: String) {
        synchronized(held) {
            val use = held[room] ?: return
            if (--use.holders > 0) return
            held.remove(room)
            // Under the lock: a holder that comes now opens the port after it closed, not before
            use.opened.forEach(releaseKey)
        }
    }

    private sealed class Answer(val code: Int, val text: String? = null, val retryAfterSeconds: Long? = null) {
        class Received(code: Int, text: String?, retryAfterSeconds: Long?) : Answer(code, text, retryAfterSeconds)

        /** No server answered: the connection failed, or there is no address to ask. */
        data object None : Answer(0)

        data object TimedOut : Answer(0)

        /** Tor carries nothing now. */
        data object NoTor : Answer(0)
    }

    /** The answer to [body] at [path] on the route of the level, over Tor from the onion host at [host], counted round. */
    private suspend fun send(room: String, path: String, body: okhttp3.RequestBody, host: Int): Answer = if (route.isTor) sendOnion(room, path, body, host) else sendClearnet(path, body)

    private suspend fun sendClearnet(path: String, body: okhttp3.RequestBody): Answer {
        val url = origin?.newBuilder()?.encodedPath(path)?.query(null)?.fragment(null)?.build() ?: return Answer.None
        return post(clearnet, url, body)
    }

    private suspend fun sendOnion(room: String, path: String, body: okhttp3.RequestBody, host: Int): Answer {
        val hosts = onionHosts.hosts
        if (hosts.isEmpty()) return Answer.None
        hold(room)
        var client: OkHttpClient? = null
        try {
            // Noted before the port opens: a request that is cancelled meanwhile would leave it open
            val key = synchronized(held) {
                val use = held.getValue(room)
                isolationKey(room, use.lostRequests % KEYS_PER_ROOM).also(use.opened::add)
            }
            client = onionClient(key)
            val index = Math.floorMod(host, hosts.size)
            val answer = post(client, HttpUrl.Builder().scheme("http").host(hosts[index]).encodedPath(path).build(), body)
            if (answer.code in 200..299 || answer.code == 404 || answer.code == 429) {
                answeredHost.set(index)
                failedPeeks.set(0)
            }
            return answer
        } catch (e: TorNotRunningException) {
            return Answer.NoTor
        } catch (e: TorEngineException) {
            return Answer.NoTor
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
                    override fun onFailure(call: Call, e: IOException) = continuation.resume(Answer.None)

                    override fun onResponse(call: Call, response: Response) {
                        val answer = try {
                            response.use(::answerOf)
                        } catch (e: IOException) {
                            Answer.None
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
        return Answer.Received(response.code, text, response.header("Retry-After")?.trim()?.toLongOrNull()?.takeIf { it >= 0 }?.coerceAtMost(MAX_RETRY_AFTER_S))
    }

    companion object {
        /** The Tor isolation key of one room's join and peek; nothing else uses it. */
        private fun isolationKey(room: String, index: Int) = "nyx-gcall-$room" + if (index > 0) "-$index" else ""

        /** Every key has a port open until the last holder of the room lets go, and all of Tor shares one session's ports. */
        private const val KEYS_PER_ROOM = 8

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
