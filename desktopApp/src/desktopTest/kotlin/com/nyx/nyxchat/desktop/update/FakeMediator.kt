package com.nyx.nyxchat.desktop.update

import com.nyx.nyxchat.data.network.clearnetClient
import com.nyx.nyxchat.data.network.security.ClearnetGate
import com.nyx.nyxchat.data.tor.TorHttp
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import org.mockito.kotlin.any
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.mock
import java.net.InetSocketAddress
import java.util.Collections

private const val VIA_TOR = "X-Test-Via-Tor"

internal data class Asked(val path: String, val query: String?, val range: String?, val overTor: Boolean, val headers: Map<String, String>)

/** The update routes on this computer, and the two ways the app has to them. */
internal class FakeMediator : AutoCloseable {
    val files = mutableMapOf<String, ByteArray>()
    val asked: MutableList<Asked> = Collections.synchronizedList(mutableListOf())

    /** Answers a request in place of [serve] when it returns true. */
    var instead: (HttpExchange) -> Boolean = { false }

    var overTor = false
    var torIsReady = true
    val torKeys = mutableListOf<String>()
    val released = mutableListOf<String>()

    /** The client the app has for the mediator on the clearnet. */
    val pinned = clearnetClient(debug = true, gate = ClearnetGate { overTor })

    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        createContext("/") { exchange ->
            exchange.use {
                asked += Asked(
                    path = it.requestURI.path,
                    query = it.requestURI.query,
                    range = it.requestHeaders.getFirst("Range"),
                    overTor = it.requestHeaders.getFirst(VIA_TOR) != null,
                    headers = it.requestHeaders.entries.associate { header -> header.key.lowercase() to header.value.joinToString() },
                )
                if (!instead(it)) serve(it)
            }
        }
        start()
    }

    private val toServer = Interceptor { chain ->
        val request = chain.request()
        val url = request.url.newBuilder().host("127.0.0.1").port(server.address.port).build()
        chain.proceed(request.newBuilder().url(url).header(VIA_TOR, "1").build())
    }

    private val torHttp = mock<TorHttp> {
        onBlocking { builder(any()) } doAnswer {
            torKeys += it.getArgument<String>(0)
            OkHttpClient.Builder().addInterceptor(toServer)
        }
        on { release(any()) } doAnswer {
            released += it.getArgument<String>(0)
            Unit
        }
    }

    fun transport(onionHosts: List<String> = listOf("first.onion")) = UpdateTransport({ overTor }, { pinned }, "http://127.0.0.1:${server.address.port}", onionHosts, { torIsReady }, torHttp)

    fun serve(exchange: HttpExchange) {
        val content = files[exchange.requestURI.path.substringAfterLast('/')] ?: return exchange.sendResponseHeaders(404, -1)
        val range = exchange.requestHeaders.getFirst("Range") ?: return answer(exchange, 200, content)
        val (first, last) = range.removePrefix("bytes=").split('-').map(String::toInt)
        answer(exchange, 206, content.copyOfRange(first, minOf(last + 1, content.size)), "bytes $first-${minOf(last, content.size - 1)}/${content.size}")
    }

    /** An answer of [body]; [declared] longer than it cuts the connection after the body. */
    fun answer(exchange: HttpExchange, code: Int, body: ByteArray, contentRange: String? = null, declared: Long = body.size.toLong()) {
        contentRange?.let { exchange.responseHeaders.add("Content-Range", it) }
        exchange.sendResponseHeaders(code, declared)
        exchange.responseBody.write(body)
        exchange.responseBody.flush()
    }

    override fun close() = server.stop(0)
}
