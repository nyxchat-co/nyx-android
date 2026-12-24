package com.nyx.nyxchat.domain.websocket.usecase

import com.nyx.nyxchat.domain.push.usecase.UnregisterPushOnMediatorUseCase
import com.nyx.nyxchat.domain.repository.WebSocketRepository
import com.nyx.nyxchat.domain.websocket.MainSocketSettler
import com.nyx.nyxchat.utils.logging.Logger
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import javax.inject.Inject

/**
 * Brings the main socket in line with [MainSocketDemand]: connected while a main-bound receive DID
 * exists, and, when the last one is gone, the push registration is taken off the mediator while the socket is
 * still up (the unregister the background delivery switch sends, without changing the choice) and the socket closed. Called wherever the set
 * of main-bound DIDs changes: a normal-mode contact or invite is made, a chat is moved onto a mailbox.
 */
class SettleMainSocketUseCase @Inject constructor(
    private val demand: MainSocketDemand,
    private val connect: ConnectWebSocketUseCase,
    private val disconnect: DisconnectWebSocketUseCase,
    private val unregisterPush: UnregisterPushOnMediatorUseCase,
    private val webSocket: WebSocketRepository,
) : MainSocketSettler {
    override suspend operator fun invoke() {
        if (demand()) {
            connect()
            return
        }
        Logger.d(TAG, "No main-bound receive DID is left - the main socket closes")
        unregisterPush()
        disconnect()
    }

    /** Connects the main socket now and waits for it, whether or not a main-bound DID exists yet: one is about to be made and advertised. */
    override suspend fun bringUp() {
        connect(force = true)
        withTimeoutOrNull(CONNECT_WAIT_MS) { webSocket.isConnected.first { it } }
    }

    override suspend fun bringUpIfUnwanted() {
        demand.hold()
        if (!demand.isWanted(countWaiting = false)) bringUp()
    }

    override suspend fun startDraining(): Boolean {
        demand.hold()
        return demand().also { if (it) connect() }
    }

    override suspend fun stopDraining() {
        demand.release()
        invoke()
    }

    private companion object {
        const val TAG = "SettleMainSocket"
        const val CONNECT_WAIT_MS = 60_000L
    }
}
