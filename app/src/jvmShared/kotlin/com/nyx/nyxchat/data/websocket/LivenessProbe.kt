package com.nyx.nyxchat.data.websocket

import com.nyx.nyxchat.BuildConfig
import com.nyx.nyxchat.constants.AppConstants
import com.nyx.nyxchat.data.diag.DiagLog
import com.nyx.nyxchat.data.navia.NaviaClosedException
import com.nyx.nyxchat.data.navia.NaviaManager
import com.nyx.nyxchat.data.websocket.WebSocketManager.Companion.TAG
import com.nyx.nyxchat.domain.repository.MediatorDidRepository
import com.nyx.nyxchat.domain.websocket.model.AckResult
import com.nyx.nyxchat.utils.logging.Logger
import kotlinx.coroutines.CancellationException
import okhttp3.WebSocket
import uniffi.navia_core.DiagCode
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong

/**
 * Asks the mediator whether a socket is still served, and has it redialled when it is not.
 *
 * The probe is an ACK frame with no ids, from our mediator-facing DID to the mediator. The
 * mediator ACKs every authcrypted client frame it decodes and handles without error, and it
 * handles an empty ACK as a no-op that cannot fail. Its answer is a direct frame from
 * [BuildConfig.FIXED_MEDIATOR_DID] that completes the probe's waiter and is never ACKed back
 * ([FrameDecoder]).
 *
 * @param isWanted whether a connection is wanted at all
 * @param redial cancels the socket of the given generation and dials a new one at once
 */
internal class LivenessProbe(
    private val mediatorDidRepository: MediatorDidRepository,
    private val naviaManager: NaviaManager,
    private val sender: MediatorSender,
    private val isWanted: () -> Boolean,
    private val redial: (generation: Int) -> Unit,
) {
    /**
     * Sends the probe on [socket], the authenticated socket of [generation].
     *
     * - No ACK within [AppConstants.WebSocket.LIVENESS_PROBE_TIMEOUT_MS], and no frame at all
     *   received on [socket] since the probe was sent: the socket is cancelled and redialled,
     *   unless the connection was replaced or dropped meanwhile.
     * - No ACK in time, but [socket] received a frame after the probe was sent: the socket is
     *   kept. The mediator is still serving it. Its ACK is decoded on the control stage, apart
     *   from those frames, but can still be waiting on an unpack Navia runs for them, or the
     *   mediator dropped it from its full reply channel. A redial would fail the sends in flight
     *   and strand the ACKs of the frames decoded from this socket on the next one, where the
     *   mediator does not match them.
     * - Anything that stops the probe before it is sent (see [packEmptyAck]), and any failure
     *   there, proves nothing about the socket: it is logged and the check skipped, with no redial.
     * - A socket that drops while the probe waits is already handled by its own callbacks, which
     *   fail the waiter; nothing more is done here.
     *
     * @param framesReceived [socket]'s own count of received frames, captured with [socket] and
     * [generation]
     */
    suspend fun run(socket: WebSocket?, generation: Int, framesReceived: AtomicLong) {
        val probeId = UUID.randomUUID().toString()
        val packedProbe = try {
            packEmptyAck(probeId) ?: return
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // This runs on a scope with no exception handler, so an escaping exception would end
            // the process. The DID read can throw when its encrypted preference cannot be
            // decrypted. Type only: a throwable skips the Logger sanitiser.
            Logger.w(TAG, "Liveness probe failed (${e.javaClass.simpleName}) - check skipped")
            return
        }

        // Read after the pack and right before the send, which nothing in between suspends, so
        // a frame that arrived before the probe went out never counts as an answer to it.
        val framesBeforeProbe = framesReceived.get()
        val result = sender.sendAndAwaitAck(
            socket = socket,
            messageId = probeId,
            packedMessage = packedProbe,
            timeoutMs = AppConstants.WebSocket.LIVENESS_PROBE_TIMEOUT_MS,
            requireAuthenticated = true,
        )
        when (result) {
            is AckResult.TimedOut ->
                if (framesReceived.get() != framesBeforeProbe) {
                    Logger.i(TAG, "Liveness probe ACK not decoded in time, but the socket received frames after it - socket kept")
                } else {
                    DiagLog.event(DiagCode.WS_PING_TIMEOUT)
                    redial(generation)
                }
            // A NACK is an answer too, though the mediator ACKs an empty ACK
            is AckResult.Acked, is AckResult.Nacked -> Logger.d(TAG, "Liveness probe answered - socket kept")
            is AckResult.NotConnected, is AckResult.Failed ->
                Logger.d(TAG, "Liveness probe ended with the connection already down")
        }
    }

    /**
     * Packs an ACK with no ids and message id [id], from our mediator-facing DID to the mediator.
     *
     * @return the packed frame, or null when there is none to send: no mediator-facing DID, no
     * connection wanted any more, or Navia closed. A pack that fails otherwise throws, and the
     * caller sends nothing.
     */
    private suspend fun packEmptyAck(id: String): String? {
        val did = mediatorDidRepository.getOwnMediatorDid()
        if (did == null) {
            Logger.w(TAG, "Liveness probe skipped: no mediator-facing DID")
            return null
        }

        // This never opens Navia. The lazy NaviaManager.packDirect would open a closed Navia on
        // demand, deriving the store key from the Keystore with no user input, and the app lock
        // closes Navia on its way to the login screen. packDirectIfOpen fails on a closed Navia
        // instead. AuthenticationStateManager disconnects the socket before it closes Navia, and
        // disconnect() cancels a probe and sets the flag checked below, so a probe normally stands
        // down before Navia closes; one that still meets a closed Navia is skipped.
        if (!isWanted()) {
            Logger.d(TAG, "Liveness probe skipped: no connection wanted")
            return null
        }

        return try {
            naviaManager.packDirectIfOpen(MediatorSender.buildAck(id, did, emptyList()), did, BuildConfig.FIXED_MEDIATOR_DID)
        } catch (e: NaviaClosedException) {
            Logger.d(TAG, "Liveness probe skipped: Navia is closed")
            null
        }
    }
}
