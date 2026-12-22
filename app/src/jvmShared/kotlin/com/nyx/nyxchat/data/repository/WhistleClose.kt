package com.nyx.nyxchat.data.repository

import com.nyx.nyxchat.constants.AppConstants
import com.nyx.nyxchat.data.local.database.mapper.ConversationMapper
import com.nyx.nyxchat.data.navia.NaviaClosedException
import com.nyx.nyxchat.data.repository.WhistleRepositoryImpl.Companion.FIELD_BODY
import com.nyx.nyxchat.data.repository.WhistleRepositoryImpl.Companion.FIELD_FROM
import com.nyx.nyxchat.data.repository.WhistleRepositoryImpl.Companion.FIELD_ID
import com.nyx.nyxchat.data.repository.WhistleRepositoryImpl.Companion.FIELD_NOTE
import com.nyx.nyxchat.data.repository.WhistleRepositoryImpl.Companion.FIELD_ORG_ID
import com.nyx.nyxchat.data.repository.WhistleRepositoryImpl.Companion.FIELD_REASON
import com.nyx.nyxchat.data.repository.WhistleRepositoryImpl.Companion.FIELD_THREAD_DID
import com.nyx.nyxchat.data.repository.WhistleRepositoryImpl.Companion.FIELD_TO
import com.nyx.nyxchat.data.repository.WhistleRepositoryImpl.Companion.FIELD_TYPE
import com.nyx.nyxchat.data.repository.WhistleRepositoryImpl.Companion.LINK_POLL_MS
import com.nyx.nyxchat.data.repository.WhistleRepositoryImpl.Companion.TAG
import com.nyx.nyxchat.domain.model.AppError
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.model.DidCommTypes
import com.nyx.nyxchat.domain.model.InboundChannel
import com.nyx.nyxchat.domain.model.InboundReceivedAt
import com.nyx.nyxchat.domain.model.MessageId
import com.nyx.nyxchat.domain.model.MessageStatus
import com.nyx.nyxchat.domain.model.Result
import com.nyx.nyxchat.domain.websocket.model.AckResult
import com.nyx.nyxchat.domain.whistle.model.WhistleCloseReason
import com.nyx.nyxchat.domain.whistle.model.WhistleInboundResult
import com.nyx.nyxchat.utils.logging.Logger
import com.nyx.nyxchat.utils.optStringOrNull
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.util.UUID

// How WhistleRepositoryImpl closes a whistle from our side and handles a close from the
// organisation.

/**
 * Handles `navia-whistle/1.0/close` from the organisation (`docs/protocols/whistles.md`, "Handshake messages").
 *
 * Two senders can close a whistle. The thread DID, which the conversation already carries as
 * its organisation participant, closes an accepted thread, and no nonce is involved. The
 * opener DID closes a whistle whose thread DID the source never learned, or whose thread is
 * already gone ([handleCloseFromOpener]). A close for an unknown or already closed thread is
 * ignored. A thread it closes retires its whistle's link.
 */
internal suspend fun WhistleRepositoryImpl.applyClose(messageJson: String): WhistleInboundResult {
    try {
        pendingStore.sweepExpired()

        val message = JSONObject(messageJson)
        val threadDid = message.optStringOrNull(FIELD_FROM) ?: return WhistleInboundResult.Unchanged
        // The note is stored under this id; one outside the whistles protocol counts as missing, as in the accept.
        val closeId = message.optStringOrNull(FIELD_ID)?.takeIf(MessageId::isValid) ?: return WhistleInboundResult.Unchanged
        val body = message.optJSONObject(FIELD_BODY)

        // Resolved through the same rule that routes ordinary messages: a whistle that is
        // still PENDING carries the organisation's *public opener DID*, which every whistle to
        // that organisation shares. Matching on it would let one close - from the opener DID,
        // or from anyone who read the public directory - shut whichever pending whistle
        // happened to match first. Only a per-thread DID, established by an accept, can close
        // a thread.
        val conversation = findThreadConversation(threadDid)
        // A thread DID closes its thread inside the ratchet only: a bare close names no session
        // peer, and `close` is bare for the opener DID alone
        if (conversation != null && conversation.status != ConversationStatus.CLOSED && InboundChannel.isBare(message)) {
            Logger.w(TAG, "Whistle close refused: a thread DID sent it without the ratchet")
            return WhistleInboundResult.Unchanged
        }
        // A CLOSED row can still list the opener DID (an earlier whistle to the same
        // organisation closed while PENDING), so it does not settle a close from that DID.
        if (conversation == null || conversation.status == ConversationStatus.CLOSED) {
            return handleCloseFromOpener(message, body, closeId)
        }

        // The note goes in before the status turns CLOSED: a close that dies between the two
        // is then run again from the journal, finds the thread still open, and finishes. In the
        // other order the replay would meet a CLOSED thread and the note would be lost.
        val note = body?.optStringOrNull(FIELD_NOTE)?.takeIf { it.isNotBlank() }
        if (note != null && messageDao.findBySenderAndWireId(threadDid, closeId) == null) {
            storeMessage(
                messageId = UUID.randomUUID().toString(),
                wireId = closeId,
                conversationId = conversation.id,
                senderDid = threadDid,
                content = note,
                status = MessageStatus.DELIVERED,
                timestamp = InboundReceivedAt.timestampOf(message, System.currentTimeMillis()),
            )
        }

        conversationDao.updateStatus(conversation.id, ConversationStatus.CLOSED.name)
        // Nothing more arrives on the whistle DID: its link ends once the close's ACK is written
        conversation.participants.firstOrNull { it.isCurrentUser }?.userId?.let(whistleWire::retire)

        Logger.i(TAG, "Whistle closed by the organisation")
        return WhistleInboundResult.Applied(isMuted = conversation.isMuted, isHidden = conversation.isHidden)
    } catch (e: CancellationException) {
        throw e
    } catch (e: JSONException) {
        // The same bytes read the same way on every run, so a retry cannot help.
        Logger.d(TAG, "Whistle close with unreadable JSON ignored")
        return WhistleInboundResult.Unchanged
    } catch (e: Exception) {
        // Rethrown: the inbound journal keeps the frame PENDING and sends no ACK.
        Logger.e(TAG, "Exception while handling a whistle close: ${e.javaClass.simpleName}")
        throw e
    }
}

/**
 * A close sent from the organisation's opener DID: `from` is the opener DID, `to[0]` is this
 * whistle's DID, and the body names `org_id` and `thread_did` (and may carry `reason`/`note`).
 *
 * It reaches a whistle that is PENDING (the gateway closed the thread before its accept got
 * through, or answers a repeated open for a thread it already closed) or ACTIVE (the gateway
 * can no longer pack from the thread DID). The sender has to be the opener DID recorded for
 * this whistle: for a PENDING one that is the organisation participant, which still carries
 * it; for an ACTIVE one the participant has been rebound to the thread DID, so the sender is
 * matched against the directory's DID for the whistle's organisation, and `thread_did` has to
 * be the thread the conversation is bound to. A close from anyone else is dropped.
 */
private suspend fun WhistleRepositoryImpl.handleCloseFromOpener(message: JSONObject, body: JSONObject?, closeId: String): WhistleInboundResult {
    val openerDid = message.optStringOrNull(FIELD_FROM) ?: return dropClose("no sender")
    val whistleDid = message.optJSONArray(FIELD_TO)?.optStringOrNull(0) ?: return dropClose("no recipient")
    val orgId = body?.optStringOrNull(FIELD_ORG_ID) ?: return dropClose("no organisation")
    val threadDid = body.optStringOrNull(FIELD_THREAD_DID) ?: return dropClose("no thread did")
    if (!isWellFormedPeerDid(threadDid)) return dropClose("bad thread did")

    val conversation = findWhistleByParticipant(whistleDid)
    val own = conversation?.participants?.firstOrNull { it.isCurrentUser }
    val organisation = conversation?.participants?.firstOrNull { !it.isCurrentUser }
    if (conversation == null || own?.userId != whistleDid || organisation == null) {
        return dropClose("unknown whistle")
    }
    if (conversation.orgId != orgId) return dropClose("organisation mismatch")

    val fromRecordedOpener = when (conversation.status) {
        ConversationStatus.PENDING -> organisation.userId == openerDid
        ConversationStatus.ACTIVE -> organisation.userId == threadDid && directoryDidOf(orgId) == openerDid
        else -> {
            Logger.d(TAG, "Whistle close for an already closed whistle, ignored")
            return WhistleInboundResult.Unchanged
        }
    }
    if (!fromRecordedOpener) return dropClose("sender mismatch")

    conversationDao.updateStatus(conversation.id, ConversationStatus.CLOSED.name)
    // No accept is coming for this whistle any more, and a record left behind would keep its link up
    pendingStore.deleteByWhistleDid(whistleDid)
    whistleWire.retire(whistleDid)

    val note = body.optStringOrNull(FIELD_NOTE)?.takeIf { it.isNotBlank() }
    if (note != null && messageDao.findBySenderAndWireId(organisation.userId, closeId) == null) {
        storeMessage(
            messageId = UUID.randomUUID().toString(),
            wireId = closeId,
            conversationId = conversation.id,
            senderDid = organisation.userId,
            content = note,
            status = MessageStatus.DELIVERED,
            timestamp = InboundReceivedAt.timestampOf(message, System.currentTimeMillis()),
        )
    }

    Logger.i(TAG, "Whistle closed by the organisation's opener DID")
    return WhistleInboundResult.Applied(isMuted = conversation.isMuted, isHidden = conversation.isHidden)
}

/**
 * The DID the verified directory on this device lists for [orgId], or null when it lists none.
 * It reads the cached document and makes no request: a frame that arrives on a whistle's link
 * must not make the phone call the mediator's clearnet host from its own address.
 */
internal suspend fun WhistleRepositoryImpl.directoryDidOf(orgId: String): String? = orgDirectoryRepository.observeDirectory().first()?.orgs?.firstOrNull { it.id == orgId }?.did

/**
 * Closes a whistle from the source side.
 *
 * Wakes the whistle's link and waits up to [AppConstants.Whistle.CLOSE_WAIT_FOR_LINK_MS] for it
 * to authenticate (over Tor that takes longer than a socket did) before sending. A send failure,
 * or a link that is still down when the wait runs out, returns the error and leaves the
 * conversation ACTIVE. Marking it closed locally anyway would tell the user the organisation had
 * been informed when it has not, and would disable the only control that could retry. A whistle
 * it closes retires its link.
 */
internal suspend fun WhistleRepositoryImpl.closeThread(conversationId: String, reason: WhistleCloseReason): Result<Unit> = try {
    val entity = conversationDao.getConversationById(conversationId)
    val conversation = entity?.let { ConversationMapper.toDomainModel(it) }

    when {
        conversation == null ->
            Result.Error(AppError.ValidationError("Conversation does not exist"))

        conversation.type != ConversationType.WHISTLE ->
            Result.Error(AppError.ValidationError("Conversation is not a whistle"))

        conversation.status == ConversationStatus.CLOSED ->
            // Already closed: nothing to send, nothing to change.
            Result.Success(Unit)

        conversation.status == ConversationStatus.PENDING -> {
            // The only recipient on file is the opener DID, which receives the open and nothing
            // else. The whistle closes here and sends nothing. The pending record and the
            // whistle's link stay until the accept: it names the thread, and the close goes
            // there ([handleWhistleAccept]); until then they expire with the record.
            conversationDao.updateStatus(conversation.id, ConversationStatus.CLOSED.name)
            Result.Success(Unit)
        }

        else -> sendClose(conversation, reason)
    }
} catch (e: CancellationException) {
    throw e
} catch (e: Exception) {
    Logger.e(TAG, "Could not close the whistle: ${e.javaClass.simpleName}")
    Result.Error(AppError.MessageError("Could not close the whistle"))
}

private suspend fun WhistleRepositoryImpl.sendClose(conversation: Conversation, reason: WhistleCloseReason): Result<Unit> {
    val whistleDid = conversation.participants.firstOrNull { it.isCurrentUser }?.userId
    val peerDid = conversation.participants.firstOrNull { !it.isCurrentUser }?.userId
    if (whistleDid == null || peerDid == null) {
        return Result.Error(AppError.ValidationError("Whistle has no participants"))
    }

    val sent = sendCloseTo(whistleDid, peerDid, reason)
    if (sent is Result.Success) {
        conversationDao.updateStatus(conversation.id, ConversationStatus.CLOSED.name)
        pendingStore.deleteByWhistleDid(whistleDid)
        // Nothing more is sent or expected on the account: its link ends once its last ACK is written
        whistleWire.retire(whistleDid)
    }
    return sent
}

/**
 * Packs and sends a source-side `close` from [whistleDid] to [peerDid], a thread DID, on the
 * whistle's link, and waits for the mediator's answer.
 *
 * The same bounded wait as the open, checked before packing: a close tapped while the link
 * comes up would otherwise fail at once and leave the user to retry by hand. When the wait runs
 * out nothing is packed and the caller leaves the whistle as it was.
 *
 * `thread_id` is omitted: the source never stores one, and the organisation resolves the
 * thread from the sender DID (`docs/protocols/whistles.md`, "Handshake messages"). `note` is omitted too, the source
 * side has no note to send. A note added here goes through `WireLimits.withoutNul` like the
 * basic-message bodies.
 */
internal suspend fun WhistleRepositoryImpl.sendCloseTo(whistleDid: String, peerDid: String, reason: WhistleCloseReason): Result<Unit> {
    if (!awaitLink(whistleDid, AppConstants.Whistle.CLOSE_WAIT_FOR_LINK_MS)) {
        Logger.w(TAG, "Whistle close not sent: the link did not authenticate in time")
        return Result.Error(AppError.NetworkError("Could not send the whistle close"))
    }

    val envelope = JSONObject().apply {
        put(FIELD_ID, UUID.randomUUID().toString())
        put(FIELD_TYPE, DidCommTypes.WHISTLE_CLOSE)
        put(FIELD_FROM, whistleDid)
        put(FIELD_TO, JSONArray().put(peerDid))
        put(FIELD_BODY, JSONObject().put(FIELD_REASON, reason.wireValue))
    }.toString()

    return try {
        when (whistleWire.send(whistleDid, peerDid, envelope, openNavia = true)) {
            is AckResult.Acked -> Result.Success(Unit)
            else -> {
                Logger.w(TAG, "The whistle close was not confirmed")
                Result.Error(AppError.NetworkError("Could not send the whistle close"))
            }
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: NaviaClosedException) {
        Result.Error(AppError.NetworkError("Could not send the whistle close"))
    } catch (e: Exception) {
        Logger.e(TAG, "Could not send the whistle close: ${e.javaClass.simpleName}")
        Result.Error(AppError.NetworkError("Could not send the whistle close"))
    }
}

/** Wakes the link of [whistleDid] and waits up to [timeoutMs] for it to authenticate. */
internal suspend fun WhistleRepositoryImpl.awaitLink(whistleDid: String, timeoutMs: Long): Boolean {
    if (whistleWire.isUp(whistleDid)) return true
    whistleWire.wake(whistleDid)
    return withTimeoutOrNull(timeoutMs) {
        while (!whistleWire.isUp(whistleDid)) delay(LINK_POLL_MS)
        true
    } ?: false
}

// conversation plumbing

/** Drops an unmatched close from the opener DID, for a fixed reason that carries no identifier. */
private fun WhistleRepositoryImpl.dropClose(why: String): WhistleInboundResult {
    Logger.w(TAG, "Whistle close dropped: $why")
    return WhistleInboundResult.Unchanged
}
