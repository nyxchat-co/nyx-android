package com.nyx.nyxchat.data.repository

import com.nyx.nyxchat.constants.AppConstants
import com.nyx.nyxchat.data.local.database.dao.ConversationDao
import com.nyx.nyxchat.data.local.database.mapper.ConversationMapper
import com.nyx.nyxchat.data.repository.WhistleRepositoryImpl.Companion.FIELD_AUTO_REPLY
import com.nyx.nyxchat.data.repository.WhistleRepositoryImpl.Companion.FIELD_BODY
import com.nyx.nyxchat.data.repository.WhistleRepositoryImpl.Companion.FIELD_FROM
import com.nyx.nyxchat.data.repository.WhistleRepositoryImpl.Companion.FIELD_ID
import com.nyx.nyxchat.data.repository.WhistleRepositoryImpl.Companion.FIELD_NONCE
import com.nyx.nyxchat.data.repository.WhistleRepositoryImpl.Companion.FIELD_ORG_ID
import com.nyx.nyxchat.data.repository.WhistleRepositoryImpl.Companion.FIELD_RETRY_AFTER
import com.nyx.nyxchat.data.repository.WhistleRepositoryImpl.Companion.FIELD_RK
import com.nyx.nyxchat.data.repository.WhistleRepositoryImpl.Companion.FIELD_THREAD_DID
import com.nyx.nyxchat.data.repository.WhistleRepositoryImpl.Companion.FIELD_TO
import com.nyx.nyxchat.data.repository.WhistleRepositoryImpl.Companion.TAG
import com.nyx.nyxchat.data.repository.WhistleRepositoryImpl.Companion.autoReplyId
import com.nyx.nyxchat.domain.model.AppError
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.model.InboundChannel
import com.nyx.nyxchat.domain.model.InboundReceivedAt
import com.nyx.nyxchat.domain.model.MessageId
import com.nyx.nyxchat.domain.model.MessageStatus
import com.nyx.nyxchat.domain.model.PeerBundle
import com.nyx.nyxchat.domain.model.Result
import com.nyx.nyxchat.domain.whistle.model.WhistleCloseReason
import com.nyx.nyxchat.domain.whistle.model.WhistleInboundResult
import com.nyx.nyxchat.utils.logging.Logger
import com.nyx.nyxchat.utils.optStringOrNull
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.map
import org.json.JSONException
import org.json.JSONObject

// How WhistleRepositoryImpl matches an accept, a busy answer or a thread rebind to the whistle it
// answers.

/**
 * Handles `navia-whistle/2.0/accept` (`docs/protocols/whistles.md`, "Handshake messages").
 *
 * The accept comes from the opener DID the open was addressed to and names the thread DID in
 * `body.thread_did`. Five things have to line up before the organisation participant is
 * rebound: the sender has to be the pending record's opener DID, the nonce has to name a
 * pending record, the record's organisation has to match `body.org_id`, the message has to be
 * addressed to that record's whistle DID, and `thread_did` has to be a well-formed
 * `did:peer:2`. Any mismatch is dropped without
 * logging an identifier — a failed hijack attempt must not leave the DIDs it guessed in a log.
 *
 * The rebind is the load-bearing step. Incoming chat messages route by sender DID, so until
 * the organisation participant carries the per-thread DID, thread traffic matches nothing.
 *
 * What the accept says the organisation takes from the source, its `features` and
 * `attachments` members (`docs/protocols/attachments.md`), becomes the thread's record before the rebind,
 * so a failure there leaves the whistle pending for the accept's redelivery to finish.
 *
 * A redelivery that finds the whistle active has the activation done already; it flushes the
 * queue again and stores the auto reply when the whistle has none on file, so it reports
 * [WhistleInboundResult.Applied] only when it stored one. The reply is keyed by the whistle,
 * not by the accept's id: the gateway answers a repeated open with a second accept under a new
 * id, and only the whistle's own key keeps that one from storing a second reply.
 */
internal suspend fun WhistleRepositoryImpl.applyAccept(messageJson: String): WhistleInboundResult {
    try {
        // Pending records hold a pairwise DID each, and nothing else revisits them. Opening a
        // whistle is not a frequent enough event to be the only sweep point - a source who
        // opens one whistle and never another would keep that record for the life of the
        // install.
        pendingStore.sweepExpired()

        val message = JSONObject(messageJson)
        val senderDid = message.optStringOrNull(FIELD_FROM) ?: return dropAccept("no sender")
        val recipient = message.optJSONArray(FIELD_TO)?.optStringOrNull(0) ?: return dropAccept("no recipient")
        // The id has to meet `docs/protocols/whistles.md`, "Transport: one socket over Tor per whistle"; one that does not counts as missing.
        // InboundPipeline.dispatch already drops such a message; this covers a raw frame that
        // reaches the handler past that gate.
        message.optStringOrNull(FIELD_ID)?.takeIf(MessageId::isValid) ?: return dropAccept("no usable id")
        val body = message.optJSONObject(FIELD_BODY) ?: return dropAccept("no body")

        val nonce = body.optStringOrNull(FIELD_NONCE) ?: return dropAccept("no nonce")
        val orgId = body.optStringOrNull(FIELD_ORG_ID) ?: return dropAccept("no organisation")

        val pending = pendingStore.read(nonce, failOnUnreadable = true) ?: return dropAccept("unknown nonce")
        if (pending.orgId != orgId) return dropAccept("organisation mismatch")
        if (pending.whistleDid != recipient) return dropAccept("recipient mismatch")
        // Only the opener DID this whistle was opened to may accept it. Anyone else who
        // learned the whistle DID and the nonce could otherwise name a thread DID of their own.
        if (pending.openerDid != senderDid) return dropAccept("sender mismatch")

        val threadDid = body.optStringOrNull(FIELD_THREAD_DID) ?: return dropAccept("no thread did")
        if (!isWellFormedPeerDid(threadDid)) return dropAccept("bad thread did")
        // The server's own DIDs carry control traffic, never a thread
        if (isServerDid(threadDid)) return dropAccept("did already in use")

        // The thread's keys: from here on every message to the thread DID is an Olm message
        val bundle = PeerBundle.decode(body.optJSONObject(FIELD_RK))
            ?: return dropAccept("no ratchet bundle")

        val conversation = resolveConversation(pending) ?: return dropAccept("no local conversation")

        // The thread DID becomes a participant, and inbound messages route by sender DID. If
        // it already names a contact's pairwise DID, a group member DID, or another whistle's
        // thread, rebinding onto it would quietly divert that conversation's traffic here. An
        // organisation has no reason to pick a DID this device already knows, so a collision
        // is either a bug on their side or an attempt to capture a channel.
        // The pending record's own two DIDs are rejected outright. A thread DID equal to the
        // whistle DID would make the source its own correspondent; one equal to the public
        // opener DID would put thread traffic back on the DID every whistle to that
        // organisation shares, which is exactly what the rebind exists to get away from.
        if (threadDid == pending.whistleDid || threadDid == pending.openerDid) {
            return dropAccept("did already in use")
        }
        if (isDidAlreadyInUse(threadDid, conversation.id)) {
            return dropAccept("did already in use")
        }

        // Before the close below and the queue's flush: both send to the thread DID. A
        // redelivered accept finds the session and keeps it.
        val started = naviaRepository.startRatchetSession(pending.whistleDid, threadDid, bundle)
        // A bundle the engine refuses is refused again on every redelivery: drop it once
        if (started is Result.Error && started.exception is AppError.ValidationError) return dropAccept("bundle refused")
        if (started !is Result.Success) throw IllegalStateException("The ratchet session could not be started")

        if (conversation.status == ConversationStatus.CLOSED) {
            // Closed before the accept came: an accept must not reopen it. The pending record
            // is still here, so the source closed it while PENDING (an organisation's close
            // removes the record), and nothing has told the organisation. The accept names
            // the thread now, so the close goes there from the whistle DID.
            Logger.d(TAG, "Whistle accept for a locally closed whistle, closing the thread")
            if (sendCloseTo(pending.whistleDid, threadDid, WhistleCloseReason.SOURCE_LEFT) is Result.Success) {
                pendingStore.delete(nonce)
                whistleWire.retire(pending.whistleDid)
            }
            return WhistleInboundResult.Unchanged
        }

        if (conversation.status == ConversationStatus.ACTIVE) {
            // Redeliveries happen; an accept for a whistle that is already running is no second
            // rebind onto whatever DID arrived last. The first delivery may have committed and
            // died before its flush or its auto reply, and the record is what brings the
            // redelivery here, so the queue is flushed again (a row another attempt holds, or
            // one already sent, is skipped) and the auto reply is stored if it is not on file
            // (it is keyed by the whistle, so once at most, whichever accept brings it)
            // before the record goes.
            Logger.d(TAG, "Whistle accept ignored, conversation is already active")
            flushQueue(conversation.id)
            val storedReply = storeAutoReply(conversation.id, threadDid, body, message)
            pendingStore.delete(nonce)
            return if (storedReply) WhistleInboundResult.Applied(isMuted = conversation.isMuted, isHidden = conversation.isHidden) else WhistleInboundResult.Unchanged
        }

        whistleAttachments.storeFromAccept(conversation.id, body)
        rebindOrganizationParticipant(conversation, threadDid)
        conversationDao.updateStatus(conversation.id, ConversationStatus.ACTIVE.name)
        // The thread DID is bound, so the queue (the first message and anything typed since)
        // can leave for it now, oldest first.
        flushQueue(conversation.id)

        storeAutoReply(conversation.id, threadDid, body, message)

        pendingStore.delete(nonce)
        notifyBusyChange()
        Logger.i(TAG, "Whistle accepted")
        return WhistleInboundResult.Applied(isMuted = conversation.isMuted, isHidden = conversation.isHidden)
    } catch (e: CancellationException) {
        throw e
    } catch (e: JSONException) {
        return dropAccept("unreadable JSON")
    } catch (e: Exception) {
        // Rethrown: the inbound journal keeps the frame PENDING and sends no ACK, and every
        // step above is safe to run again.
        Logger.e(TAG, "Exception while handling a whistle accept: ${e.javaClass.simpleName}")
        throw e
    }
}

/**
 * Stores the accept's non-blank auto reply under [autoReplyId], from the thread DID, unless
 * the whistle has one on file. True when it stored one.
 */
private suspend fun WhistleRepositoryImpl.storeAutoReply(conversationId: String, threadDid: String, body: JSONObject, accept: JSONObject): Boolean {
    val autoReply = body.optStringOrNull(FIELD_AUTO_REPLY)?.takeIf { it.isNotBlank() } ?: return false
    val replyId = autoReplyId(conversationId)
    // The id is derived here, so it is the row's local id and its wire id alike, and the row is
    // found by the pair every stored message is
    if (messageDao.findBySenderAndWireId(threadDid, replyId) != null) return false
    storeMessage(
        messageId = replyId,
        wireId = replyId,
        conversationId = conversationId,
        senderDid = threadDid,
        content = autoReply,
        status = MessageStatus.DELIVERED,
        timestamp = InboundReceivedAt.timestampOf(accept, System.currentTimeMillis()),
    )
    return true
}

/**
 * Handles `navia-whistle/2.0/busy` (`docs/protocols/whistles.md`, "Handshake messages"): the organisation had no thread
 * DID free for the open. The open is kept, and the whistle stays pending; it is sent again once
 * `retry_after_s` has passed, at most [AppConstants.Whistle.BUSY_MAX_RESENDS] times, and the
 * accept still follows when a DID is free. The sender has to be the record's opener DID, the
 * frame addressed to its whistle DID and its `org_id` and `nonce` the record's; a `busy` that
 * names no pending whistle is ignored. Never reports [WhistleInboundResult.Applied]: a `busy`
 * is no message to notify.
 */
internal suspend fun WhistleRepositoryImpl.applyBusy(messageJson: String): WhistleInboundResult {
    try {
        val message = JSONObject(messageJson)
        val senderDid = message.optStringOrNull(FIELD_FROM) ?: return dropBusy("no sender")
        val recipient = message.optJSONArray(FIELD_TO)?.optStringOrNull(0) ?: return dropBusy("no recipient")
        val body = message.optJSONObject(FIELD_BODY) ?: return dropBusy("no body")
        val nonce = body.optStringOrNull(FIELD_NONCE) ?: return dropBusy("no nonce")
        val orgId = body.optStringOrNull(FIELD_ORG_ID) ?: return dropBusy("no organisation")

        val pending = pendingStore.read(nonce, failOnUnreadable = true) ?: return dropBusy("unknown nonce")
        if (pending.orgId != orgId) return dropBusy("organisation mismatch")
        if (pending.whistleDid != recipient) return dropBusy("recipient mismatch")
        if (pending.openerDid != senderDid) return dropBusy("sender mismatch")
        if (!isPendingWhistleConversation(pending.conversationId)) return WhistleInboundResult.Unchanged

        val retryAfter = (body.opt(FIELD_RETRY_AFTER) as? Number)?.toLong()
            ?.coerceIn(AppConstants.Whistle.BUSY_MIN_RETRY_S, AppConstants.Whistle.BUSY_MAX_RETRY_S)
            ?: AppConstants.Whistle.BUSY_DEFAULT_RETRY_S
        val waitMs = retryAfter * 1_000L
        // The open arrived, so it is confirmed whatever its ACK did; what is left is the wait
        pendingStore.change(nonce) { it.copy(openConfirmed = true, openGivenUp = false, busyUntilAt = System.currentTimeMillis() + waitMs) }
            ?: throw IllegalStateException("The busy answer could not be recorded")
        notifyBusyChange()
        whistleWire.wakeAfter(pending.whistleDid, waitMs)
        Logger.i(TAG, "A whistle open was answered busy")
        return WhistleInboundResult.Unchanged
    } catch (e: CancellationException) {
        throw e
    } catch (e: JSONException) {
        return dropBusy("unreadable JSON")
    } catch (e: Exception) {
        // Rethrown: the inbound journal keeps the frame PENDING and sends no ACK, and every step above is safe to run again.
        Logger.e(TAG, "Exception while handling a whistle busy answer: ${e.javaClass.simpleName}")
        throw e
    }
}

/**
 * Handles `navia-whistle/2.0/thread-rebind` (`docs/protocols/whistles.md`, "Handshake messages"): the organisation's
 * thread moves from its DID `F` to a new one `N`, with a bundle for a fresh ratchet lineage.
 *
 * Applied only when every check holds, and otherwise dropped before anything is written: the
 * message came inside the ratchet (a bare one proves nothing about the session), `from` is the
 * organisation participant of an `ACTIVE` whistle whose own participant is `to[0]`, `N` is a
 * well-formed `did:peer:2` that is not our whistle DID, `F`, the organisation's directory DID or
 * a server DID and that no other conversation or group member carries, and the bundle decodes.
 * A directory that is not cached cannot name the opener DID, so that one check passes then.
 *
 * Then, in one database transaction: the ratchet pair `(whistle DID, F)` becomes `(whistle DID, N)`
 * (a session from the bundle, the first frame and a resend owed); the organisation's messages and
 * tombstones of the thread are filed under `N`, as are the quotes that name `F`; and the organisation
 * participant points at `N`. No reaction (`reactor_did`) and no parked op (`actor_did`,
 * `target_sender_did`) is moved, because a whistle thread holds none: a reaction or an edit
 * is neither offered nor sent in it ([com.nyx.nyxchat.domain.chat.ReactionRules.canReact],
 * [com.nyx.nyxchat.domain.chat.EditRules.canEdit]) and one that arrives is not resolved to a
 * conversation ([com.nyx.nyxchat.domain.control.ControlFrameSender.resolve]). Either all of it is written or none of it, so a failed write leaves the
 * thread on `F` as it was and the frame, which the journal keeps pending, runs again from the start.
 * The new session is announced only after the commit, so what the flush serves for it finds the thread
 * on `N`. Once it is committed `F` is an unknown peer: a frame, an `init` or another rebind from it is
 * dropped, and nothing answers it. No notification and no system line, and never
 * [WhistleInboundResult.Applied].
 */
internal suspend fun WhistleRepositoryImpl.applyRebind(messageJson: String): WhistleInboundResult {
    try {
        val message = JSONObject(messageJson)
        if (!InboundChannel.isRatchet(message)) return dropRebind("not inside the ratchet")
        val oldDid = message.optStringOrNull(FIELD_FROM) ?: return dropRebind("no sender")
        val whistleDid = message.optJSONArray(FIELD_TO)?.optStringOrNull(0) ?: return dropRebind("no recipient")
        val body = message.optJSONObject(FIELD_BODY) ?: return dropRebind("no body")
        val newDid = body.optStringOrNull(FIELD_THREAD_DID) ?: return dropRebind("no thread did")
        val bundle = PeerBundle.decode(body.optJSONObject(FIELD_RK))
            ?: return dropRebind("no ratchet bundle")

        val conversation = findThreadConversation(oldDid) ?: return dropRebind("unknown thread")
        val own = conversation.participants.firstOrNull { it.isCurrentUser }
        val organisation = conversation.participants.firstOrNull { !it.isCurrentUser }
        if (conversation.status != ConversationStatus.ACTIVE || own?.userId != whistleDid || organisation?.userId != oldDid) {
            return dropRebind("unknown thread")
        }

        if (!isWellFormedPeerDid(newDid)) return dropRebind("bad thread did")
        // The same DIDs an accept refuses, and the old one: a thread DID that is one of ours, the
        // server's or the shared opener DID would put the thread's traffic where it does not belong
        if (newDid == whistleDid || newDid == oldDid || isServerDid(newDid)) return dropRebind("did already in use")
        if (conversation.orgId?.let { directoryDidOf(it) } == newDid) return dropRebind("did already in use")
        if (isDidAlreadyInUse(newDid, conversation.id)) return dropRebind("did already in use")

        val moved = naviaRepository.rebindRatchetPeer(whistleDid, oldDid, newDid, bundle) {
            messageDao.reassignWireSender(conversation.id, oldDid, newDid)
            messageDao.reassignTombstoneSender(conversation.id, oldDid, newDid)
            messageDao.rebindQuotes(conversation.id, oldDid, newDid)
            rebindOrganizationParticipant(conversation, newDid)
        }
        if (moved is Result.Error && moved.exception is AppError.ValidationError) return dropRebind("bundle refused")
        if (moved !is Result.Success) throw IllegalStateException("The ratchet session could not be moved")

        // The first frame to the new DID is owed: sent now when the link is up, else when it comes up
        whistleWire.wakeAfter(whistleDid, 0L)
        Logger.i(TAG, "Whistle thread moved to a new DID")
        return WhistleInboundResult.Unchanged
    } catch (e: CancellationException) {
        throw e
    } catch (e: JSONException) {
        return dropRebind("unreadable JSON")
    } catch (e: Exception) {
        // Rethrown: the inbound journal keeps the frame PENDING and sends no ACK, and every step above is safe to run again.
        Logger.e(TAG, "Exception while handling a whistle rebind: ${e.javaClass.simpleName}")
        throw e
    }
}

/**
 * Drops a malformed or unmatched accept.
 *
 * [why] is one of a fixed set of our own strings — never a DID, a nonce or anything else the
 * message carried. A hijack attempt that guessed a whistle DID must not have that guess
 * written to a log for it.
 *
 * @return [WhistleInboundResult.Unchanged], the outcome of a dropped accept.
 */
private fun WhistleRepositoryImpl.dropAccept(why: String): WhistleInboundResult {
    Logger.w(TAG, "Whistle accept dropped: $why")
    return WhistleInboundResult.Unchanged
}

/** Drops a `busy` answer that names no pending whistle of ours, for a fixed reason that carries no identifier. */
private fun WhistleRepositoryImpl.dropBusy(why: String): WhistleInboundResult {
    Logger.w(TAG, "Whistle busy answer dropped: $why")
    return WhistleInboundResult.Unchanged
}

/** Drops a `thread-rebind` that fails a check, for a fixed reason that carries no identifier. */
private fun WhistleRepositoryImpl.dropRebind(why: String): WhistleInboundResult {
    Logger.w(TAG, "Whistle rebind dropped: $why")
    return WhistleInboundResult.Unchanged
}

/**
 * Points the organisation participant at [threadDid], leaving everything else on the row alone.
 */
private suspend fun WhistleRepositoryImpl.rebindOrganizationParticipant(conversation: Conversation, threadDid: String) {
    val rebound = conversation.participants.map { participant ->
        if (participant.isCurrentUser) participant else participant.copy(userId = threadDid)
    }
    conversationDao.updateParticipants(
        conversationId = conversation.id,
        participants = ConversationMapper.serializeParticipants(rebound),
    )
}

/**
 * The conversation a pending record belongs to.
 *
 * By id first — the record carries it — and by the whistle DID as a fallback for a record
 * written before that field existed. The whistle DID is unique to one whistle, so the fallback
 * cannot collide even when two whistles are open to the same organisation.
 */
private suspend fun WhistleRepositoryImpl.resolveConversation(pending: PendingWhistle): Conversation? {
    pending.conversationId
        ?.let { conversationDao.getConversationById(it) }
        ?.let { return ConversationMapper.toDomainModel(it) }

    return findWhistleByParticipant(pending.whistleDid)
}

/**
 * The accepted (or closed) whistle whose organisation participant is [threadDid].
 *
 * Deliberately the same predicate the messaging layer routes with
 * ([ConversationDao.findPeerConversationCandidates]: DIRECT, or WHISTLE that is past PENDING),
 * so a close can only ever reach a thread that ordinary messages could also reach. A PENDING
 * whistle is unreachable here because its organisation participant is still the shared public
 * opener DID.
 */
internal suspend fun WhistleRepositoryImpl.findThreadConversation(threadDid: String): Conversation? {
    val candidates = conversationDao.findPeerConversationCandidates(threadDid)
    return ConversationMapper.firstWithParticipant(candidates, threadDid)
        ?.let { ConversationMapper.toDomainModel(it) }
        ?.takeIf { it.type == ConversationType.WHISTLE }
}

/**
 * Whether some other conversation already holds [did] ([ConversationMapper.claimsDid]), or a known
 * group member does.
 *
 * [exceptConversationId] is the whistle being accepted: its own row is skipped, since the
 * pending record's whistle DID legitimately lives there.
 *
 * Both tables are consulted. A group member's DID reaches the conversation participants only
 * once the roster has been applied, so between the invite and that update the member table is
 * the sole record that the DID is spoken for.
 */
internal suspend fun WhistleRepositoryImpl.isDidAlreadyInUse(did: String, exceptConversationId: String): Boolean {
    val collision = conversationDao.findAnyConversationCandidates(did)
        .filter { it.id != exceptConversationId }
        .any { ConversationMapper.claimsDid(it, did) }

    return collision || groupMemberDao.findMemberByGroupDid(did) != null
}
