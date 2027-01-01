package com.nyx.nyxchat.data.websocket

import com.nyx.nyxchat.BuildConfig
import com.nyx.nyxchat.constants.AppConstants
import com.nyx.nyxchat.data.diag.DiagLog
import com.nyx.nyxchat.data.diag.DiagRoute
import com.nyx.nyxchat.data.navia.NaviaClosedException
import com.nyx.nyxchat.data.navia.NaviaManager
import com.nyx.nyxchat.data.websocket.WebSocketManager.Companion.INVITE_FLOW_TAG
import com.nyx.nyxchat.data.websocket.WebSocketManager.Companion.TAG
import com.nyx.nyxchat.domain.model.DidCommTypes
import com.nyx.nyxchat.domain.model.RoutedFrame
import com.nyx.nyxchat.domain.repository.MediatorDidRepository
import com.nyx.nyxchat.domain.websocket.model.AckResult
import com.nyx.nyxchat.domain.websocket.model.FrameTooLargeException
import com.nyx.nyxchat.domain.websocket.model.MediatorNackedException
import com.nyx.nyxchat.utils.logging.Logger
import com.nyx.nyxchat.utils.logging.redact
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.WebSocket
import okio.utf8Size
import org.json.JSONArray
import org.json.JSONObject
import uniffi.navia_core.DiagCode
import uniffi.navia_core.DiagKey
import java.io.IOException
import java.util.UUID

/**
 * Everything the app writes to the mediator's socket, and the wait for the mediator's answer.
 *
 * Every frame goes through [write] or [writeAll]. The mediator answers a client message with an
 * ACK whose `body.ids` contains the `id` we put inside our packed message, and a peer message's
 * forward with the id of the forward ([RoutedFrame.ackId], which Navia's pack returns);
 * [AckTracker] uses it to complete the exact waiter. A forward the mediator refuses is NACKed by
 * the same id, with a code ([com.nyx.nyxchat.domain.websocket.model.NackCode]), and the waiter ends
 * with the refusal. Which frames count as the mediator's answer is decided when they are decoded
 * ([FrameDecoder]).
 */
internal class MediatorSender(
    private val ackTracker: AckTracker,
    private val mediatorDidRepository: MediatorDidRepository,
    private val naviaManager: NaviaManager,
    private val connection: ConnectionView,
) {
    /**
     * Held for every write to the socket ([write]) and across a whole batch ([writeAll]), so a
     * batch's frames reach the socket with no other frame between them. Held only around OkHttp's send, which
     * only enqueues.
     */
    private val writeLock = Any()

    /**
     * Hands [frame] to [socket]. Every frame the app writes goes through here.
     *
     * A frame over [AppConstants.WebSocket.MAX_FRAME_BYTES] in UTF-8, the encoding OkHttp writes a
     * text frame in, is refused before the write (docs/protocols/attachments.md, "Limits"): nothing of it is written,
     * and the socket, the authenticated flag and the reconnect state are left as they are, so the
     * next frame still goes out. The mediator would close the socket on a message over its cap,
     * losing every frame OkHttp had queued behind it. The refusal is reported in one error line
     * that carries the two sizes only, as a frame names its recipient and carries a message.
     *
     * @return what [WebSocket.send] returns: false when OkHttp refuses to enqueue the frame
     * @throws FrameTooLargeException for a frame over the budget
     */
    fun write(socket: WebSocket, frame: String): Boolean {
        checkFrameBudget(frame)
        return synchronized(writeLock) { socket.send(frame) }
    }

    /** Writes [frame] to the socket that is open now, if there is one; false when nothing was written. */
    fun writeOnSocket(frame: String): Boolean = connection.currentSocket()?.let { write(it, frame) } ?: false

    /**
     * Refuses [frame] when it is over [AppConstants.WebSocket.MAX_FRAME_BYTES] in UTF-8, reported in
     * one error line with the two sizes ([write]).
     *
     * @throws FrameTooLargeException for a frame over the budget
     */
    private fun checkFrameBudget(frame: String) {
        val frameBytes = frame.utf8Size()
        val limitBytes = AppConstants.WebSocket.MAX_FRAME_BYTES.toLong()
        if (frameBytes > limitBytes) {
            val refused = FrameTooLargeException(frameBytes, limitBytes)
            Logger.e(TAG, "Not sent: ${refused.message}")
            throw refused
        }
    }

    /**
     * Writes [frames] onto [socket] in order, with no other frame between them: [writeLock] is held
     * across the whole batch. Every frame is measured against the budget first, so a batch with one
     * frame over it writes nothing. The writes stop at the first frame OkHttp refuses (the socket
     * is closing, or its buffer is full).
     *
     * @return how many of [frames], from the first, OkHttp took
     * @throws FrameTooLargeException for a frame over the budget
     */
    private fun writeAll(socket: WebSocket, frames: List<String>): Int {
        frames.forEach(::checkFrameBudget)
        synchronized(writeLock) {
            var written = 0
            for (frame in frames) {
                if (!socket.send(frame)) break
                written++
            }
            return written
        }
    }

    /**
     * Writes [frame], a peer message packed by [NaviaManager.packRouted], without waiting for the
     * mediator's answer: for the courtesy frames a message handler sends from the ordered inbound
     * path.
     *
     * Requires an authenticated connection: the mediator drops frames from a DID it has not
     * registered yet, so sending before the AUTH ACK is a silent data loss.
     *
     * @throws IllegalStateException when the socket is not authenticated or OkHttp refuses the frame
     * @throws FrameTooLargeException for a frame over the frame budget, which is not written and
     * leaves the connection as it is ([write])
     */
    fun sendRoutedUnconfirmed(frame: RoutedFrame) {
        require(frame.via == null) { "A frame of a mailbox goes only on its own link" }
        val socket = connection.currentSocket()
        if (socket == null || !connection.isAuthenticated()) {
            throw IllegalStateException("WebSocket is not connected")
        }
        // OkHttp refuses to enqueue when the socket is closing or its buffer is full. Discarding
        // that boolean is how a frame that never left the device gets recorded as SENT; throwing
        // lets the repository mark it FAILED so the outbox replays it on the next authenticated
        // connection.
        if (!write(socket, frame.frame)) throw IllegalStateException("Frame was not enqueued")
    }

    /**
     * Writes [frames], peer messages packed by
     * [NaviaManager.packRouted], onto the authenticated socket back to back, with no frame from any
     * other sender between them, and waits for the mediator's answer
     * to each of [frames], for [timeoutMs] at most.
     *
     * Every forward gets an ACK or a NACK that names its id (`docs/protocols/whistles.md`, "Transport: one socket over Tor per whistle"): the waiter
     * of each [RoutedFrame.ackId] is registered before anything is written, so an answer that lands
     * before the write returns still finds it, and the answers are awaited side by side, so a batch
     * waits for the slowest of them and not for the sum. An ACK says the mediator queued the frame,
     * a NACK that it refused it and why ([AckResult.Nacked]); a NACKed forward had no effect.
     *
     * The frames are measured against the frame budget before the first is written, so a batch with
     * one over it writes nothing. A socket that is not authenticated
     * writes nothing and answers [AckResult.NotConnected] for each frame; one that refuses a later
     * frame answers it, and those behind it, the same. A drop or redial of the socket fails the wait
     * at once ([AckResult.Failed]). Any result other than [AckResult.Acked] and [AckResult.Nacked]
     * leaves the outcome unknown, so a caller that retries must be safe to repeat.
     *
     * @return the outcome of each of [frames], in order
     * @throws FrameTooLargeException when a frame is over the budget; nothing was written
     */
    suspend fun sendRouted(frames: List<RoutedFrame>, timeoutMs: Long): List<AckResult> {
        if (frames.isEmpty()) return emptyList()
        require(frames.all { it.via == null }) { "A frame of a mailbox goes only on its own link" }
        val socket = connection.currentSocket()
        if (socket == null || !connection.isAuthenticated()) {
            Logger.w(TAG, "Cannot send a routed frame - socket not ready")
            return frames.map { AckResult.NotConnected }
        }
        val wire = frames.map { it.frame }
        wire.forEach(::checkFrameBudget)

        // Register before sending: the answer can land before the write returns.
        val waiters = frames.map { frame -> frame.ackId to ackTracker.register(frame.ackId) }
        try {
            val written = writeAll(socket, wire)
            val reached = written
            if (reached < frames.size) {
                Logger.w(TAG, "Socket took $reached of ${frames.size} routed frame(s) (closing or queue full)")
            }
            val answers = coroutineScope {
                waiters.mapIndexed { index, (ackId, waiter) ->
                    async { if (index < reached) awaitAnswer(ackId, waiter, timeoutMs) else AckResult.NotConnected }
                }.awaitAll()
            }
            answers.forEach { answer ->
                val err = when (answer) {
                    is AckResult.Acked -> return@forEach
                    is AckResult.NotConnected -> 0
                    is AckResult.TimedOut -> 1
                    is AckResult.Failed -> 2
                    is AckResult.Nacked -> NACK_ERR_BASE + answer.code.ordinal
                }
                DiagLog.event(DiagCode.SEND_FAIL, DiagKey.KIND to 0, DiagKey.ERR to err, DiagKey.ROUTE to DiagRoute.MAIN)
            }
            return answers
        } finally {
            waiters.forEach { (ackId, _) -> ackTracker.unregister(ackId) }
        }
    }

    /**
     * Writes [packedMessage] to [socket] and waits for the answer to [messageId]: the AUTH, an
     * advertise and the liveness probe, which the mediator answers by the id of their plaintext.
     *
     * @param socket the socket to write to. Passed explicitly so the AUTH handshake can use the
     * instance OkHttp handed to `onOpen` instead of racing the manager's socket field.
     * @param requireAuthenticated whether the connection must have completed its AUTH; the AUTH
     * itself is sent before that
     */
    suspend fun sendAndAwaitAck(
        socket: WebSocket?,
        messageId: String,
        packedMessage: String,
        timeoutMs: Long,
        requireAuthenticated: Boolean,
    ): AckResult {
        val ready = if (requireAuthenticated) connection.isAuthenticated() else connection.isSocketOpen()
        if (!ready) {
            Logger.w(TAG, "Cannot send ${redact(messageId)} - socket not ready")
            return AckResult.NotConnected
        }

        // Register before sending: the ACK can land before send() returns.
        val waiter = ackTracker.register(messageId)
        return try {
            val ws = socket ?: return AckResult.NotConnected
            if (!write(ws, packedMessage)) {
                Logger.w(TAG, "Socket refused message ${redact(messageId)} (closing or queue full)")
                return AckResult.NotConnected
            }
            awaitAnswer(messageId, waiter, timeoutMs)
        } catch (e: CancellationException) {
            throw e
        } catch (e: FrameTooLargeException) {
            // Reported by checkFrameBudget. Nothing was written.
            AckResult.Failed(e.message ?: "Frame over the budget")
        } catch (e: Exception) {
            Logger.e(TAG, "Failed to send message awaiting ACK: ${e.javaClass.simpleName}")
            AckResult.Failed(e.message ?: "Failed to send message")
        } finally {
            ackTracker.unregister(messageId)
        }
    }

    /**
     * Waits up to [timeoutMs] for [waiter], the waiter [ackTracker] holds for [messageId], to be
     * answered: [AckResult.Acked] for the mediator's ACK, [AckResult.Nacked] for its NACK,
     * [AckResult.TimedOut] when neither came, [AckResult.Failed] when the socket dropped first.
     */
    private suspend fun awaitAnswer(messageId: String, waiter: CompletableDeferred<Unit>, timeoutMs: Long): AckResult = try {
        val acked = withTimeoutOrNull(timeoutMs) {
            waiter.await()
            true
        }
        if (acked == true) {
            Logger.i(TAG, "✅ ACK matched for ${redact(messageId)}")
            AckResult.Acked
        } else {
            Logger.w(TAG, "⏱️ ACK timeout after ${timeoutMs}ms for ${redact(messageId)}")
            AckResult.TimedOut
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: MediatorNackedException) {
        Logger.w(TAG, "NACK matched for ${redact(messageId)}: ${e.code.wire}")
        AckResult.Nacked(e.code, e.retryAfterSeconds, e.closed)
    } catch (e: IOException) {
        AckResult.Failed(e.message ?: "Connection lost while waiting for ACK")
    }

    /**
     * Sends the ACK for [ackTarget], a delivery that arrived on the connection of [generation].
     *
     * Nothing is packed or sent once `disconnect` has ended that connection, and the ACK is packed
     * on an open Navia only ([NaviaManager.packDirectIfOpen]): an ACK that finds Navia closed is
     * dropped, and the mediator redelivers the delivery. Failures are logged by type.
     *
     * @param ackTarget the mediator's `delivery_id` when it supplied one, otherwise the inner
     * DIDComm message id. This is the value the mediator matches against its delivery map, so
     * choosing wrong means the delivery window never advances.
     */
    suspend fun sendAck(ackTarget: String, generation: Int) {
        if (connection.isRetired(generation)) {
            Logger.d(INVITE_FLOW_TAG, "ACK dropped: its connection was closed by disconnect")
            return
        }
        try {
            val myServerDid = mediatorDidRepository.getOwnMediatorDid()
            if (myServerDid == null) {
                Logger.e(INVITE_FLOW_TAG, "❌ No server DID found, cannot send ACK")
                return
            }

            val ackMessage = buildAck(UUID.randomUUID().toString(), myServerDid, listOf(ackTarget))

            // Pack the ACK message. A pack failure other than a closed Navia lands in the catch below.
            val packedAck = naviaManager.packDirectIfOpen(ackMessage, myServerDid, BuildConfig.FIXED_MEDIATOR_DID)

            // The pack suspends, and a disconnect() meanwhile ends this delivery's connection; a
            // re-login could already have opened the next socket, where the mediator does not
            // match this delivery.
            if (connection.isRetired(generation)) {
                Logger.d(INVITE_FLOW_TAG, "ACK dropped: its connection was closed by disconnect")
                return
            }

            // The gate is the raw socket, not the authenticated flag: the mediator registers our
            // DID while handling the AUTH frame, so a delivery can land in the window between that
            // and us seeing the AUTH ACK. Dropping its ACK would burn a delivery slot permanently.
            if (!connection.isSocketOpen()) {
                Logger.e(INVITE_FLOW_TAG, "❌ WebSocket not open, cannot send ACK")
                return
            }

            if (writeOnSocket(packedAck)) {
                Logger.i(INVITE_FLOW_TAG, "✅ ACK SENT for ${redact(ackTarget)}")
            } else {
                Logger.e(INVITE_FLOW_TAG, "❌ Socket refused ACK for ${redact(ackTarget)}")
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: NaviaClosedException) {
            Logger.d(INVITE_FLOW_TAG, "ACK dropped: Navia closed - the mediator redelivers")
        } catch (e: FrameTooLargeException) {
            // Reported by checkFrameBudget. The mediator redelivers the unACKed delivery.
        } catch (e: Exception) {
            // Type only: a throwable skips the Logger sanitiser, and a pack error can quote its input.
            Logger.e(INVITE_FLOW_TAG, "❌ Failed to send ACK (${e.javaClass.simpleName})")
        }
    }

    companion object {
        /** `send.fail` err: 0 to 2 are the answers that are not a NACK, and a NACK is this plus its code's ordinal. */
        private const val NACK_ERR_BASE = 3

        /**
         * Builds the plaintext of an ACK with message id [id], sent [from] our mediator-facing DID to
         * the mediator and naming [ids] in its body. `to` and `body.ids` are both JSON arrays by
         * contract. An empty [ids] is the liveness probe.
         */
        fun buildAck(id: String, from: String, ids: List<String>): String = JSONObject().apply {
            put("id", id)
            put("type", DidCommTypes.ACK)
            put("from", from)
            put("to", JSONArray().put(BuildConfig.FIXED_MEDIATOR_DID))
            put("body", JSONObject().put("ids", JSONArray(ids)))
        }.toString()
    }
}
