package com.nyx.nyxchat.data.repository

import com.nyx.nyxchat.constants.AppConstants
import com.nyx.nyxchat.data.attachments.transfer.OutgoingAttachments
import com.nyx.nyxchat.data.attachments.transfer.ResendStep
import com.nyx.nyxchat.data.local.database.entity.ConversationEntity
import com.nyx.nyxchat.data.local.database.entity.MessageEntity
import com.nyx.nyxchat.data.local.database.entity.MessageRecipientStatus
import com.nyx.nyxchat.data.local.database.mapper.ConversationMapper
import com.nyx.nyxchat.data.local.database.mapper.MessageMapper
import com.nyx.nyxchat.data.repository.MessageRepositoryImpl.Companion.FLUSH_FROM
import com.nyx.nyxchat.data.repository.MessageRepositoryImpl.Companion.REPLAY_TO_FAILED_RECIPIENTS_OF
import com.nyx.nyxchat.data.repository.MessageRepositoryImpl.Companion.SETTLE_FROM
import com.nyx.nyxchat.data.repository.MessageRepositoryImpl.Companion.TAG
import com.nyx.nyxchat.domain.attachment.model.OutboxReplay
import com.nyx.nyxchat.domain.attachment.model.TransferState
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.model.Message
import com.nyx.nyxchat.domain.model.MessageStatus
import com.nyx.nyxchat.domain.whistle.SentByItself
import com.nyx.nyxchat.utils.logging.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import kotlin.coroutines.EmptyCoroutineContext

// How MessageRepositoryImpl sends again what did not go out: the whistle queue, the messages that
// waited for a session, the failed ones and the ones held while the socket was down.

/**
 * Sends the queue a whistle built up while it was `PENDING`, oldest first, once its accept has
 * bound the thread DID. A queued row is `SENDING` (stored with the first message, or typed
 * since) or `FAILED` (swept by [failStaleSendingMessages] while it waited), so both are
 * claimed; a row another attempt holds is left to that attempt. A link that comes up later asks
 * for `SENDING` rows only ([includeFailed] false): a `FAILED` row was refused, or its send was
 * given up, and it is the user's to send again, not the link's to send on every poll.
 */
internal suspend fun MessageRepositoryImpl.sendWhistleQueue(conversationId: String, includeFailed: Boolean) {
    val conversation = conversationDao.getConversationById(conversationId)
    if (conversation?.type != ConversationType.WHISTLE.name || conversation.status != ConversationStatus.ACTIVE.name) {
        Logger.w(TAG, "Whistle queue not flushed: the conversation is not an active whistle")
        return
    }
    val owed = if (includeFailed) messageDao.getStaleSendingMessages(Long.MAX_VALUE) + messageDao.getFailedMessages() else messageDao.getStaleSendingMessages(Long.MAX_VALUE)
    val queued = owed
        .filter { it.conversationId == conversationId }
        .distinctBy { it.id }
        .sortedBy { it.timestamp }
    // Runs in the inbound dispatch stage, so a rate-limited row ends FAILED for the outbox
    // instead of holding every inbound message behind it
    withContext(NoRateLimitHold()) {
        for (row in queued) {
            resend(row.id, FLUSH_FROM, skipIfHeld = true)
        }
    }
}

/**
 * Sends what [groupId] held while none of its invitees had joined, oldest first, once one has:
 * each to the members it was written for ([membersWhenWritten]). Never throws: it runs at the end
 * of an accept, and a row it could not send stays `SENDING` for the next flush or the stale sweep.
 */
internal suspend fun MessageRepositoryImpl.sendGroupQueue(groupId: String) {
    try {
        val queued = messageDao.getStaleSendingMessages(Long.MAX_VALUE)
            .filter { it.conversationId == groupId }
            .distinctBy { it.id }
            .sortedBy { it.timestamp }
        // Runs in the inbound dispatch stage, so a rate-limited row ends FAILED for the outbox
        withContext(NoRateLimitHold()) {
            for (row in queued) resend(row.id, FLUSH_FROM, skipIfHeld = true)
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Logger.w(TAG, "Group queue not flushed: ${e.javaClass.simpleName}")
    }
}

/**
 * Whether [entity] is a message of a group with nobody yet it was written for, and an invite that
 * was out when it was written still unanswered: it waits for that invitee to join.
 */
internal suspend fun MessageRepositoryImpl.awaitsFirstMember(entity: MessageEntity): Boolean {
    val conversation = conversationDao.getConversationById(entity.conversationId) ?: return false
    if (conversation.type != ConversationType.GROUP.name || conversation.status == ConversationStatus.CLOSED.name) return false
    return membersWhenWritten(entity.conversationId, entity.timestamp).isEmpty() &&
        groupRepository.hasPendingInvites(entity.conversationId, entity.timestamp)
}

internal suspend fun MessageRepositoryImpl.sendMailboxQueue(conversationId: String, ourDid: String) {
    val queued = messageDao.getStaleSendingMessages(Long.MAX_VALUE)
        .filter { it.conversationId == conversationId && mailboxes.takes(it.senderId, ourDid) }
        .distinctBy { it.id }
        .sortedBy { it.timestamp }
    // Runs on the link's authentication, so a rate-limited row ends FAILED for the outbox
    withContext(NoRateLimitHold()) {
        for (row in queued) resend(row.id, FLUSH_FROM, skipIfHeld = true)
    }
}

internal suspend fun MessageRepositoryImpl.sendAwaitingSession(ourDid: String, peerDid: String) {
    // Runs in the session's arrival, so a rate-limited row ends FAILED for the outbox
    withContext(NoRateLimitHold()) {
        for (conversation in directConversationsOf(ourDid, peerDid)) {
            val queued = (messageDao.getStaleSendingMessages(Long.MAX_VALUE) + messageDao.getFailedMessages())
                .filter { it.conversationId == conversation.id && it.senderId != peerDid }
                .distinctBy { it.id }
                .sortedBy { it.timestamp }
            for (row in queued) resend(row.id, FLUSH_FROM, skipIfHeld = true)
        }
        for (row in messageDao.getAwaitingRecipientRows(peerDid)) {
            val message = messageDao.getMessageById(row.messageId) ?: continue
            if (copyOwnDid(message.conversationId) != devices.rootOf(ourDid)) continue
            val moved = messageDao.transitionRecipientStatus(
                row.messageId,
                peerDid,
                listOf(MessageRecipientStatus.AWAITING_SESSION.name),
                MessageRecipientStatus.FAILED.name,
                clock(),
            )
            if (moved == 0) continue
            if (message.status == MessageStatus.SENDING.name) resend(message.id, FLUSH_FROM, skipIfHeld = true) else resendToFailedRecipients(message.id)
        }
    }
}

internal suspend fun MessageRepositoryImpl.resendAfterSessionChange(ourDid: String, peerDid: String, haveUntil: Long?) {
    val now = clock()
    // Receipts are held behind the user's next frame, so a row the peer has stays SENT: every
    // row, SENT or delivered, is owed only when it is newer than what the peer says it holds,
    // within the window. Without a have_until the peer holds nothing known, so a SENT row is owed
    // only when it left after the last message the peer is known to have taken: sending the
    // whole window again would be a burst
    val windowEdge = now - AppConstants.Ratchet.RESEND_MAX_AGE_MS
    val heldAfter = maxOf(haveUntil ?: 0L, windowEdge)
    val owedStatuses = listOf(MessageStatus.SENT.name)
    val heldStatuses = if (haveUntil != null) listOf(MessageStatus.DELIVERED.name, MessageStatus.READ.name) else emptyList()
    withContext(NoRateLimitHold() + WrittenEarlier()) {
        for (conversation in directConversationsOf(ourDid, peerDid)) {
            val owedAfter = if (haveUntil != null) heldAfter else maxOf(windowEdge, messageDao.getLatestAcknowledgedAt(conversation.id, peerDid) ?: 0L)
            val rows = messageDao.getOwnMessagesSince(
                conversation.id,
                peerDid,
                owedStatuses,
                owedAfter,
                heldStatuses,
                heldAfter,
                AppConstants.Ratchet.MAX_RESEND_PER_PEER,
            )
            for (row in rows) {
                val message = MessageMapper.toDomainModel(row).copy(status = MessageStatus.SENDING)
                // An attachment message sends its descriptor again, while every blob is still
                // there for the peer to fetch; one past that is the user's to resend as a new message
                val withItems = outgoingAttachments.hasItems(row.id)
                if (withItems && !outgoingAttachments.descriptorReplayable(row.id)) continue
                val payload = if (withItems) Payload.ATTACHMENTS else Payload.TEXT
                // Under the same id and without touching the row's status: the receiver drops a duplicate
                tracked(row.id) { holders -> if (holders == 1) dispatch(message, payload) else null }
            }
        }
        val recipientHeldStatuses = heldStatuses.filter { it != MessageStatus.READ.name }
        val recipientOwedAfter = if (haveUntil != null) heldAfter else maxOf(windowEdge, messageDao.getLatestAcknowledgedAtOfRecipient(peerDid) ?: 0L)
        val groupRows = messageDao.getRecipientRowsSince(
            peerDid,
            owedStatuses,
            recipientOwedAfter,
            recipientHeldStatuses,
            heldAfter,
            AppConstants.Ratchet.MAX_RESEND_PER_PEER,
        )
        for (row in groupRows) {
            val message = messageDao.getMessageById(row.messageId) ?: continue
            if (copyOwnDid(message.conversationId) != devices.rootOf(ourDid)) continue
            val moved = messageDao.transitionRecipientStatus(row.messageId, peerDid, listOf(row.status), MessageRecipientStatus.FAILED.name, now)
            if (moved > 0) resendToFailedRecipients(row.messageId)
        }
    }
}

internal suspend fun MessageRepositoryImpl.awaitingSessionPairs(): List<Pair<String, String>> {
    val pairs = LinkedHashSet<Pair<String, String>>()
    for (row in messageDao.getAllAwaitingRecipientRows()) {
        val message = messageDao.getMessageById(row.messageId) ?: continue
        val ourDid = copyOwnDid(message.conversationId) ?: continue
        pairs += ourDid to row.recipientDid
    }
    val sending = messageDao.getStaleSendingMessages(Long.MAX_VALUE).groupBy { it.conversationId }
    for ((conversationId, rows) in sending) {
        val conversation = conversationDao.getConversationById(conversationId) ?: continue
        if (conversation.type == ConversationType.GROUP.name) continue
        val participants = ConversationMapper.toDomainModel(conversation).participants
        val own = participants.firstOrNull { it.isCurrentUser }?.userId ?: continue
        val other = participants.firstOrNull { !it.isCurrentUser }?.userId ?: continue
        if (rows.any { it.senderId != other }) pairs += own to other
    }
    return pairs.toList()
}

/** The direct and whistle conversations in which [ourDid] talks to [peerDid]. */
private suspend fun MessageRepositoryImpl.directConversationsOf(ourDid: String, peerDid: String): List<ConversationEntity> {
    val ourRoot = devices.rootOf(ourDid)
    return conversationDao.findAnyConversationCandidates(peerDid).filter { entity ->
        if (entity.type == ConversationType.GROUP.name) return@filter false
        val participants = ConversationMapper.toDomainModel(entity).participants
        participants.any { it.isCurrentUser && it.userId == ourRoot } && participants.any { !it.isCurrentUser && it.userId == peerDid }
    }
}

/** The DID of ours the copies of a message of [conversationId] leave from: our group DID, or our DID in a direct chat. */
private suspend fun MessageRepositoryImpl.copyOwnDid(conversationId: String): String? = groupRepository.getOurGroupDid(conversationId)
    ?: conversationDao.getConversationById(conversationId)?.let { ourDidIn(ConversationMapper.toDomainModel(it)) }

/**
 * Whether [entity] waits for an Olm session: a direct or
 * whistle message whose pair has none, or a group message with a recipient row in
 * `AWAITING_SESSION`. It waits however long that takes: a wait that ended in "Not sent" would
 * tell that the other side has gone quiet.
 */
internal suspend fun MessageRepositoryImpl.awaitsSession(entity: MessageEntity): Boolean {
    val conversation = conversationDao.getConversationById(entity.conversationId) ?: return false
    // A chat that was closed takes nothing more: what still waited in it did not go
    if (conversation.status == ConversationStatus.CLOSED.name) return false
    if (conversation.type == ConversationType.GROUP.name) return messageDao.countAwaitingRecipients(entity.id) > 0
    val participants = ConversationMapper.toDomainModel(conversation).participants
    val own = participants.firstOrNull { it.isCurrentUser }?.userId ?: return false
    val other = participants.firstOrNull { !it.isCurrentUser }?.userId ?: return false
    // A linked device of the peer with no session yet keeps the message waiting beside the sessions that exist
    if (devices.linkedOf(other).isNotEmpty() && messageDao.countAwaitingRecipients(entity.id) > 0) return true
    return naviaManager.awaitsRatchetSession(own, other)
}

/**
 * [message] as its sender sees it. One that waits only for the other side, for the keys of a
 * session or for an invitee to join, reads `SENT`: this phone has done its part, and a bubble that
 * stayed dimmed would tell that the contact is not there. The row itself stays `SENDING`. A whistle
 * says in its chat what it waits for.
 */
internal suspend fun MessageRepositoryImpl.asShown(message: Message): Message {
    if (message.status != MessageStatus.SENDING || isHeldHere(message.id)) return message
    if (message.attachments.any { it.transferState != TransferState.UPLOADED }) return message
    if (isLiveWhistle(message.conversationId)) return message
    val entity = MessageMapper.toEntity(message)
    return if ((awaitsSession(entity) && !awaitsAnnouncing(entity)) || awaitsFirstMember(entity)) message.copy(status = MessageStatus.SENT) else message
}

/**
 * Whether [entity] waits for a contact that cannot know this linked device yet ([com.nyx.nyxchat.data.devices.Introductions]):
 * nothing has been asked of that contact, so it is this phone that holds the message.
 */
private suspend fun MessageRepositoryImpl.awaitsAnnouncing(entity: MessageEntity): Boolean {
    val told = introductions?.get() ?: return false
    val conversation = conversationDao.getConversationById(entity.conversationId) ?: return false
    val ourRoot = copyOwnDid(entity.conversationId) ?: return false
    val waitsFor = messageDao.getAwaitingRecipientDids(entity.id).toMutableList()
    if (conversation.type != ConversationType.GROUP.name) {
        val other = ConversationMapper.toDomainModel(conversation).participants.firstOrNull { !it.isCurrentUser }?.userId
        if (other != null && naviaManager.awaitsRatchetSession(ourRoot, other)) waitsFor += other
    }
    return waitsFor.any { !told.knownFrom(ourRoot, it) }
}

/**
 * [message], left `SENDING` for the other side, with its row written again so that an open chat reads it anew ([asShown]).
 * A lifetime starts at this send, not when the message finally goes out: past its time the row is hidden and kept
 * until it has gone out, then the sweep deletes it.
 */
internal suspend fun MessageRepositoryImpl.leaveWaiting(message: Message): Message {
    messageDao.transitionStatus(message.id, SETTLE_FROM, MessageStatus.SENDING.name)
    messageDao.startClockWhileWaiting(message.id)
    return getMessage(message.id) ?: message
}

/**
 * Whether the row of [message] is gone: the sweep deletes a message that waited 30 days to go out. Only a message with a
 * clock can be one the sweep took, so no other is looked up.
 */
internal suspend fun MessageRepositoryImpl.isGone(message: Message): Boolean = message.expiresAt != null && messageDao.getMessageById(message.id) == null

/**
 * Tells the linked devices of a send, unless the message's time has run out: they would show a message that this phone hides.
 */
internal suspend fun MessageRepositoryImpl.syncSent(conversationId: String, envelope: String, message: Message) {
    val row = messageDao.getMessageById(message.id)
    val now = clock()
    val expiresAt = row?.expiresAt
    if (expiresAt != null && expiresAt <= now) return
    // When it left this phone, which the message's own time, that of its writing, does not say: the other devices count its lifetime from it
    sync.get().sent(conversationId, envelope, message.timestamp, row?.sentAt ?: now)
}

internal suspend fun MessageRepositoryImpl.isWhistleThread(conversationId: String): Boolean = conversationDao.getConversationById(conversationId)?.type == ConversationType.WHISTLE.name

/** Whether [conversationId] is a whistle that is not closed: its messages wait for its link, not for the sweep. */
internal suspend fun MessageRepositoryImpl.isLiveWhistle(conversationId: String): Boolean {
    val conversation = conversationDao.getConversationById(conversationId) ?: return false
    return conversation.type == ConversationType.WHISTLE.name && conversation.status != ConversationStatus.CLOSED.name
}

/** Whether [conversationId] is a whistle whose accept has not bound its thread DID yet. */
internal suspend fun MessageRepositoryImpl.isPendingWhistle(conversationId: String): Boolean {
    val conversation = conversationDao.getConversationById(conversationId) ?: return false
    return conversation.type == ConversationType.WHISTLE.name && conversation.status == ConversationStatus.PENDING.name
}

/**
 * [skipIfHeld] leaves a row another attempt is working on to that attempt, the way
 * [dispatchUploaded] does: the check runs inside [tracked], where registering and counting
 * holders is one step, so a flush and an outbox claim of the same row send it once.
 *
 * Every send but the user's Retry ([byUser]) carries the time the message was written ([WrittenEarlier]).
 */
internal suspend fun MessageRepositoryImpl.resend(messageId: String, claimFrom: List<String>, skipIfHeld: Boolean = false, byUser: Boolean = false): Message? {
    // What the app sends again by itself waits its turn on a mailbox or a whistle account
    if (!byUser && currentCoroutineContext()[SentByItself] == null) return withContext(SentByItself()) { resend(messageId, claimFrom, skipIfHeld, byUser) }
    val existing = messageDao.getMessageById(messageId) ?: return null
    val conversation = conversationDao.getConversationById(existing.conversationId)
    if (conversation?.status == ConversationStatus.CLOSED.name) {
        Logger.w(TAG, "Refusing to resend into a closed conversation")
        return MessageMapper.toDomainModel(existing)
    }
    // Nothing but the open goes to a pending whistle's opener DID: the row stays as it is.
    if (isPendingWhistle(existing.conversationId)) {
        Logger.w(TAG, "Refusing to resend into a whistle that is still pending")
        return MessageMapper.toDomainModel(existing)
    }
    if (existing.status == MessageStatus.FAILED.name &&
        outgoingAttachments.hasItems(messageId) &&
        outgoingAttachments.replayOf(messageId) == OutboxReplay.EXPIRED
    ) {
        return resendAsNew(messageId)
    }
    val sending = MessageMapper.toDomainModel(existing).copy(status = MessageStatus.SENDING)

    // A send of a message written earlier: the receiver files it at its own time. Not the user's
    // Retry, which may come days later: filed that far back, it would land out of view
    var expired = false
    val sent = withContext(if (byUser) EmptyCoroutineContext else WrittenEarlier()) {
        tracked(messageId) { holders ->
            if (skipIfHeld && holders > 1) return@tracked getMessage(messageId)
            val claimed = try {
                messageDao.transitionStatus(messageId, claimFrom, MessageStatus.SENDING.name) > 0
            } catch (e: CancellationException) {
                // Room can commit the claim and still resume this coroutine with the cancellation,
                // which would leave the row in SENDING with nothing coming to settle it. The settle
                // is a compare-and-set, so it also holds when the claim never reached the database.
                withContext(NonCancellable) { markFailed(sending) }
                throw e
            }

            when {
                !claimed -> getMessage(messageId)
                !outgoingAttachments.hasItems(messageId) -> dispatch(sending)
                else -> when (outgoingAttachments.resumeClaimed(messageId)) {
                    ResendStep.DISPATCH -> dispatch(sending, Payload.ATTACHMENTS)
                    ResendStep.TRANSFER -> getMessage(messageId)
                    ResendStep.EXPIRED -> {
                        expired = true
                        markFailed(sending)
                    }
                }
            }
        }
    }
    // Its upload lapsed while it waited for the other side: it goes again as a new one
    return if (expired && existing.status == MessageStatus.SENDING.name) resendAsNew(messageId) else sent
}

/**
 * Sends [messageId], an attachment message past its replay window, again as a new message in
 * its place ([OutgoingAttachments.resendAsNew], `docs/protocols/attachments.md`, "Lifetimes"), and moves its
 * conversation to the new message's time, as any new message does.
 *
 * @return the new message, or, when none was created, [messageId]'s as stored, or null once it is gone
 */
internal suspend fun MessageRepositoryImpl.resendAsNew(messageId: String): Message? {
    val replacementId = outgoingAttachments.resendAsNew(messageId) ?: return getMessage(messageId)
    val replacement = getMessage(replacementId) ?: return null
    conversationDao.updateTimestamp(replacement.conversationId, replacement.timestamp, clock())
    return replacement
}

/**
 * Sends [messageId], a group message that reached somebody, again to its `FAILED` recipients
 * who are members now (`docs/protocols/groups.md`, "Reliability"), through the send queue and the fan-out a first
 * send takes, under the same id: a recipient who already has it drops the duplicate.
 *
 * The message keeps its status, `SENT` or `DELIVERED`; only the recipient rows move. Each one
 * is claimed `FAILED → SENDING` by compare-and-set, so two replays never send a recipient the
 * same copy, and a recipient whose receipt landed first is not sent it again.
 *
 * As in [resend], only the user's Retry ([byUser]) goes without the time the message was written.
 */
internal suspend fun MessageRepositoryImpl.resendFailedRecipients(messageId: String, byUser: Boolean = false): Boolean? {
    val existing = messageDao.getMessageById(messageId) ?: return null
    if (existing.status !in REPLAY_TO_FAILED_RECIPIENTS_OF) return null
    val conversation = conversationDao.getConversationById(existing.conversationId) ?: return null
    if (conversation.type != ConversationType.GROUP.name && conversation.type != ConversationType.DIRECT.name) return null
    if (conversation.status == ConversationStatus.CLOSED.name) {
        Logger.w(TAG, "Refusing to resend into a closed conversation")
        return null
    }
    if (!owesFailedRecipients(existing.id, conversation)) return null

    val withItems = outgoingAttachments.hasItems(messageId)
    // A view-once message whose item was consumed has nothing left to send: its text is blank
    if (existing.viewOnce && !withItems) return null
    val payload = if (withItems) Payload.ATTACHMENTS else Payload.TEXT
    withContext(NoRateLimitHold() + if (byUser) EmptyCoroutineContext else WrittenEarlier()) {
        tracked(messageId) {
            dispatch(MessageMapper.toDomainModel(existing), payload, toFailedRecipients = true)
        }
    }
    return !owesFailedRecipients(existing.id, conversation)
}

/** Whether [messageId] has a `FAILED` recipient row whose recipient is a member of [conversation] now, or a device of one. */
private suspend fun MessageRepositoryImpl.owesFailedRecipients(messageId: String, conversation: ConversationEntity): Boolean {
    val failed = messageDao.getRecipients(messageId).filter { it.status == MessageRecipientStatus.FAILED.name }
    if (failed.isEmpty()) return false
    val roots = if (conversation.type == ConversationType.GROUP.name) {
        groupRepository.getOtherMemberDids(conversation.id)
    } else {
        ConversationMapper.toDomainModel(conversation).participants.filter { !it.isCurrentUser }.map { it.userId }
    }
    val members = devices.fanOut(roots).keys
    return failed.any { it.recipientDid in members }
}

internal suspend fun MessageRepositoryImpl.failedMessages(): List<Message> {
    // The DAO queries are newest-first; the outbox replays in the order the user wrote them.
    // The first is disjoint from the others, which list SENT and DELIVERED messages only.
    val directOwing = messageDao.getDirectMessagesWithFailedRecipients().filter { row ->
        conversationDao.getConversationById(row.conversationId)?.let { owesFailedRecipients(row.id, it) } == true
    }
    val failed = (messageDao.getFailedMessages() + messageDao.getMessagesWithFailedRecipients() + directOwing).sortedBy { it.timestamp }
    // A row of a whistle that is not closed is not the outbox's: it goes on the whistle's link, and
    // the outbox runs when the main socket connects, which must not dial a whistle's link. Before
    // the accept nothing may be sent at all, so listing it would only spend its retry budget; the
    // flush at the accept sends it, and after it the user's resend does.
    val whistles = failed.map { it.conversationId }.distinct().filter { isLiveWhistle(it) }.toSet()
    return MessageMapper.toDomainModels(failed.filter { it.conversationId !in whistles })
}
