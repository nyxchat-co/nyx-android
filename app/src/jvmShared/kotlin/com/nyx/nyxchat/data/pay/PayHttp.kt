package com.nyx.nyxchat.data.pay

import com.nyx.nyxchat.data.local.preferences.AutoDownloadPreferences
import com.nyx.nyxchat.data.tor.MediatorRouteStore
import com.nyx.nyxchat.data.tor.OnionHosts
import com.nyx.nyxchat.data.tor.TorBridgeSetting
import com.nyx.nyxchat.data.tor.TorBridgeStore
import com.nyx.nyxchat.data.tor.TorController
import com.nyx.nyxchat.data.tor.TorEngineException
import com.nyx.nyxchat.data.tor.TorHold
import com.nyx.nyxchat.data.tor.TorHttp
import com.nyx.nyxchat.data.tor.TorNotRunningException
import com.nyx.nyxchat.data.tor.TorStatus
import com.nyx.nyxchat.di.ApplicationScope
import com.nyx.nyxchat.utils.logging.Logger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * One request of the payment protocol: a `GET` of [path] when there is no [body], a `POST` of it
 * otherwise, to the [onionHosts] on Tor, or to [clearnetUrl] on the last route.
 */
internal class PayRequest(val onionHosts: List<String>, val path: String, val clearnetUrl: String?, val body: String?)

/** Any HTTP answer, an error status included: the other end was reached. */
internal class PayResponse(val status: Int, val body: String)

internal fun interface PayRoute {
    /** The answer, or null when this route could not reach the other end. */
    suspend fun send(request: PayRequest): PayResponse?
}

/**
 * The routes of a payment request, in the order the owner chose: Tor straight to the onion
 * service, over bridges when Tor cannot bootstrap without them, and then the plain network, with
 * no prompt. Buying Nyx is not a crime, so a blocked Tor is no reason to stop. The first route that
 * reaches the other end answers; a refusal of the service is an answer, not a reason to try the next route.
 */
@Singleton
class PayHttp internal constructor(private val plan: () -> List<PayRoute>) {

    @Inject
    constructor(
        tor: TorController,
        torHttp: TorHttp,
        bridges: TorBridgeStore,
        onionHosts: OnionHosts,
        client: OkHttpClient,
        mediatorRoute: MediatorRouteStore,
        preferences: AutoDownloadPreferences,
        @ApplicationScope scope: CoroutineScope,
    ) : this(
        fixed(
            listOf(
                TorPayRoute(tor, torHttp, bridges, onionHosts, scope, System::currentTimeMillis, TorFailureMemory(preferences) { !mediatorRoute.isTor }),
                ClearnetPayRoute(client),
            ),
        ),
    )

    internal suspend fun send(request: PayRequest): PayResponse? {
        for (route in plan()) route.send(request)?.let { return it }
        return null
    }

    /**
     * [send] for a document that is public and the same for everybody, which a purchase waits for: the next
     * route starts when the one before has not answered after [headMs], and the first good answer wins. A
     * batch request never does this: it keeps to the order.
     */
    internal suspend fun sendFirst(request: PayRequest, headMs: Long = HEAD_MS): PayResponse? = coroutineScope {
        val routes = plan()
        val answers = Channel<PayResponse?>(routes.size)
        val running = routes.mapIndexed { place, route ->
            launch {
                delay(headMs * place)
                answers.send(route.send(request)?.takeIf { it.status == 200 })
            }
        }
        val answer = routes.firstNotNullOfOrNull { answers.receive() }
        running.forEach { it.cancel() }
        answer
    }

    companion object {
        private const val HEAD_MS = 20_000L

        private fun fixed(routes: List<PayRoute>): () -> List<PayRoute> = { routes }
    }
}

/**
 * Remembers that Tor did not come up for a payment request, so that somebody on a network that blocks
 * Tor, who opens the app for less than the full wait, still gets a token. Nothing is remembered or used
 * while [plainAllowed] says that all chats go through Tor: there is no other route to hurry to.
 */
internal class TorFailureMemory(private val preferences: AutoDownloadPreferences, val plainAllowed: () -> Boolean) {
    /** Whether Tor failed in the last [KEEP_MS]. The mark is not renewed by a later failure, so Tor gets its full wait again after that. */
    fun isFresh(now: Long): Boolean = preferences.getString(KEY)?.toLongOrNull()?.let { now - it in 0 until KEEP_MS } ?: false

    fun failed(now: Long) = preferences.putString(KEY, now.toString())

    fun cameUp() {
        if (!preferences.getString(KEY).isNullOrEmpty()) preferences.putString(KEY, "")
    }

    companion object {
        const val KEY = "pay_tor_failed_at"
        const val KEEP_MS = 24L * 60 * 60 * 1000
    }
}

/**
 * Tor to the mediator's onion service, on an isolation key of its own that nothing else shares.
 *
 * Starts Tor with the person's choice, with a hold of its own, and waits for it to be ready. The
 * controller owns the route: a Tor that is already running keeps its route, and one that does not
 * bootstrap moves to a bridge by itself, which [READY_WAIT_MS] leaves room for once. When a bridge
 * was needed the hold is kept for [WINDOW_MS], so the retries of a rate limit or a lost answer do
 * not start Tor again. A request that went through a ready Tor and failed is not a bootstrap
 * failure: it goes to the plain network.
 *
 * A Tor that is not ready after [FIRST_WAIT_MS] is noted in [memory] at once, not after the full wait,
 * which a short session never sees the end of. With a fresh note the request goes on to the plain
 * network there and then.
 */
internal class TorPayRoute(
    private val tor: TorController,
    private val torHttp: TorHttp,
    private val bridges: TorBridgeStore,
    private val onionHosts: OnionHosts,
    private val scope: CoroutineScope,
    private val clock: () -> Long,
    private val memory: TorFailureMemory,
    private val readyWaitMs: Long = READY_WAIT_MS,
) : PayRoute {
    @Volatile
    private var windowUntil: Long? = null

    override suspend fun send(request: PayRequest): PayResponse? {
        val hosts = request.onionHosts.filter { it in onionHosts }
        if (hosts.isEmpty()) return null
        return try {
            if (ready(request)) dial(request, hosts) else null
        } catch (e: TorNotRunningException) {
            null
        } catch (e: TorEngineException) {
            null
        } finally {
            withContext(NonCancellable) {
                torHttp.release(ISOLATION_KEY)
                if (windowUntil == null) tor.release(TorHold.PAY)
            }
        }
    }

    private suspend fun ready(request: PayRequest): Boolean {
        tor.start(bridges::choice, TorHold.PAY)
        val firstWait = minOf(FIRST_WAIT_MS, readyWaitMs)
        if (!isReadyWithin(firstWait)) {
            // The keys document is raced over both routes and its Tor request is cancelled early, which says nothing about Tor
            if (request.body != null && request.clearnetUrl != null && memory.plainAllowed()) {
                val now = clock()
                if (memory.isFresh(now)) return false
                memory.failed(now)
            }
            if (!isReadyWithin(readyWaitMs - firstWait)) return false
        }
        memory.cameUp()
        if (tor.runningBridges != TorBridgeSetting.None) keepWindow()
        return true
    }

    private suspend fun isReadyWithin(waitMs: Long): Boolean = withTimeoutOrNull(waitMs) { tor.status.first { it == TorStatus.Ready } } != null

    private fun keepWindow() {
        val until = clock() + WINDOW_MS
        windowUntil = until
        scope.launch {
            delay(WINDOW_MS)
            expire(until)
        }
    }

    private suspend fun expire(until: Long) {
        if (windowUntil != until) return
        windowUntil = null
        withContext(NonCancellable) { tor.release(TorHold.PAY) }
    }

    private suspend fun dial(request: PayRequest, hosts: List<String>): PayResponse? {
        val client = torHttp.builder(ISOLATION_KEY).build()
        for (host in hosts) {
            val url = "http://$host${request.path}".toHttpUrlOrNull() ?: continue
            try {
                return client.newCall(requestOf(url, request.body)).await()
            } catch (e: IOException) {
                Logger.d(TAG, "A Tor route did not reach the issuer: ${e.javaClass.simpleName}")
            }
        }
        return null
    }

    companion object {
        const val ISOLATION_KEY = "nyx-pay"
        const val READY_WAIT_MS = 150_000L
        const val FIRST_WAIT_MS = 30_000L
        const val WINDOW_MS = 15L * 60 * 1000
        private const val TAG = "PayHttp"
    }
}

internal class ClearnetPayRoute(private val client: OkHttpClient) : PayRoute {
    override suspend fun send(request: PayRequest): PayResponse? {
        val url = request.clearnetUrl?.toHttpUrlOrNull() ?: return null
        return try {
            client.newCall(requestOf(url, request.body)).await()
        } catch (e: IOException) {
            null
        }
    }
}

private fun requestOf(url: okhttp3.HttpUrl, body: String?): Request = Request.Builder()
    .url(url)
    .apply { if (body == null) get() else post(body.toRequestBody(JSON)) }
    .build()

private val JSON = "application/json".toMediaType()

private suspend fun Call.await(): PayResponse = suspendCancellableCoroutine { continuation ->
    continuation.invokeOnCancellation { cancel() }
    enqueue(object : Callback {
        override fun onFailure(call: Call, e: IOException) {
            if (continuation.isActive) continuation.resumeWithException(e)
        }

        override fun onResponse(call: Call, response: Response) {
            val answer = try {
                response.use { PayResponse(it.code, it.body.string()) }
            } catch (e: IOException) {
                continuation.resumeWithException(e)
                return
            }
            continuation.resume(answer)
        }
    })
}
