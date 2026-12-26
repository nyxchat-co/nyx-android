package com.nyx.nyxchat.data.repository

import com.nyx.nyxchat.constants.AppConstants
import com.nyx.nyxchat.data.websocket.WebSocketManager
import com.nyx.nyxchat.data.whistle.MailboxLinks
import com.nyx.nyxchat.domain.model.RoutedFrame
import com.nyx.nyxchat.domain.repository.WebSocketRepository
import com.nyx.nyxchat.domain.version.model.SoftUpdate
import com.nyx.nyxchat.domain.websocket.model.AckResult
import com.nyx.nyxchat.domain.websocket.model.UpdateRequired
import com.nyx.nyxchat.domain.websocket.model.requireAcked
import com.nyx.nyxchat.utils.logging.Logger
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Delegates the [WebSocketRepository] contract to [WebSocketManager].
 *
 * Callers pack each DIDComm message themselves, from the DID that owns its conversation; this
 * class moves the already-packed frames.
 */
@Singleton
class WebSocketRepositoryImpl
@Inject
constructor(
    private val webSocketManager: WebSocketManager,
    private val mailboxLinks: dagger.Lazy<MailboxLinks>,
) : WebSocketRepository {
    companion object {
        private const val TAG = "WebSocketRepository"
    }

    override val isConnected: StateFlow<Boolean> = webSocketManager.isConnected

    override val isDialling: StateFlow<Boolean> = webSocketManager.isDialling

    override suspend fun hasMailboxRoute(did: String?): Boolean = if (did != null) mailboxLinks.get().owns(did) else mailboxLinks.get().hasAny()

    /**
     * Waits on [isConnected] itself, so it wakes on the same emission that ends the AUTH
     * handshake and polls nothing. `withTimeoutOrNull` turns only its own timeout into `false`;
     * a cancellation of the caller propagates.
     */
    override suspend fun awaitConnected(timeoutMs: Long): Boolean {
        if (isConnected.value) return true

        Logger.d(TAG, "Socket not authenticated yet - waiting up to ${timeoutMs}ms before sending")
        val connected = withTimeoutOrNull(timeoutMs) { isConnected.first { it } } ?: false
        if (!connected) {
            Logger.w(TAG, "Socket still not authenticated after ${timeoutMs}ms")
        }
        return connected
    }

    override fun hasReceivedAllBefore(moment: Long): Boolean = webSocketManager.hasReceivedAllBefore(moment)

    override fun queueQuietMs(): Long = webSocketManager.queueQuietMs()

    override suspend fun connect() {
        Logger.d(TAG, "Connecting to WebSocket")
        webSocketManager.connect()
    }

    override suspend fun disconnect() {
        Logger.d(TAG, "Disconnecting from WebSocket")
        webSocketManager.disconnect()
    }

    override suspend fun awaitInboundIdle() {
        webSocketManager.awaitInboundIdle()
    }

    override val updateRequired: StateFlow<UpdateRequired?> = webSocketManager.updateRequired

    override val softUpdate: StateFlow<SoftUpdate?> = webSocketManager.softUpdate

    override val clockFault: StateFlow<Boolean> = webSocketManager.clockFault

    override fun claimUpdateRequiredProbe(): Boolean = webSocketManager.claimUpdateRequiredProbe()

    override suspend fun sendRouted(frame: RoutedFrame) {
        sendFrames(listOf(frame), AppConstants.WebSocket.SEND_CONFIRM_TIMEOUT_MS).single().requireAcked()
    }

    override suspend fun sendRoutedUnconfirmed(frame: RoutedFrame) {
        if (frame.via != null) {
            mailboxLinks.get().sendVia(frame.via, frame)
        } else {
            webSocketManager.sendRoutedUnconfirmed(frame)
        }
    }

    override suspend fun sendRoutedAndConfirm(frame: RoutedFrame, timeoutMs: Long): AckResult = sendFrames(listOf(frame), timeoutMs).single()

    /** A frame packed from a mailbox DID goes on that mailbox's own link; the main socket never sees it. */
    private suspend fun sendFrames(frames: List<RoutedFrame>, timeoutMs: Long): List<AckResult> {
        if (frames.none { it.via != null }) return webSocketManager.sendRouted(frames, timeoutMs)
        return frames.map { frame ->
            if (frame.via != null) mailboxLinks.get().sendVia(frame.via, frame, timeoutMs) else webSocketManager.sendRouted(listOf(frame), timeoutMs).single()
        }
    }

    override fun addMessageHandler(id: String, handler: suspend (String) -> Unit) {
        webSocketManager.addMessageHandler(id, handler)
    }

    override fun removeMessageHandler(id: String) {
        webSocketManager.removeMessageHandler(id)
    }

    override suspend fun replayInbox() {
        webSocketManager.replayInbox()
    }
}
