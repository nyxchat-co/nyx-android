package com.nyx.nyxchat.domain.websocket.usecase

import com.nyx.nyxchat.domain.message.DeliveredReceiptQueue
import com.nyx.nyxchat.domain.model.AppError
import com.nyx.nyxchat.domain.model.Result
import com.nyx.nyxchat.domain.repository.WebSocketRepository
import com.nyx.nyxchat.utils.logging.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import javax.inject.Inject

/**
 * Use case for disconnecting from WebSocket server
 *
 * The session close takes the socket down with [invoke] and then, before it closes Navia, lets the
 * message whose handlers were running at the disconnect finish ([awaitInboundIdle]).
 *
 * The `delivered` receipts still owed go out first ([DeliveredReceiptQueue.flushNow]), while the
 * socket is up: a receipt is held a few seconds, and an intentional disconnect must not drop what
 * the app could still send. The wait is bounded, and a failure of it never stands in the way of the
 * disconnect. At an app lock the queue is already empty (the lock's cleanups drop what it holds), so
 * nothing is sent behind the lock.
 */
class DisconnectWebSocketUseCase
@Inject
constructor(
    private val webSocketRepository: WebSocketRepository,
    private val receipts: DeliveredReceiptQueue,
) {
    companion object {
        private const val TAG = "DisconnectWebSocketUseCase"

        /** The longest the owed receipts may hold the disconnect up. */
        const val RECEIPT_FLUSH_WAIT_MS = 3_000L
    }

    suspend operator fun invoke(): Result<Unit> = try {
        Logger.d(TAG, "Disconnecting from WebSocket")
        flushReceipts()
        webSocketRepository.disconnect()
        Result.Success(Unit)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        // The type only: a throwable passed to Logger skips its sanitiser.
        Logger.e(TAG, "Failed to disconnect from WebSocket: ${e.javaClass.simpleName}")
        Result.Error(AppError.GeneralError("Failed to disconnect: ${e.message}"))
    }

    /** Sends the receipts owed, for at most [RECEIPT_FLUSH_WAIT_MS]; only the caller's cancellation propagates. */
    private suspend fun flushReceipts() {
        try {
            withTimeoutOrNull(RECEIPT_FLUSH_WAIT_MS) { receipts.flushNow() }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // The type only: a throwable passed to Logger skips its sanitiser.
            Logger.d(TAG, "Delivered receipts not flushed: ${e.javaClass.simpleName}")
        }
    }

    /**
     * Suspends until the inbound message in the handlers, if any, has been through all of them
     * ([WebSocketRepository.awaitInboundIdle]). After [invoke], no later message of that
     * connection reaches a handler. Sets no bound; the caller does.
     */
    suspend fun awaitInboundIdle() {
        webSocketRepository.awaitInboundIdle()
    }
}
