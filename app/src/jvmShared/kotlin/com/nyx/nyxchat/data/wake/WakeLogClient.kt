package com.nyx.nyxchat.data.wake

import com.nyx.nyxchat.constants.AppConstants
import com.nyx.nyxchat.data.tor.OnionHosts
import com.nyx.nyxchat.data.tor.PowSolver
import com.nyx.nyxchat.data.tor.TorHttp
import com.nyx.nyxchat.utils.logging.Logger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import org.json.JSONObject
import java.io.IOException
import java.util.Base64
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** Where a pass reads the wake log. [WakeLogClient] reads it over Tor; a test hands in pages. */
interface WakeLogReader {
    /**
     * The entries of [day] from [from] on, or null when the day is outside the log's retention.
     *
     * @throws IOException when the log could not be read
     */
    suspend fun page(day: Long, from: Long): WakeLogPage?
}

/**
 * The client of the mediator's public wake log (`docs/protocols/mailboxes.md`, "The wake log"), over Tor on the isolation key
 * `nyx-wake` to the baked onion address: `GET /wake/v1/log?day&from`, and the WebSocket
 * `/wake/v1/stream`, which sends the log from a cursor and then every new entry in batches. It never
 * authenticates and carries no session: every reader gets the same bytes. The stream asks for a proof
 * of work over the fixed text `wake` in place of a DID.
 */
@Singleton
class WakeLogClient @Inject constructor(
    private val torHttp: TorHttp,
    private val onionHosts: OnionHosts,
    private val pow: PowSolver,
) : WakeLogReader {

    override suspend fun page(day: Long, from: Long): WakeLogPage? {
        val hosts = onionHosts.hosts
        check(hosts.isNotEmpty()) { "No onion host" }
        val client = torHttp.client(AppConstants.Mailbox.WAKE_ISOLATION_KEY)
        var failure: IOException? = null
        try {
            for (host in hosts) {
                val url = "http://$host/wake/v1/log".toHttpUrl().newBuilder().addQueryParameter("day", day.toString()).addQueryParameter("from", from.toString()).build()
                try {
                    val outcome = client.newCall(Request.Builder().url(url).build()).await().use { response ->
                        when {
                            response.code == NOT_FOUND -> Outcome.Missing
                            !response.isSuccessful -> throw IOException("The wake log answered ${response.code}")
                            else -> Outcome.Page(withContext(Dispatchers.IO) { bodyOf(response) })
                        }
                    }
                    return (outcome as? Outcome.Page)?.let { WakeLogPage.parse(it.bytes) ?: throw IOException("The wake log answered a page that does not parse") }
                } catch (e: IOException) {
                    failure = e
                }
            }
        } finally {
            shutDown(client)
        }
        throw failure ?: IOException("No wake log host answered")
    }

    /**
     * The pieces of the log from [day] and [from] on, then every new one, until the socket ends or the
     * collector is cancelled; an end is the flow's close, with the cause when the socket failed. One
     * socket, to the first host: the caller redials with [attempt] counting the failures since the last good frame.
     */
    fun stream(day: Long, from: Long, attempt: Int): Flow<WakeLogPage> = callbackFlow {
        val hosts = onionHosts.hosts
        check(hosts.isNotEmpty()) { "No onion host" }
        val client = torHttp.builder(AppConstants.Mailbox.WAKE_ISOLATION_KEY)
            .readTimeout(0, TimeUnit.MILLISECONDS)
            .pingInterval(AppConstants.Whistle.PING_INTERVAL_S, TimeUnit.SECONDS)
            .build()
        val request = Request.Builder().url("ws://${hosts[Math.floorMod(attempt, hosts.size)]}/wake/v1/stream").build()
        val socket = client.newWebSocket(
            request,
            object : WebSocketListener() {
                override fun onMessage(webSocket: WebSocket, text: String) {
                    val hello = helloOf(text) ?: return
                    launch {
                        val counter = withTimeoutOrNull(AppConstants.Whistle.POW_DEADLINE_MS) { pow.solve(hello.nonce, AppConstants.Mailbox.WAKE_POW_TEXT, hello.bits) }
                        if (counter == null) {
                            webSocket.close(NORMAL_CLOSE, null)
                        } else {
                            webSocket.send(subscribe(hello.challenge, counter, day, from))
                        }
                    }
                }

                override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                    val page = WakeLogPage.parse(bytes.toByteArray())
                    if (page == null) webSocket.close(PROTOCOL_CLOSE, null) else trySend(page)
                }

                override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                    webSocket.close(NORMAL_CLOSE, null)
                }

                override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                    close()
                }

                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    close(IOException("The wake stream failed (${t.javaClass.simpleName})"))
                }
            },
        )
        awaitClose {
            socket.cancel()
            shutDown(client)
        }
    }

    private sealed interface Outcome {
        data object Missing : Outcome
        class Page(val bytes: ByteArray) : Outcome
    }

    private fun bodyOf(response: Response): ByteArray {
        val source = response.body.source()
        source.request(MAX_BODY + 1)
        if (source.buffer.size > MAX_BODY) throw IOException("The wake log answered too much")
        return source.buffer.readByteArray()
    }

    private suspend fun Call.await(): Response = suspendCancellableCoroutine { continuation ->
        continuation.invokeOnCancellation { cancel() }
        enqueue(
            object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    continuation.resumeWithException(e)
                }

                override fun onResponse(call: Call, response: Response) {
                    continuation.resume(response)
                }
            },
        )
    }

    private class Hello(val challenge: String, val nonce: ByteArray, val bits: Int)

    /** The hello of the stream, or null when [text] is not one or asks for work this client does not give. */
    private fun helloOf(text: String): Hello? = try {
        val json = JSONObject(text)
        val pow = json.getJSONObject("pow")
        val challenge = json.getString("challenge")
        val bits = pow.getInt("bits_known")
        if (!json.getString("type").endsWith("/hello") || pow.getString("alg") != "sha256" || bits !in 0..AppConstants.Mailbox.WAKE_POW_MAX_BITS) {
            null
        } else {
            Hello(challenge, Base64.getUrlDecoder().decode(challenge), bits)
        }
    } catch (e: Exception) {
        Logger.w(TAG, "A wake stream message was not a hello")
        null
    }

    private fun subscribe(challenge: String, counter: Long, day: Long, from: Long): String = JSONObject()
        .put("type", SUBSCRIBE_TYPE)
        .put("challenge", challenge)
        .put("pow", JSONObject().put("n", counter))
        .put("day", day)
        .put("from", from)
        .toString()

    private fun shutDown(client: OkHttpClient) {
        client.dispatcher.executorService.shutdown()
        client.connectionPool.evictAll()
    }

    private companion object {
        const val TAG = "WakeLogClient"
        const val NOT_FOUND = 404
        const val NORMAL_CLOSE = 1000
        const val PROTOCOL_CLOSE = 1002
        const val SUBSCRIBE_TYPE = "https://didcomm.org/navia/1.0/wake-subscribe"
        const val MAX_BODY = AppConstants.Mailbox.LOG_HEADER_BYTES + AppConstants.Mailbox.LOG_MAX_ENTRIES.toLong() * AppConstants.Mailbox.TAG_BYTES
    }
}
