package com.nyx.nyxchat.data.websocket

import com.nyx.nyxchat.constants.AppConstants
import com.nyx.nyxchat.data.diag.DiagLog
import com.nyx.nyxchat.data.tor.MediatorRoute
import com.nyx.nyxchat.data.websocket.WebSocketManager.Companion.TAG
import com.nyx.nyxchat.data.websocket.control.MediatorDirectFrame
import com.nyx.nyxchat.utils.logging.Logger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import okio.utf8Size
import uniffi.navia_core.DiagCode
import uniffi.navia_core.DiagKey
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * The OkHttp listener of one dial attempt.
 *
 * **Invariant:** every callback belongs to exactly one connection generation. OkHttp keeps
 * delivering a socket's callbacks after we have moved on, a close frame in flight or a failure
 * racing a reconnect, so each callback first checks it still owns the current connection and
 * returns otherwise. Skipping that check lets a dead socket null out a live one's handle and
 * schedule a redundant dial.
 *
 * [framesReceived] is this socket's count of received frames, advanced as each one arrives and
 * before it is queued for decoding.
 */
internal class MediatorSocketListener(
    private val generation: Int,
    private val authMessageId: String,
    private val authDid: String,
    private val route: MediatorRoute,
    private val framesReceived: AtomicLong,
    private val connection: ConnectionView,
    private val host: Host,
    private val queues: InboundQueues,
    private val mediatorClockOffset: MediatorClockOffset,
    private val clock: ClockFault,
    private val scope: CoroutineScope,
) : WebSocketListener() {

    /** What the listener asks of the connection it belongs to. */
    interface Host {
        /** Whether a newer dial attempt has replaced the connection of [generation]. */
        fun isSuperseded(generation: Int): Boolean

        /** Marks the transport of [generation] open and returns true, unless the connection was replaced. */
        fun openIfCurrent(generation: Int): Boolean

        suspend fun authenticate(
            socket: WebSocket,
            generation: Int,
            authMessageId: String,
            authDid: String,
            hello: CompletableDeferred<String>,
            route: MediatorRoute,
            onAuthSending: () -> Unit,
        )

        /** The mediator answered the AUTH of [did] with [closing] (protocol 5.2). */
        fun onClosedRefusal(did: String, closing: ByteArray)

        fun onPowRequired(socket: WebSocket, generation: Int)

        fun onSuperseded()

        fun onConnectionLost(generation: Int)
    }

    /**
     * This socket's hello, whole: the challenge, and on the onion route the proof of work the
     * mediator asks for. The first frame of the socket that is one completes it; the frame is the
     * handshake's and is queued for no stage.
     */
    private val hello = CompletableDeferred<String>()
    private val helloTaken = AtomicBoolean(false)

    /** True once this socket's AUTH is on its way: a `closed` refusal is read only after that. */
    private val authSent = AtomicBoolean(false)

    /** True once a newer dial attempt has superseded this listener's connection. */
    private fun isSuperseded(): Boolean = host.isSuperseded(generation)

    override fun onOpen(
        webSocket: WebSocket,
        response: Response,
    ) {
        // Checked and marked open under the lock, so a redial that lands in between cannot be
        // followed by this retired socket reporting itself open.
        if (!host.openIfCurrent(generation)) {
            Logger.w(TAG, "Ignoring onOpen from a superseded connection")
            webSocket.close(1000, "Superseded by a newer connection")
            return
        }

        Logger.i(TAG, "✅ WEBSOCKET TRANSPORT OPEN - Waiting for the mediator's hello")
        DiagLog.event(DiagCode.WS_OPEN)

        // The mediator's own clock reading, before any queued frame can mislead the estimate
        // (runCatching: a response with no readable headers just leaves no estimate)
        runCatching { response.headers.getDate("Date") }.getOrNull()?.let {
            val now = System.currentTimeMillis()
            mediatorClockOffset.seed(it.time, now)
            clock.noteMediatorDate(it.time, now)
        }

        // Use the socket the callback handed us rather than the field: onOpen can fire before
        // `webSocket = okHttpClient.newWebSocket(...)` has assigned, and reading null there
        // would abandon the handshake without ever sending AUTH.
        scope.launch {
            host.authenticate(webSocket, generation, authMessageId, authDid, hello, route) { authSent.set(true) }
        }
    }

    override fun onMessage(
        webSocket: WebSocket,
        text: String,
    ) {
        if (isSuperseded()) return
        // Counted on arrival, not on decode: the frame proves the mediator still serves this
        // socket even while a decode stage is still working through the frames ahead of it.
        framesReceived.incrementAndGet()

        // The mediator speaks first: the hello with this socket's challenge. Only the first
        // frame that is one counts, and it goes no further than the AUTH waiting for it, so a
        // later frame of that shape finds the decode stages and fails their unpack.
        if (!helloTaken.get()) {
            if (MediatorDirectFrame.helloChallengeOf(text) != null && helloTaken.compareAndSet(false, true)) {
                Logger.d(TAG, "Mediator hello received")
                hello.complete(text)
                return
            }
        }

        if (authSent.get() && !connection.authenticatedOn(generation)) {
            MediatorDirectFrame.closingOf(text)?.let {
                host.onClosedRefusal(authDid, it)
                return
            }
        }

        // The onion listener answers an AUTH whose proof is too cheap, or none, with this one
        // plaintext word, before it ACKs anything
        if (route == MediatorRoute.ONION && text == POW_REQUIRED && !connection.authenticatedOn(generation)) {
            DiagLog.event(DiagCode.WS_AUTH_REFUSED, DiagKey.REASON to AUTH_POW_REQUIRED)
            host.onPowRequired(webSocket, generation)
            return
        }

        Logger.i(TAG, "🔔 RECEIVED MESSAGE - Length: ${text.length}")

        // Log if message seems unusually large
        if (text.length > 10000) {
            Logger.w(TAG, "⚠️ Unusually large message received: ${text.length} bytes")
        }

        if (isOversizedInbound(text)) {
            refuseOversizedFrame(webSocket, text.length.toLong(), kind = 0)
            return
        }
        queues.enqueue(text, generation, webSocket)
    }

    override fun onMessage(
        webSocket: WebSocket,
        bytes: ByteString,
    ) {
        if (isSuperseded()) return
        framesReceived.incrementAndGet()

        Logger.d(TAG, "Received binary message")
        if (bytes.size > AppConstants.WebSocket.MAX_INBOUND_FRAME_BYTES) {
            refuseOversizedFrame(webSocket, bytes.size.toLong(), kind = 1)
            return
        }
        queues.enqueue(bytes.utf8(), generation, webSocket)
    }

    override fun onClosing(
        webSocket: WebSocket,
        code: Int,
        reason: String,
    ) {
        if (isSuperseded()) return

        Logger.w(TAG, "⚠️ WEBSOCKET CLOSING - Code: $code, Reason: $reason")
        if (code == CLOSE_SUPERSEDED) host.onSuperseded()
        webSocket.close(1000, null)
    }

    override fun onClosed(
        webSocket: WebSocket,
        code: Int,
        reason: String,
    ) {
        if (isSuperseded()) {
            Logger.i(TAG, "Ignoring onClosed from a superseded connection")
            return
        }

        Logger.e(TAG, "❌ WEBSOCKET CLOSED - Code: $code, Reason: $reason")
        DiagLog.event(DiagCode.WS_CLOSE, DiagKey.CLOSE to code, DiagKey.BY to 0)
        if (code == CLOSE_SUPERSEDED) host.onSuperseded()
        Logger.e(TAG, "Connection was lost! Will attempt reconnect...")
        host.onConnectionLost(generation)
    }

    override fun onFailure(
        webSocket: WebSocket,
        t: Throwable,
        response: Response?,
    ) {
        if (isSuperseded()) {
            Logger.i(TAG, "Ignoring onFailure from a superseded connection")
            return
        }

        // By type only: the failure text can name the host, an address or a proxy
        Logger.e(TAG, "💥 WEBSOCKET FAILURE - Error: ${t.javaClass.simpleName}")
        DiagLog.event(DiagCode.WS_CLOSE, DiagKey.CLOSE to ABNORMAL_CLOSE, DiagKey.BY to 0)
        host.onConnectionLost(generation)
    }

    /**
     * True when [text] is over [AppConstants.WebSocket.MAX_INBOUND_FRAME_BYTES] in UTF-8. A
     * character takes at least one byte, so a text with more characters than that is over without
     * measuring; one with fewer than a third of them is under; only the ones between pay for the
     * measure.
     */
    private fun isOversizedInbound(text: String): Boolean {
        val limit = AppConstants.WebSocket.MAX_INBOUND_FRAME_BYTES
        return text.length > limit || (text.length > limit / 3 && text.utf8Size() > limit)
    }

    /**
     * Closes [socket] with [CLOSE_TOO_BIG] for a frame of [size] bytes or characters over the
     * limit, queueing nothing of it. The size only is logged, as a frame carries a message. [kind] is 0 for a text frame and 1 for a binary one.
     */
    private fun refuseOversizedFrame(socket: WebSocket, size: Long, kind: Int) {
        Logger.e(TAG, "Inbound frame over the ${AppConstants.WebSocket.MAX_INBOUND_FRAME_BYTES} byte limit ($size) - closing the socket")
        DiagLog.event(DiagCode.WS_FRAME_REFUSED, DiagKey.KIND to kind, DiagKey.REASON to 0)
        socket.close(CLOSE_TOO_BIG, "Frame too big")
    }

    companion object {
        /** The close code of a mediator that holds a newer `device_epoch` for the account. */
        private const val CLOSE_SUPERSEDED = 4001

        /** RFC 6455 1006: no close frame came; the socket failed. */
        private const val ABNORMAL_CLOSE = 1006

        /** RFC 6455 1009: the client closes a socket that sent a frame over its limit. */
        internal const val CLOSE_TOO_BIG = 1009

        /** The plaintext the onion listener answers a too cheap proof of work with. */
        private const val POW_REQUIRED = "pow_required"

        /** `ws.auth_refused` reason: the onion listener asked for a dearer proof of work. */
        private const val AUTH_POW_REQUIRED = 4
    }
}
