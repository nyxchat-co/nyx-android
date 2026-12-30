package com.nyx.nyxchat.domain.websocket.usecase

import com.nyx.nyxchat.constants.AppConstants
import com.nyx.nyxchat.constants.ErrorMessages
import com.nyx.nyxchat.domain.model.AppError
import com.nyx.nyxchat.domain.repository.WebSocketRepository
import com.nyx.nyxchat.domain.whistle.ReceiveDidFactory
import javax.inject.Inject

/**
 * The gate for an action that cannot work without the mediator: a new contact, a group, a whistle,
 * an attachment that is not on the phone yet. It does not wait out an outage: a socket that is
 * re-authenticating gets [AppConstants.WebSocket.NETWORK_ACTION_GRACE_MS], and past it the action
 * says it needs a connection instead of hanging. The socket decides, not the system's network
 * status. With the maximum anonymity mode on the action rides a mailbox link that dials for it and the main socket
 * is down on purpose, so the gate lets it through and the dial reports an outage.
 */
class RequireConnectionUseCase
@Inject
constructor(
    private val webSocketRepository: WebSocketRepository,
    private val receiveDids: ReceiveDidFactory,
) {
    /** @return whether the socket is authenticated, or became so within the grace, or the mailbox mode needs none */
    suspend operator fun invoke(): Boolean = receiveDids.usesMailboxes() || webSocketRepository.awaitConnected(AppConstants.WebSocket.NETWORK_ACTION_GRACE_MS)

    /** The error that tells the person the action needs a connection, as the banner words it. */
    fun failure(): AppError = needsConnection()

    companion object {
        /** The banner's [AppError] for an action refused for want of a connection. */
        fun needsConnection(): AppError.ActionFailed = AppError.ActionFailed(message = "Needs a connection", messageResId = ErrorMessages.Network.NEEDS_CONNECTION)
    }
}
