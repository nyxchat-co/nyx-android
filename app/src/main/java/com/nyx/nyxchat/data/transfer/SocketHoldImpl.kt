package com.nyx.nyxchat.data.transfer

import com.nyx.nyxchat.data.websocket.WebSocketManager
import com.nyx.nyxchat.domain.message.DeliveredReceiptQueue
import com.nyx.nyxchat.domain.transfer.SocketHold
import com.nyx.nyxchat.utils.logging.Logger
import kotlinx.coroutines.withTimeoutOrNull
import javax.inject.Inject
import kotlin.coroutines.cancellation.CancellationException

class SocketHoldImpl @Inject constructor(
    private val webSocketManager: WebSocketManager,
    private val receipts: DeliveredReceiptQueue,
) : SocketHold {
    override suspend fun holdDown() {
        // The hold first, so nothing dials between the flag and the disconnect.
        webSocketManager.setHeldDown(true)
        try {
            flushReceipts()
            webSocketManager.disconnect()
            withTimeoutOrNull(INBOUND_IDLE_WAIT_MILLIS) { webSocketManager.awaitInboundIdle() }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.w(TAG, "Socket hold incomplete: ${e.javaClass.simpleName}")
        }
    }

    /** The receipts still owed go out before the socket does: a disconnect on purpose drops none. A failure of it never keeps the socket up. */
    private suspend fun flushReceipts() {
        try {
            withTimeoutOrNull(INBOUND_IDLE_WAIT_MILLIS) { receipts.flushNow() }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.w(TAG, "Delivered receipts not flushed: ${e.javaClass.simpleName}")
        }
    }

    override fun release(reconnect: Boolean) {
        webSocketManager.setHeldDown(false)
        if (reconnect) webSocketManager.connect()
    }

    private companion object {
        const val TAG = "SocketHold"
        const val INBOUND_IDLE_WAIT_MILLIS = 5_000L
    }
}
