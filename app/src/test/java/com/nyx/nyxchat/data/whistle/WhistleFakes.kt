package com.nyx.nyxchat.data.whistle

import com.nyx.nyxchat.data.tor.PowSolver
import com.nyx.nyxchat.data.websocket.InboundDeliveries
import com.nyx.nyxchat.data.websocket.InboundOrigin
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/** Scripted collaborators of a whistle link: its socket, the factory that opens it, the inbound pipeline and the proof-of-work solver. */
internal class FakeSocket : WebSocket {
    val sent = mutableListOf<String>()
    var cancelled = false
    var closed = false
    var queued = 0L

    override fun request(): Request = Request.Builder().url("http://127.0.0.1/").build()
    override fun queueSize(): Long = queued
    override fun send(text: String): Boolean {
        if (cancelled || closed) return false
        sent += text
        return true
    }
    override fun send(bytes: ByteString): Boolean = false
    override fun close(code: Int, reason: String?): Boolean {
        closed = true
        return true
    }
    override fun cancel() {
        cancelled = true
    }
}

/** [millis] as an HTTP `Date` header value. */
internal fun httpDate(millis: Long): String = SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss 'GMT'", Locale.US).apply { timeZone = TimeZone.getTimeZone("GMT") }.format(Date(millis))

/** The mediator's time at the upgrade of every socket the [ScriptedSockets] opens, unless a test sets another or none. */
internal const val SERVER_TIME_MS = 1_700_000_000_000L

internal class ScriptedSockets : WhistleSocketFactory {
    val attempts = mutableListOf<Int>()
    val dids = mutableListOf<String>()
    val sockets = mutableListOf<FakeSocket>()
    val listeners = mutableListOf<WebSocketListener>()
    val released = mutableListOf<String>()
    var failWith: Throwable? = null

    /** The `Date` of the upgrade response, or null for a mediator that sends none. */
    var serverTimeMs: Long? = SERVER_TIME_MS

    override suspend fun open(whistleDid: String, attempt: Int, listener: WebSocketListener): WebSocket {
        attempts += attempt
        dids += whistleDid
        failWith?.let { throw it }
        val socket = FakeSocket()
        sockets += socket
        listeners += listener
        listener.onOpen(socket, upgradeResponse(socket))
        return socket
    }

    private fun upgradeResponse(socket: FakeSocket): Response = Response.Builder()
        .request(socket.request())
        .protocol(Protocol.HTTP_1_1)
        .code(101)
        .message("Switching Protocols")
        .apply { serverTimeMs?.let { header("Date", httpDate(it)) } }
        .build()

    override fun release(whistleDid: String) {
        released += whistleDid
    }
}

internal class RecordingDeliveries(var room: Boolean = true) : InboundDeliveries {
    val offered = mutableListOf<Pair<String, InboundOrigin>>()
    override fun offer(frame: String, origin: InboundOrigin): Boolean {
        if (room) offered += frame to origin
        return room
    }
}

internal class RecordingPow(var counter: Long = 77L) : PowSolver {
    val calls = mutableListOf<Triple<ByteArray, String, Int>>()
    override suspend fun solve(nonce: ByteArray, did: String, bits: Int): Long {
        calls += Triple(nonce, did, bits)
        return counter
    }
}
