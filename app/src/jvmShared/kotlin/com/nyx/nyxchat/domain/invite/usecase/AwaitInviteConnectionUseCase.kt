package com.nyx.nyxchat.domain.invite.usecase

import com.nyx.nyxchat.constants.AppConstants
import com.nyx.nyxchat.domain.auth.AuthenticationStateManager
import com.nyx.nyxchat.domain.model.NetworkStatus
import com.nyx.nyxchat.domain.repository.NetworkConnectivityRepository
import com.nyx.nyxchat.domain.tor.repository.MediatorRouteRepository
import com.nyx.nyxchat.domain.websocket.usecase.ObserveWebSocketConnectionUseCase
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import javax.inject.Inject

/**
 * The wait of an invite for the mediator: scanning, typing a code and making a QR code. A link has often only just started the
 * app, so the socket is still connecting. It waits as long as a message does, and longer where the socket is dialled through Tor.
 */
class AwaitInviteConnectionUseCase @Inject constructor(
    private val observeWebSocketConnection: ObserveWebSocketConnectionUseCase,
    private val routes: MediatorRouteRepository,
    private val network: NetworkConnectivityRepository,
    private val authState: AuthenticationStateManager,
) {
    enum class Outcome {
        CONNECTED,

        /** The phone has no network. */
        NO_NETWORK,

        /** The phone has a network and Nyx did not connect over it. */
        UNREACHABLE,
    }

    /**
     * [onWaiting] is told true when a frame cannot leave at once, for the screen to say it is connecting, and false when the wait ends.
     * The app locking ends the wait with a [CancellationException], as closing the screen does: nothing is sent after either.
     */
    suspend operator fun invoke(onWaiting: (Boolean) -> Unit): Outcome {
        if (observeWebSocketConnection.canSend()) return Outcome.CONNECTED
        val timeoutMs = if (routes.privacyLevel.value.torForAll) AppConstants.Whistle.CLOSE_WAIT_FOR_LINK_MS else AppConstants.WebSocket.SEND_WAIT_FOR_AUTH_MS
        onWaiting(true)
        try {
            val connected = withTimeoutOrNull(timeoutMs) {
                combine(observeWebSocketConnection(), authState.isLocked) { up, locked -> up to locked }.first { (up, locked) -> up || locked }
            }
            if (authState.isLocked.value) throw CancellationException("The app locked")
            return when {
                connected != null -> Outcome.CONNECTED
                network.networkStatus.value == NetworkStatus.NO_CONNECTION -> Outcome.NO_NETWORK
                else -> Outcome.UNREACHABLE
            }
        } finally {
            onWaiting(false)
        }
    }
}
