package com.nyx.nyxchat.domain.whistle.repository

import com.nyx.nyxchat.domain.model.Result
import com.nyx.nyxchat.domain.whistle.model.LinkedWhistle
import com.nyx.nyxchat.domain.whistle.model.WhistleCloseReason
import com.nyx.nyxchat.domain.whistle.model.WhistleInboundResult
import com.nyx.nyxchat.domain.whistle.model.WhistleOpenResend
import kotlinx.coroutines.flow.Flow

/**
 * Source side of the whistle handshake (`docs/protocols/whistles.md`, "Handshake messages").
 *
 * Opening a whistle mints a fresh whistle account, records the nonce as pending and creates a
 * `WHISTLE`/`PENDING` conversation; `whistle-open` is sent from the whistle's own link over Tor
 * once it is up. The accept
 * and close messages are handled by the incoming whistle handler, which rebinds the organisation
 * participant to the per-thread DID and moves the conversation to `ACTIVE` / `CLOSED`.
 */
interface WhistleRepository {
    /**
     * Opens a whistle to the organisation with directory id [orgId].
     *
     * @param expectedDid the opener DID of the entry the user read and decided to trust; the
     *   fresh `GET /orgs/{id}` fetched right before opening must carry the same DID
     *   (`docs/protocols/whistles.md`, "Signed directory"), otherwise the open is aborted
     * @param firstMessage the source's first message, carried in `whistle-open` `body.text`
     * @return the id of the new `WHISTLE` conversation
     */
    suspend fun openWhistle(
        orgId: String,
        expectedDid: String,
        firstMessage: String,
    ): Result<String>

    /** Sends `whistle-close` for [conversationId] and marks the conversation `CLOSED`. */
    suspend fun closeWhistle(conversationId: String, reason: WhistleCloseReason): Result<Unit>

    /**
     * Asks the organisation of [conversationId] to erase its thread (`navia-whistle/1.0/erase`),
     * synchronously: success means the mediator took the request, an error means it did not and
     * nothing was queued for later. The conversation itself is left as it is.
     */
    suspend fun eraseAtOrganisation(conversationId: String): Result<Unit>

    /**
     * Handles an unpacked `navia-whistle/1.0/accept` message JSON (`id`/`type`/`from`/`to`/`body`).
     * The caller passes only frames whose sender Navia authenticated.
     *
     * @return [WhistleInboundResult.Applied], with the whistle's mute flag, when the accept bound the
     *   thread and activated the whistle; [WhistleInboundResult.Unchanged] when it was dropped, or
     *   was a redelivery for a whistle that is already active.
     */
    suspend fun handleWhistleAccept(messageJson: String): WhistleInboundResult

    /**
     * Handles an unpacked `navia-whistle/1.0/close` message JSON sent by the organisation.
     * The caller passes only frames whose sender Navia authenticated.
     *
     * @return [WhistleInboundResult.Applied], with the whistle's mute flag, when the close ended an
     *   active thread; [WhistleInboundResult.Unchanged] for an unknown or already closed thread, and
     *   for a frame it could not read.
     */
    suspend fun handleWhistleClose(messageJson: String): WhistleInboundResult

    /**
     * Handles an unpacked `navia-whistle/2.0/busy` message JSON: the organisation had no thread DID
     * free for the open (`docs/protocols/whistles.md`, "Handshake messages"). The open stays pending and is sent again once
     * its `retry_after_s` has passed. The caller passes only frames whose sender Navia authenticated.
     * Reports [WhistleInboundResult.Unchanged] always: a `busy` is no message to notify about.
     */
    suspend fun handleWhistleBusy(messageJson: String): WhistleInboundResult

    /**
     * Handles an unpacked `navia-whistle/2.0/thread-rebind` message JSON: the organisation moves a
     * thread to a new thread DID (`docs/protocols/whistles.md`, "Handshake messages"). Applied only for a message that came
     * inside the ratchet from the DID the whistle's organisation participant carries, to the whistle
     * DID, and names a new DID the device does not already route on and a bundle that decodes. Then
     * the ratchet pair moves to the new DID, the organisation's messages are filed under it, and the
     * organisation participant is pointed at it, last, so a redelivery after a failure finishes the
     * job and one after success finds nothing to do. The caller passes only frames whose sender
     * Navia authenticated.
     *
     * Reports [WhistleInboundResult.Unchanged] always: a rebind is no message to notify about. A
     * store failure is thrown, so the journal keeps the frame pending and runs it again.
     */
    suspend fun handleWhistleRebind(messageJson: String): WhistleInboundResult

    /**
     * The whistles whose link may be wanted: those not closed, and a closed one whose accept is still
     * awaited, to tell the organisation. Pending records past their TTL are swept on the way.
     *
     * The links read this on each return to the foreground. A whistle DID the mediator cannot route
     * stops receiving without a trace on either side, so a whistle with a link that never comes up
     * is the one failure here that the chat has to say out loud
     * ([com.nyx.nyxchat.domain.whistle.model.WhistleLinkState]).
     */
    suspend fun linkedWhistles(): List<LinkedWhistle>

    /**
     * The whistle [whistleDid]'s link is authenticated: sends what the whistle owes. Its open, when
     * the mediator has not confirmed it or a `busy` answer's wait is over, and, for an accepted
     * whistle, the queue of its messages. Never throws except to propagate cancellation.
     */
    suspend fun onLinkUp(whistleDid: String)

    /**
     * The time (epoch ms) the open of the pending whistle [conversationId] may be sent again after
     * the organisation answered `busy`, or null when it is not waiting on one. Emits again when it changes.
     */
    fun busyRetryAt(conversationId: String): Flow<Long?>

    /**
     * Whether the open of the pending whistle [conversationId] is still unconfirmed, given up or
     * not. The messages queued in such a whistle are not sent by the outbox sweep: the link's own
     * pass ([onLinkUp]) and the source's request ([resendOpen]) are the only senders of that open.
     */
    suspend fun isOpenUnconfirmed(conversationId: String): Boolean

    /**
     * Sends the open of [conversationId] again, on the source's request, when it was given up. A
     * request within [com.nyx.nyxchat.constants.AppConstants.Whistle.OPEN_MIN_GAP_MS] of the last
     * send is [WhistleOpenResend.NOT_SENT]. It starts a new round of attempts and moves the
     * whistle's `FAILED` messages back to `SENDING`, queued for the accept as they were; the open
     * itself leaves when the whistle's link is up.
     */
    suspend fun resendOpen(conversationId: String): WhistleOpenResend
}
