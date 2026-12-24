package com.nyx.nyxchat.data.repository

import com.nyx.nyxchat.constants.AppConstants
import com.nyx.nyxchat.data.repository.InviteRepositoryImpl.Companion.INVITE_FLOW_TAG
import com.nyx.nyxchat.data.repository.InviteRepositoryImpl.Companion.TAG
import com.nyx.nyxchat.domain.control.InviteVerificationCodec
import com.nyx.nyxchat.domain.control.KnownTags
import com.nyx.nyxchat.domain.invite.model.AcceptInvitationRequest
import com.nyx.nyxchat.domain.invite.model.AcceptInvitationResult
import com.nyx.nyxchat.domain.invite.model.InvitationRejectionReason
import com.nyx.nyxchat.domain.invite.model.PendingConnection
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.model.DidCommTypes
import com.nyx.nyxchat.domain.model.Participant
import com.nyx.nyxchat.domain.model.ParticipantRole
import com.nyx.nyxchat.domain.model.RoutedFrame
import com.nyx.nyxchat.domain.pay.MarkKind
import com.nyx.nyxchat.domain.websocket.model.AckResult
import com.nyx.nyxchat.domain.websocket.model.NackCode
import com.nyx.nyxchat.utils.Base64Url
import com.nyx.nyxchat.utils.logging.Logger
import kotlinx.coroutines.CancellationException
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

// The steps of an accept that InviteRepositoryImpl.acceptInvitationLocked runs: the refusals, the
// pack, the send and the rows it writes.

/**
 * The nonce is answered or burned, so no scan of its QR code is offered again. Best effort: the
 * accept or the deletion has committed, so a failure here must not report it as failed, and a
 * row left behind meets the pending connection's deletion and is refused when the user taps it.
 */
internal suspend fun InviteRepositoryImpl.dropAnsweredInvitations(inviteId: String) {
    try {
        pendingInvitationDao.deleteByInviteId(inviteId)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Logger.w(TAG, "Could not drop the answered invitations: ${e.javaClass.simpleName}")
    }
}

/**
 * Why [pending] must not be accepted for [request], or null when it may be. Accepting is
 * irreversible, so every check runs again here.
 */
internal fun InviteRepositoryImpl.acceptRefusal(request: AcceptInvitationRequest, pending: PendingConnection): AcceptInvitationResult.Rejected? {
    if (!pending.matchesInvitedDid(request.receiverDid)) {
        Logger.w(INVITE_FLOW_TAG, "⚠️ Refusing accept - invitation addressed to an unexpected DID")
        return AcceptInvitationResult.Rejected(InvitationRejectionReason.DID_MISMATCH)
    }
    // The record's own time, or, once an accept of this sender is recorded, the time that
    // accept has to be finished: the scanner may be live on it past the record's time.
    if (pending.isExpiredFor(request.senderDid, System.currentTimeMillis())) {
        Logger.w(INVITE_FLOW_TAG, "⚠️ Refusing accept - pending connection expired")
        return AcceptInvitationResult.Rejected(InvitationRejectionReason.EXPIRED)
    }
    if (pending.isAcceptedForAnotherSender(request.senderDid)) {
        // The first scan's accept may be live on the scanner already; activating this
        // one too would pair us with a DID the scanner no longer uses.
        Logger.w(INVITE_FLOW_TAG, "⚠️ Refusing accept - this code was already answered for another scan")
        return AcceptInvitationResult.Rejected(InvitationRejectionReason.ANOTHER_SCAN_ACCEPTED)
    }
    // A code is answered to the sender that requested it, and to no one once it is declined
    if (pending.isCode && pending.declined) return AcceptInvitationResult.Rejected(InvitationRejectionReason.CODE_DECLINED)
    if (pending.isCode && pending.requestedBy != request.senderDid) {
        return AcceptInvitationResult.Rejected(InvitationRejectionReason.CODE_ANOTHER_REQUEST)
    }
    return null
}

/** The INVITE-ACCEPT packed for the scanner. */
internal suspend fun InviteRepositoryImpl.packAccept(
    request: AcceptInvitationRequest,
    pending: PendingConnection,
    myName: String,
    shown: Boolean,
    navia: AcceptNavia,
): PackedAccept {
    val acceptMessageId = UUID.randomUUID().toString()
    val acceptMessage = JSONObject().apply {
        put("id", acceptMessageId)
        put("type", DidCommTypes.INVITE_ACCEPT)
        put("from", request.receiverDid)
        put("to", JSONArray().put(request.senderDid))
        put(
            "body",
            JSONObject().apply {
                put("nonce", request.inviteId) // Use invite ID as nonce
                put("ime", myName) // "ime" means "name" in Serbian
                // The code never left the screen it was shown on, so whoever scanned it with a camera was in front of it
                if (shown) put(InviteVerificationCodec.FIELD_SHOWN, true)
                pending.pairSecret?.let { put(InviteVerificationCodec.FIELD_PAIR, it) }
                // A word code's owner names its contacts here, as a QR code's owner does in a blob beside the code
                if (pending.isCode) {
                    val real = contactVerification.knownTags(request.receiverDid, request.inviteId)
                    put(InviteVerificationCodec.FIELD_KNOWN, Base64Url.encode(KnownTags.build(real)))
                }
            },
        )
    }

    val pack: suspend () -> com.nyx.nyxchat.domain.model.Result<RoutedFrame> = {
        navia.pack(
            message = acceptMessage.toString(),
            from = request.receiverDid,
            to = request.senderDid,
        )
    }
    val routedAccept = when (val packResult = pack()) {
        is com.nyx.nyxchat.domain.model.Result.Success -> packResult.data
        is com.nyx.nyxchat.domain.model.Result.Error -> {
            val errorType = packResult.exception.javaClass.simpleName
            Logger.e(INVITE_FLOW_TAG, "❌ Failed to pack INVITE-ACCEPT: $errorType")
            return PackedAccept.Refused(AcceptInvitationResult.Failed("Failed to pack the INVITE-ACCEPT: $errorType"))
        }
        else -> {
            Logger.e(INVITE_FLOW_TAG, "❌ Unexpected pack result")
            return PackedAccept.Refused(AcceptInvitationResult.Failed("Unexpected pack result"))
        }
    }
    return PackedAccept.Ready(routedAccept)
}

/** Sends the packed INVITE-ACCEPT and waits for the mediator; why it was not confirmed, or null when it was. */
internal suspend fun InviteRepositoryImpl.sendAcceptForConfirmation(routedAccept: RoutedFrame, request: AcceptInvitationRequest): String? = when (sendPaidAccept(routedAccept, request)) {
    AckResult.Acked -> null
    // update_required included: the accept stays recorded and goes again once the app is current
    is AckResult.Nacked -> "refused by the mediator"
    AckResult.TimedOut -> "no answer in time"
    AckResult.NotConnected -> "socket not ready"
    is AckResult.Failed -> "connection lost"
}

/** A free scanner's DID carries no mark: ours pays for it, and the frame goes once more. */
private suspend fun InviteRepositoryImpl.sendPaidAccept(routedAccept: RoutedFrame, request: AcceptInvitationRequest): AckResult {
    val sent = webSocketRepository.sendRoutedAndConfirm(routedAccept, AppConstants.WebSocket.SEND_CONFIRM_TIMEOUT_MS)
    if ((sent as? AckResult.Nacked)?.code != NackCode.PAYMENT_REQUIRED) return sent
    if (request.senderDid !in pay.fund(listOf(request.senderDid), MarkKind.IN, request.receiverDid, group = false).funded) return sent
    return webSocketRepository.sendRoutedAndConfirm(routedAccept, AppConstants.WebSocket.SEND_CONFIRM_TIMEOUT_MS)
}

/** Makes the accepted conversation visible, once; a row already ACTIVE counts. */
internal suspend fun InviteRepositoryImpl.activateAccepted(conversationId: String, shown: Boolean): Boolean = (
    if (shown) {
        // Verified by the same write that makes the row visible
        contactVerification.activateShownInvite(conversationId)
    } else {
        messageRepository.updateConversationStatusWithLock(
            conversationId = conversationId,
            expectedStatus = ConversationStatus.PENDING,
            newStatus = ConversationStatus.ACTIVE,
        )
    }
    ) ||
    messageRepository.getConversationById(conversationId)?.status == ConversationStatus.ACTIVE

internal sealed interface PackedAccept {
    class Ready(val frame: RoutedFrame) : PackedAccept

    class Refused(val failure: AcceptInvitationResult.Failed) : PackedAccept
}

/**
 * Makes an accept that is about to go out durable, before it is sent:
 *  - The sender on the pending-connection record ([PendingConnection.acceptedSenderDid]), with
 *    the time ([PendingConnection.acceptedAt]). [resumeUnconfirmedAccepts] finishes the accept
 *    from it, and it keeps the nonce from being answered for another scan of the same QR code.
 *  - A hidden PENDING DIRECT conversation with the sender, reused by a retry. The scanner goes
 *    ACTIVE the moment the INVITE-ACCEPT reaches it and may write at once. Its messages are
 *    filed in this row (routing falls back to a PENDING row) instead of being dropped for want
 *    of a conversation, and they show once the row goes ACTIVE.
 *
 * The record is written first. The two live in different stores with no shared transaction,
 * and in this order whatever stops between them leaves nothing behind: a record without its
 * row gets the row from the next attempt, which the resume makes. The other order could leave
 * a hidden row that no record points at.
 *
 * @return the conversation's id, or null when the record could not be updated; nothing is
 *   written or sent then
 */
internal suspend fun InviteRepositoryImpl.recordAcceptInFlight(
    request: AcceptInvitationRequest,
    pending: PendingConnection,
    myName: String,
    navia: AcceptNavia,
): String? {
    if (pending.acceptedSenderDid != request.senderDid) {
        val marked = pending.copy(
            acceptedSenderDid = request.senderDid,
            acceptedSenderName = request.senderName,
            acceptedAt = System.currentTimeMillis(),
        )
        val stored = navia.update(key = request.inviteId, value = serializePendingConnection(marked))
        if (stored !is com.nyx.nyxchat.domain.model.Result.Success) {
            Logger.e(INVITE_FLOW_TAG, "❌ Could not record the accept - nothing sent")
            return null
        }
    }

    return messageRepository.findPendingDirectConversations(request.senderDid)
        .firstOrNull { it.ownDid() == request.receiverDid }
        ?.id
        ?: messageRepository.createConversation(pendingAcceptConversation(request, myName, pending.pairSecret)).id.also { receiveDids.bind(request.receiverDid, it) }
}

/**
 * Records the person an accept paired us with, so they appear in Contacts. Idempotent.
 *
 * Best-effort: a contact row is a convenience, and losing it must not turn an accepted,
 * already-announced connection into a failure the user is asked to retry.
 */
internal suspend fun InviteRepositoryImpl.storeContact(conversationId: String, request: AcceptInvitationRequest) {
    try {
        contactRepository.upsertDirectContact(
            conversationId = conversationId,
            peerDid = request.senderDid,
            displayName = request.senderName,
        )
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Logger.w(INVITE_FLOW_TAG, "Could not store the new contact: ${e.javaClass.simpleName}")
    }
}

/**
 * The conversation an earlier accept of [request] already committed: DIRECT, ACTIVE, with the
 * INVITE's sender as peer and the invited pairwise DID as ours. Null when there is none.
 */
internal suspend fun InviteRepositoryImpl.committedAcceptFor(request: AcceptInvitationRequest): String? = messageRepository.findConversationByParticipantDid(request.senderDid)
    ?.takeIf {
        it.type == ConversationType.DIRECT &&
            it.status == ConversationStatus.ACTIVE &&
            it.ownDid() == request.receiverDid &&
            it.participants.firstOrNull { participant -> !participant.isCurrentUser }?.userId == request.senderDid
    }
    ?.id

/** The hidden PENDING DIRECT conversation [recordAcceptInFlight] creates for [request]. */
private fun InviteRepositoryImpl.pendingAcceptConversation(request: AcceptInvitationRequest, myName: String, pairSecret: String?): Conversation {
    val currentTime = System.currentTimeMillis()
    return Conversation(
        id = UUID.randomUUID().toString(),
        name = null,
        participants = listOf(
            Participant(
                userId = request.senderDid,
                displayName = request.senderName,
                avatarUrl = null,
                role = ParticipantRole.MEMBER,
                joinedAt = currentTime,
                isCurrentUser = false,
            ),
            Participant(
                userId = request.receiverDid,
                displayName = myName,
                avatarUrl = null,
                role = ParticipantRole.MEMBER,
                joinedAt = currentTime,
                isCurrentUser = true,
            ),
        ),
        lastMessage = null,
        unreadCount = 0,
        isPinned = false,
        createdAt = currentTime,
        updatedAt = currentTime,
        type = ConversationType.DIRECT,
        status = ConversationStatus.PENDING, // hidden until the mediator confirms the accept
        avatarUrl = null,
        pairSecret = pairSecret,
    )
}

private fun Conversation.ownDid(): String? = participants.firstOrNull { it.isCurrentUser }?.userId
