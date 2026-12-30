package com.nyx.nyxchat.data.tor

import okhttp3.ConnectionPool
import okhttp3.CookieJar
import okhttp3.Dns
import okhttp3.HttpUrl
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Response
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The one factory of OkHttp clients that talk to the mediator's onion service.
 * Every whistle request, WebSocket, blob transfer and directory fetch over Tor is made on a client
 * from here, and no other client may dial an onion host ([NoOnionDns], [OnionDialPolicy]).
 *
 * What a client is:
 *  - **Only through Tor.** Its proxy is the SOCKS5 port that [TorPorts.openPort] gave for its
 *    isolation key (one key per whistle DID, one for the directory), so circuits are not shared
 *    between keys. The proxy address is the IPv4 literal `127.0.0.1`, where navia-tor listens:
 *    `InetAddress.getLoopbackAddress()` is `::1` on Android, which nothing listens on. There is no proxy selector, no direct route and no retry that could pick another
 *    one: a dead port is an error, and no request goes out by any other way.
 *  - **Logged in.** The port wants a username and password: the key the native client knows the
 *    port by and the session's secret. [TorSocksCredentials] gives them to each connection of the
 *    client (and to nothing else); the secret is read from the session when a connection asks,
 *    never held by the client, so a client of an ended session cannot log in.
 *  - **Remote DNS.** OkHttp hands an unresolved host to a SOCKS proxy, and the client's [Dns] is a
 *    tripwire that throws, so a name is never sent to the phone's resolver. Were a code path to
 *    ask, it would fail instead of leak.
 *  - **Allow-listed.** [OnionDialPolicy] runs before a connection: only `http` (the scheme of
 *    `ws` too) to a baked onion host on port 80, and only while the session that opened the port
 *    still runs. Anything else is refused with an [OnionDialRefusedException]. Redirects are not
 *    followed.
 *  - **Alone.** Its own connection pool and dispatcher, no cookie jar, no cache, nothing shared
 *    with the app's client.
 *  - **Nothing of the phone.** Every request carries `User-Agent: nyx` and `Accept-Language: en`,
 *    since OkHttp's default agent and the locale would tell the operator the OS and the language.
 *
 * A client belongs to the Tor session that was running when it was made. After [TorController.stop],
 * a wipe or a restart it refuses every request; make a new one. Do not clear the interceptors,
 * set a proxy, a DNS or a redirect rule on the builder: those are what keep a request on Tor.
 */
@Singleton
class TorHttp @Inject constructor(
    private val ports: TorPorts,
    private val onionHosts: OnionHosts,
) {
    /**
     * A builder with the rules above for [isolationKey]; set timeouts or a ping interval on it and
     * build. The key is any non-blank text, a whistle DID included: [TorController] maps it to the
     * key the native client sees. Each distinct key holds one native port until [release], and
     * navia-tor allows 64 per session.
     *
     * @throws TorNotRunningException when Tor does not run.
     * @throws TorEngineException when the native client refuses the port (`too_many_ports`, ...).
     */
    suspend fun builder(isolationKey: String): OkHttpClient.Builder = newBuilder(ports, onionHosts, isolationKey)

    suspend fun client(isolationKey: String): OkHttpClient = builder(isolationKey).build()

    /**
     * Gives back the port of [isolationKey]; the owner of a key calls it when the whistle (or the
     * directory view) is closed. A client made for the key stops working.
     */
    fun release(isolationKey: String) {
        TorSocksCredentials.forget(nativeIsolationKey(isolationKey))
        ports.closePort(isolationKey)
    }

    internal companion object {
        const val USER_AGENT = "nyx"
        const val ACCEPT_LANGUAGE = "en"
        const val CONNECT_TIMEOUT_SECONDS = 60L
        const val IO_TIMEOUT_SECONDS = 60L
        private const val POOL_IDLE_CONNECTIONS = 2
        private const val POOL_KEEP_ALIVE_SECONDS = 30L

        /** Where navia-tor's SOCKS listener is: the IPv4 loopback, as a literal so that no name is resolved. */
        private val SOCKS_HOST: InetAddress = InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))

        /** [builder] for a given set of ports; the tests call it with a [TorPorts] of their own. */
        suspend fun newBuilder(ports: TorPorts, onionHosts: OnionHosts, isolationKey: String): OkHttpClient.Builder {
            require(isolationKey.isNotBlank()) { "The isolation key is blank" }
            val port = ports.openPort(isolationKey)
            TorSocksCredentials.register(ports, port)
            return OkHttpClient.Builder()
                .proxy(Proxy(Proxy.Type.SOCKS, InetSocketAddress(SOCKS_HOST, port.number)))
                .dns(TripwireDns)
                .followRedirects(false)
                .followSslRedirects(false)
                .retryOnConnectionFailure(false)
                .cookieJar(CookieJar.NO_COOKIES)
                .cache(null)
                .connectionPool(ConnectionPool(POOL_IDLE_CONNECTIONS, POOL_KEEP_ALIVE_SECONDS, TimeUnit.SECONDS))
                .connectTimeout(CONNECT_TIMEOUT_SECONDS, TimeUnit.SECONDS)
                .readTimeout(IO_TIMEOUT_SECONDS, TimeUnit.SECONDS)
                .writeTimeout(IO_TIMEOUT_SECONDS, TimeUnit.SECONDS)
                .addInterceptor(OnionRequestGuard(onionHosts, ports, port))
        }
    }
}

/**
 * Whether a request may go to Tor's SOCKS port: `http` (OkHttp reads `ws` as `http`) to one of the
 * baked onion hosts on port 80, the only target navia-tor's port accepts. The same rule as
 * [com.nyx.nyxchat.data.network.security.MediatorDialPolicy] for the clearnet socket, for the onion one.
 */
internal object OnionDialPolicy {
    private const val ONION_PORT = 80

    /** Why a request to [url] may not go to Tor, or null. The text never names the host. */
    fun refusal(url: HttpUrl, hosts: OnionHosts): String? = when {
        url.scheme != "http" -> "the scheme is not http or ws"
        url.port != ONION_PORT -> "the port is not 80"
        url.host !in hosts -> "the host is not a baked onion host"
        else -> null
    }
}

/** [OnionRequestGuard] refused a request before a connection was made. The message holds the reason, never the URL. */
class OnionDialRefusedException(reason: String) : IOException("Onion request refused: $reason")

/**
 * The application interceptor of every [TorHttp] client: the policy, then the session check, then
 * whether the port is still this client's, then the fixed headers. Nothing reaches the socket before
 * it passes.
 */
internal class OnionRequestGuard(
    private val hosts: OnionHosts,
    private val ports: TorPorts,
    private val port: TorPort,
) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        OnionDialPolicy.refusal(request.url, hosts)?.let { throw OnionDialRefusedException(it) }
        if (!ports.isCurrent(port)) throw OnionDialRefusedException("the Tor session of this client has ended")
        if (!TorSocksCredentials.holds(port)) throw OnionDialRefusedException("the port of this client is no longer its own")
        return chain.proceed(
            request.newBuilder()
                .header("User-Agent", TorHttp.USER_AGENT)
                .header("Accept-Language", TorHttp.ACCEPT_LANGUAGE)
                .build(),
        )
    }
}

/** A [Dns] that is never to be asked: every lookup throws, so a leak shows as an error. */
internal object TripwireDns : Dns {
    override fun lookup(hostname: String): List<InetAddress> = throw UnknownHostException("A Tor request is never resolved here")
}
