package com.nyx.nyxchat.data.websocket

import com.nyx.nyxchat.constants.AppConstants
import com.nyx.nyxchat.data.websocket.WebSocketManager.Companion.TAG
import com.nyx.nyxchat.domain.model.JsonText
import com.nyx.nyxchat.utils.logging.Logger
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.onClosed
import okhttp3.WebSocket
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * The queues between OkHttp's reader thread and the inbound stages, and the budget that bounds them.
 *
 * What the pipeline holds, from a frame's receipt on the reader thread until the dispatch stage is
 * done with it, or the stage that drops it is, is counted in frames and characters. Both are bounded
 * ([AppConstants.WebSocket.MAX_INBOUND_QUEUED_FRAMES], [AppConstants.WebSocket.MAX_INBOUND_QUEUED_CHARS]),
 * so a burst cannot grow the queues without limit. Nothing blocks on them: a frame over the budget
 * is dropped and the socket closed.
 *
 * @param onDelivery runs on the reader thread with the connection of every main-lane frame that arrives
 */
internal class InboundQueues(private val onDelivery: (generation: Int) -> Unit) {
    private val queuedFrames = AtomicInteger(0)
    private val queuedChars = AtomicLong(0L)
    private val dropped = AtomicInteger(0)

    /**
     * Raw frames of the main lane in socket order. OkHttp's reader thread for the live socket is
     * the only producer, save the control stage handing back a frame it finds is a queued delivery.
     */
    val mainFrames = Channel<InboundFrame>(Channel.UNLIMITED)

    /**
     * Raw frames of the control lane in socket order ([MediatorEnvelope.Lane.CONTROL]): the
     * mediator's direct frames. OkHttp's reader thread for the live socket is the only producer.
     */
    val controlFrames = Channel<InboundFrame>(Channel.UNLIMITED)

    /**
     * Raw frames of the call lane (`docs/protocols/calls.md`, "On the device"): queued deliveries whose top-level `lane` is
     * `"call"`, which the mediator alone sets. Routed here on the reader thread, so a call frame
     * never waits behind a main-lane backlog.
     */
    val callFrames = Channel<InboundFrame>(Channel.UNLIMITED)

    /** Unpacked messages in socket order, waiting for de-duplication and the handlers. */
    val decoded = Channel<DecodedMessage>(Channel.UNLIMITED)

    /**
     * Queues one inbound frame for its lane ([MediatorEnvelope.lane]), tagged with the [generation]
     * of the connection that received it: the mediator's direct frames for the control stage,
     * everything else for the ordered main lane.
     *
     * Called on OkHttp's reader thread, which also services ping/pong and close frames, so this
     * returns immediately: the lane is one pass over the text, `trySend` completes at once, and
     * the budget ([admit]) is two atomic counters. A frame the classifier fails on goes to the
     * main lane.
     *
     * A frame the pipeline has no room for is dropped, unACKed, and [socket] closed with
     * [WebSocketManager.CLOSE_OVERLOADED]: the mediator redelivers it after the reconnect, and
     * nothing here grows with what the mediator sends. [socket] is null for the tests that feed
     * frames without one.
     */
    fun enqueue(frame: String, generation: Int, socket: WebSocket?) {
        if (!admit(frame.length)) {
            Logger.e(TAG, "Inbound pipeline full - frame dropped for redelivery, closing the socket")
            socket?.close(WebSocketManager.CLOSE_OVERLOADED, "Inbound queue full")
            return
        }
        val lane = try {
            MediatorEnvelope.lane(frame)
        } catch (e: Exception) {
            MediatorEnvelope.Lane.MAIN
        }
        val queue = when {
            lane == MediatorEnvelope.Lane.CONTROL -> controlFrames
            isCallLane(frame) -> callFrames
            else -> mainFrames
        }
        if (queue === mainFrames) onDelivery(generation)
        val entry = InboundFrame(frame, generation).also { it.charged = true }
        queue.trySend(entry).onClosed {
            Logger.e(TAG, "Inbound queue closed - frame dropped")
            release(entry.text.length)
        }
    }

    /**
     * Queues the end of the connection of [generation] on the control lane, behind the frames it
     * already received there: the control stage fails that connection's waiting requests
     * ([com.nyx.nyxchat.data.websocket.control.ControlCorrelator.onConnectionEnded]) only once
     * those frames are decoded. The mediator ACKs the `last` `account-close` page and then ends the
     * socket, and over the onion route the end lands on the reader thread right behind the ACK.
     * False when the lane is closed and nothing was queued.
     */
    fun endConnection(generation: Int): Boolean = controlFrames.trySend(InboundFrame("", generation, endsConnection = true)).isSuccess

    /** True for a frame whose top-level `lane` is `"call"`; the text is parsed only when it names a lane at all. */
    private fun isCallLane(frame: String): Boolean = frame.contains("\"lane\"") && JsonText.objectOf(frame)?.optString("lane") == "call"

    /**
     * Takes a queued delivery that a whistle or mailbox link read from its own socket into the main lane (a mailbox link's call-lane frame goes to the call lane),
     * under the same budget as a frame of the main socket. A false return means the pipeline has no
     * room: the link drops the frame and closes its socket, and the mediator redelivers.
     */
    fun offer(frame: String, origin: InboundOrigin): Boolean {
        if (!admit(frame.length)) {
            Logger.e(TAG, "Inbound pipeline full - a whistle link frame dropped for redelivery")
            return false
        }
        val entry = InboundFrame(frame, generation = 0, origin = origin).also { it.charged = true }
        val queue = if (origin.isMailbox && isCallLane(frame)) callFrames else mainFrames
        return queue.trySend(entry).isSuccess.also { sent ->
            if (!sent) release(entry.text.length)
        }
    }

    /**
     * Takes a share of the inbound budget for a frame of [chars] characters, or refuses it when the
     * pipeline already holds [AppConstants.WebSocket.MAX_INBOUND_QUEUED_FRAMES] frames or
     * [AppConstants.WebSocket.MAX_INBOUND_QUEUED_CHARS] characters. [release] gives it back.
     * Safe for the reader thread: two atomic updates, rolled back when a limit is passed.
     */
    private fun admit(chars: Int): Boolean {
        val frames = queuedFrames.incrementAndGet()
        val total = queuedChars.addAndGet(chars.toLong())
        if (frames > AppConstants.WebSocket.MAX_INBOUND_QUEUED_FRAMES || total > AppConstants.WebSocket.MAX_INBOUND_QUEUED_CHARS) {
            queuedFrames.decrementAndGet()
            queuedChars.addAndGet(-chars.toLong())
            dropped.incrementAndGet()
            return false
        }
        return true
    }

    /** Gives back the share [admit] took for a frame of [chars] characters. */
    fun release(chars: Int) {
        queuedFrames.decrementAndGet()
        queuedChars.addAndGet(-chars.toLong())
    }

    /** What the pipeline holds now: frames, and their characters. For the tests. */
    fun queued(): Pair<Int, Long> = queuedFrames.get() to queuedChars.get()

    /** How many frames [admit] has refused for the budget. For the tests. */
    fun droppedCount(): Int = dropped.get()
}
