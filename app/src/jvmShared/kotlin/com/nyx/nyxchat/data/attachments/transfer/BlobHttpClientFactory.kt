package com.nyx.nyxchat.data.attachments.transfer

import com.nyx.nyxchat.data.network.security.CertificatePins
import com.nyx.nyxchat.data.network.security.ClearnetGate
import okhttp3.CertificatePinner
import okhttp3.CookieJar
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Response
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * Builds the blob HTTP client's own [OkHttpClient] (`docs/protocols/attachments.md`, "Mediator control frames and transport").
 *
 * It shares nothing with the app's client of `NetworkModule`, whose `LoggingInterceptor` writes
 * every request URL to the debug log and would write a relay handle with
 * it. What it has:
 * - no logging interceptor, in any build, and no interceptor at all but [ClearnetGate] and [BlobHostGuard];
 * - no redirect followed, plain or TLS, so a grant cannot lead the app to a third host;
 * - no cookie jar and no cache, so nothing of a transfer is kept by OkHttp;
 * - no retry on a connection failure: each call is one attempt, and the transfer layer owns retries;
 * - the pins of the mediator, and [BlobHostGuard] ahead of every request, which refuses any
 *   origin but the mediator's and, where pins are enforced, any host without a pin, before a
 *   connection is opened;
 * - explicit timeouts: a connect, a read or a write that makes no progress for its time fails.
 *   There is no call timeout, as a 100 MiB transfer on a slow link takes as long as it takes.
 */
internal object BlobHttpClientFactory {

    /** How long a connection may take to open, TLS included. */
    const val CONNECT_TIMEOUT_MS = 15_000L

    /**
     * How long a read or a write may go without a byte: 30 s, the window over which the relay
     * itself gives up on a slow transfer (`408`).
     */
    const val READ_TIMEOUT_MS = 30_000L
    const val WRITE_TIMEOUT_MS = 30_000L

    /**
     * The pins of the mediator as this build enforces them ([CertificatePins.pinnerFor]). A release
     * build enforces every pin; a debug build only those of a host whose config says
     * `enforceInDebug`, as the app's client does (`NetworkModule`).
     *
     * @property pinner the pins
     * @property enforced whether this build enforces pins at all: then [BlobHostGuard] refuses a
     *   host that has none, so a transfer is never left unpinned
     */
    class BlobPins(val pinner: CertificatePinner, val enforced: Boolean)

    fun pins(debug: Boolean): BlobPins = BlobPins(CertificatePins.pinnerFor(debug), enforced = !debug)

    /**
     * The client for [policy] with [pins], from [builder]: a fresh [OkHttpClient.Builder] in the app;
     * tests pass one that trusts a local test server. Whatever interceptors [builder] carries are
     * dropped. [gate] stops every request while the main account's route is Tor, ahead of
     * [BlobHostGuard]: a clearnet blob client sends nothing then.
     */
    fun create(
        policy: BlobUrlPolicy,
        pins: BlobPins,
        gate: ClearnetGate,
        builder: OkHttpClient.Builder = OkHttpClient.Builder(),
        connectTimeoutMs: Long = CONNECT_TIMEOUT_MS,
        readTimeoutMs: Long = READ_TIMEOUT_MS,
        writeTimeoutMs: Long = WRITE_TIMEOUT_MS,
    ): OkHttpClient {
        builder.interceptors().clear()
        builder.networkInterceptors().clear()
        return builder
            .followRedirects(false)
            .followSslRedirects(false)
            .retryOnConnectionFailure(false)
            .cookieJar(CookieJar.NO_COOKIES)
            .cache(null)
            .certificatePinner(pins.pinner)
            .connectTimeout(connectTimeoutMs, TimeUnit.MILLISECONDS)
            .readTimeout(readTimeoutMs, TimeUnit.MILLISECONDS)
            .writeTimeout(writeTimeoutMs, TimeUnit.MILLISECONDS)
            .callTimeout(0, TimeUnit.MILLISECONDS)
            .addInterceptor(gate)
            .addInterceptor(BlobHostGuard(policy, pins))
            .addInterceptor(com.nyx.nyxchat.data.network.interceptor.FixedUserAgentInterceptor())
            .build()
    }
}

/**
 * Refuses a request before it leaves the app (`docs/protocols/attachments.md`, "Mediator control frames and transport"): an origin outside the
 * allowlist ([BlobUrlPolicy.isAllowedOrigin]), and, in a build that enforces pins, a host with no
 * pin. As an application interceptor it runs before OkHttp opens a connection, so no byte reaches
 * a host it refuses.
 */
internal class BlobHostGuard(
    private val policy: BlobUrlPolicy,
    private val pins: BlobHttpClientFactory.BlobPins,
) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val url = chain.request().url
        if (!policy.isAllowedOrigin(url)) throw BlobHostRefusedException(BlobHostRefusedException.Reason.NOT_ALLOWED)
        if (pins.enforced && pins.pinner.findMatchingPins(url.host).isEmpty()) {
            throw BlobHostRefusedException(BlobHostRefusedException.Reason.NOT_PINNED)
        }
        return chain.proceed(chain.request())
    }
}

/**
 * [BlobHostGuard] refused a request before it left the app, for [reason]. The message names the
 * reason only, never the URL.
 */
internal class BlobHostRefusedException(val reason: Reason) : IOException("Blob request refused: $reason") {
    enum class Reason {
        /** The origin is not one of the two blob origins, or not HTTPS. */
        NOT_ALLOWED,

        /** The build enforces pins and the host has none. */
        NOT_PINNED,
    }
}
