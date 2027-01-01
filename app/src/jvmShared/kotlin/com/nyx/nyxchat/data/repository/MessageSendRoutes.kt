package com.nyx.nyxchat.data.repository

import com.nyx.nyxchat.constants.AppConstants
import com.nyx.nyxchat.data.local.database.entity.MessageRecipientEntity
import com.nyx.nyxchat.data.local.database.entity.MessageRecipientStatus
import com.nyx.nyxchat.data.navia.NaviaClosedException
import com.nyx.nyxchat.data.ratchet.RatchetNoSessionException
import com.nyx.nyxchat.data.repository.MessageRepositoryImpl.Companion.RECIPIENT_RESEND_FROM
import com.nyx.nyxchat.data.repository.MessageRepositoryImpl.Companion.RECIPIENT_SETTLE_FROM
import com.nyx.nyxchat.data.repository.MessageRepositoryImpl.Companion.TAG
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.model.Message
import com.nyx.nyxchat.domain.model.MessageStatus
import com.nyx.nyxchat.domain.model.RoutedFrame
import com.nyx.nyxchat.domain.pay.MarkKind
import com.nyx.nyxchat.domain.websocket.model.AckResult
import com.nyx.nyxchat.domain.websocket.model.NackCode
import com.nyx.nyxchat.utils.logging.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext

// The three ways MessageRepositoryImpl sends one message: to a whistle account, to a peer, and as a
// group fan-out.

/**
 * Sends a message of an accepted whistle on the whistle's own link, never on the main socket
 * (`docs/protocols/whistles.md`, "Transport: one socket over Tor per whistle"). A send never waits for Tor: with the link not
 * authenticated nothing is packed, the link is woken, and the row stays `SENDING`; the link sends
 * the queue ([flushWhistleQueue]) once it is up, so the order the user wrote is kept.
 *
 * An attachment message goes the same way once its items are uploaded: its blobs went by the
 * whistle lane, over the account's link and Tor (`docs/protocols/attachments.md`), and only the
 * descriptor is sent here.
 */
internal suspend fun MessageRepositoryImpl.sendToWhistle(message: Message, conversation: Conversation, payload: Payload): Message {
    val own = conversation.participants.firstOrNull { it.isCurrentUser }
    val peer = conversation.participants.firstOrNull { !it.isCurrentUser }
    if (own == null || peer == null) {
        Logger.e(TAG, "Participant information missing")
        return markFailed(message)
    }
    val envelope = when (payload) {
        Payload.TEXT -> chatEnvelope(message)
        // The descriptor of items the whistle lane uploaded: it goes on the account's link like a text
        Payload.ATTACHMENTS -> {
            val attachments = attachmentPayloadOf(message, listOf(peer.userId), conversation.type) ?: return markFailed(message)
            attachmentEnvelope(message, attachments)
        }
    }
    // A build the mediator refuses forwards from sends nothing: the row stays SENDING
    if (heldForUpdate(message)) return message
    var answer = try {
        sendOnWire(own.userId, peer.userId, envelope)
    } catch (e: CancellationException) {
        throw e
    } catch (e: RatchetNoSessionException) {
        // No Olm session with the thread yet: the row stays SENDING, and the session's arrival sends it
        Logger.w(TAG, "Message waits for an Olm session with its recipient")
        return leaveWaiting(message)
    } catch (e: Exception) {
        Logger.e(TAG, "Whistle send failed: ${e.javaClass.simpleName}")
        return markFailed(message)
    }
    // The mediator wants a mark on the peer: fund it once and send once more, as the main path does. The mark rides on the
    // mailbox's own link; a whistle account is no DID to name on the main socket, so only a mailbox is passed as the own DID.
    if (answer is AckResult.Nacked && answer.code == NackCode.PAYMENT_REQUIRED) {
        val ownMailbox = own.userId.takeIf { naviaManager.isMailboxDidIfOpen(it) }
        // A whistle thread is no DID to name on the main socket: only a mailbox funds, anything else is a refusal
        val funded = ownMailbox?.let { pay.fund(listOf(peer.userId), MarkKind.IN, it, group = false) }
        if (funded != null && peer.userId in funded.funded) {
            answer = try {
                sendOnWire(own.userId, peer.userId, envelope)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.e(TAG, "Whistle send failed: ${e.javaClass.simpleName}")
                return markFailed(message)
            }
        }
    }
    return when (answer) {
        is AckResult.Acked -> {
            // The receipts owed to this peer ride right behind the message, as on the main path
            if (conversation.type == ConversationType.DIRECT) {
                receipts.releaseBehind(conversation.id, peer.userId)
                followers.get().releaseBehind(peer.userId)
                // A direct chat on a mailbox is a chat of the account like any other: the peer's linked devices get a copy on the mailbox link, and our own are told
                copyOnMailbox(own.userId, peer.userId, envelope)
                syncSent(conversation.id, envelope, message)
            }
            settle(message, MessageStatus.SENT)
        }
        // Nothing was written, or the answer did not come: the row stays queued for the link,
        // which sends it again once it is authenticated
        is AckResult.NotConnected, is AckResult.TimedOut, is AckResult.Failed -> {
            Logger.i(TAG, "Message queued: the whistle link is not up (${answer.javaClass.simpleName})")
            message
        }
        is AckResult.Nacked -> when {
            answer.code == NackCode.UPDATE_REQUIRED -> message
            // Never told: see `sendToPeer`
            answer.code == NackCode.GONE && conversation.type == ConversationType.DIRECT -> {
                syncSent(conversation.id, envelope, message)
                settle(message, MessageStatus.SENT)
            }
            else -> markFailed(message)
        }
    }
}

/** The copy of [envelope] for each linked device of the peer [root], on the mailbox [own]'s link; one that cannot go is left, as the device has the state from its sync. */
private suspend fun MessageRepositoryImpl.copyOnMailbox(own: String, root: String, envelope: String) {
    for (device in devices.linkedOf(root)) {
        try {
            val answer = sendOnWire(own, device, envelope)
            if (answer is AckResult.Nacked && answer.closed) devices.closed(device)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.w(TAG, "A mailbox copy did not reach a linked device: ${e.javaClass.simpleName}")
        }
    }
}

private suspend fun MessageRepositoryImpl.sendOnWire(own: String, peer: String, envelope: String): AckResult = whistleWire.send(own, peer, envelope, openNavia = true)

/**
 * Whether [did], one of ours, is an account of its own socket (a whistle or a mailbox), whose frames
 * never go on the main socket. A closed Navia cannot tell; the main path then opens it or refuses.
 */
internal suspend fun MessageRepositoryImpl.ownsSocket(did: String): Boolean = try {
    whistleWire.carries(did)
} catch (e: NaviaClosedException) {
    false
}

/**
 * Sends a 1:1 message over the pairwise channel the conversation already carries.
 */
internal suspend fun MessageRepositoryImpl.sendToPeer(
    message: Message,
    conversation: Conversation,
    arrivedOffline: Boolean,
    payload: Payload,
    toFailedRecipients: Boolean = false,
): Message {
    val senderParticipant = conversation.participants.firstOrNull { it.isCurrentUser }
    val recipientParticipant = conversation.participants.firstOrNull { !it.isCurrentUser }

    if (senderParticipant == null || recipientParticipant == null) {
        Logger.e(TAG, "Participant information missing")
        return markFailed(message)
    }

    // A peer with linked devices is sent the group way: one copy and one recipient row per device (protocol 2.7)
    if (devices.linkedOf(recipientParticipant.userId).isNotEmpty()) {
        return fanOut(message, senderParticipant.userId, listOf(recipientParticipant.userId), conversation.type, arrivedOffline, payload, toFailedRecipients)
    }
    if (toFailedRecipients) return message

    val envelope = when (payload) {
        Payload.TEXT -> chatEnvelope(message)
        Payload.ATTACHMENTS -> {
            val attachments = attachmentPayloadOf(message, listOf(recipientParticipant.userId), conversation.type) ?: return markFailed(message)
            attachmentEnvelope(message, attachments)
        }
    }

    // Checked before packing, the way the group path does it: encryption we cannot send is
    // wasted work, and on a replayed backlog it is wasted once per queued message. A socket
    // that is re-authenticating gets a bounded wait (see [readyForWire]); one still down
    // after it holds a first send `SENDING` for the connection ([holdOrFail]) and leaves a replay `FAILED`.
    when (readyForWire(message, arrivedOffline, senderParticipant.userId)) {
        WireReadiness.READY -> Unit
        WireReadiness.BEHIND_FAILED -> return markFailed(message)
        WireReadiness.NOT_CONNECTED -> return holdOrFail(message)
    }

    // A build the mediator refuses forwards from sends nothing: the row stays SENDING, as it
    // does for a pending whistle, and goes out after the update
    if (heldForUpdate(message)) return message

    // Pack message using Navia DIDComm. The envelope is built explicitly rather than handing
    // `packRouted` the raw text: it parses whatever it is given as JSON when it can, so a
    // user whose message happens to look like JSON would otherwise control the DIDComm `type`
    // and `id` of their own message. Pinning `id` also stops the recipient from filing the
    // message under a fresh random id that no longer matches ours.
    val pack: suspend () -> RoutedFrame = {
        naviaManager.packRouted(
            message = envelope,
            from = senderParticipant.userId,
            to = recipientParticipant.userId,
        )
    }
    val routed = try {
        pack()
    } catch (e: RatchetNoSessionException) {
        // No Olm session with the peer yet: the row stays SENDING, the stale sweep leaves it
        // alone, and the session's arrival sends it ([flushAwaitingSession])
        Logger.w(TAG, "Message waits for an Olm session with its recipient")
        return leaveWaiting(message)
    }

    // Backup is best-effort: a storage failure must not present as a send failure. A
    // descriptor is never backed up: its copy is encrypted to the recipient, so this device has
    // no use for a key-bearing copy in the Navia store (`docs/protocols/attachments.md`, "On the device" step 4).
    // A message the sweep deleted while it waited is not sent, nor backed up
    if (isGone(message)) return message
    if (payload == Payload.TEXT) backUpPackedMessage(message.id, routed.frame)

    return try {
        // SENT means the mediator queued the forward: its ACK of the forward's id, not a write
        // to the socket. A NACK is a refusal, never SENT.
        val wire = sendConfirmed(listOf(recipientParticipant.userId to routed), "WebSocket send failed", repack = { pack() }, payment = Payment({ it }, senderParticipant.userId, group = false))
        when {
            wire.held -> message
            // The contact closed the account. The message reads as sent, as one to a contact who
            // never opens the app does: that they are gone is theirs to tell
            wire.acked.isEmpty() && wire.gone -> {
                syncSent(conversation.id, envelope, message)
                settle(message, MessageStatus.SENT)
            }
            wire.acked.isEmpty() -> markFailed(message)
            else -> {
                // The receipts owed to this peer ride right behind the message
                receipts.releaseBehind(conversation.id, recipientParticipant.userId)
                followers.get().releaseBehind(recipientParticipant.userId)
                syncSent(conversation.id, envelope, message)
                settle(message, MessageStatus.SENT)
            }
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Logger.e(TAG, "WebSocket send failed: ${e.javaClass.simpleName}")
        markFailed(message)
    }
}

/**
 * Fans a group message out to every other member, one packed copy per recipient.
 *
 * DIDComm is pairwise, so a group message is N separate encryptions from our group DID to
 * each member's group DID — there is no group key. All copies carry the same message id so
 * every member's device files the same message rather than N unrelated ones.
 *
 * Each recipient has a row in `message_recipients` (`docs/protocols/groups.md`, "Reliability"), written `SENDING`
 * before the first copy leaves ([claimRecipients]). A copy the socket takes moves its row to
 * `SENT`, and every row the attempt leaves in `SENDING` ends `FAILED`; each move is a
 * compare-and-set, so a row a `delivered` receipt moved to `DELIVERED` meanwhile stays there.
 *
 * A partial delivery still counts as SENT: the message is on its way to at least one member,
 * and marking it FAILED would invite the user to resend it to everyone who already has it.
 * Only a total failure is FAILED. The members who missed it are owed a replay: the outbox
 * sends the message again to its `FAILED` recipients who are still members, with
 * [toFailedRecipients] set, and the message's own status stays where it is.
 */
internal suspend fun MessageRepositoryImpl.sendToGroup(message: Message, arrivedOffline: Boolean, payload: Payload, toFailedRecipients: Boolean): Message {
    val ourGroupDid = groupRepository.getOurGroupDid(message.conversationId)
    if (ourGroupDid == null) {
        Logger.e(TAG, "No group DID for this conversation - not a member")
        return markFailed(message)
    }

    val memberDids = membersWhenWritten(message.conversationId, message.timestamp)
    if (memberDids.isEmpty()) {
        // A group whose invitees have not answered yet: the message waits `SENDING` and goes out when one invited by then joins ([sendGroupQueue])
        if (groupRepository.hasPendingInvites(message.conversationId, message.timestamp)) {
            Logger.w(TAG, "Group has no member yet; the message waits for the first to join")
            return leaveWaiting(message)
        }
        Logger.e(TAG, "Group has no other members to deliver to")
        return markFailed(message)
    }
    return fanOut(message, ourGroupDid, memberDids, ConversationType.GROUP, arrivedOffline, payload, toFailedRecipients)
}

/**
 * The members of [groupId] a message written at [writtenAt] goes to: the current ones, less those
 * who joined after it other than through an invite of ours that was out by then. A send that comes
 * later, a held message, a replay or a Retry, never hands the history to somebody it was not
 * written for.
 */
internal suspend fun MessageRepositoryImpl.membersWhenWritten(groupId: String, writtenAt: Long): List<String> {
    val joinedLater = groupRepository.getMembersJoinedAfter(groupId, writtenAt).toSet()
    return groupRepository.getOtherMemberDids(groupId).filter { it !in joinedLater }
}

/**
 * The fan-out of [sendToGroup], for any set of peers: [roots] are the members of a group, or the one peer of a
 * direct chat that has linked devices, and a copy goes to each root and to each of its linked devices, from
 * [ourDid]. A device is a recipient like a member: its own row, its own session, its own `SENT`.
 */
private suspend fun MessageRepositoryImpl.fanOut(
    message: Message,
    ourDid: String,
    roots: List<String>,
    conversationType: ConversationType,
    arrivedOffline: Boolean,
    payload: Payload,
    toFailedRecipients: Boolean,
): Message {
    // Before the first copy is packed: the same bounded wait as the 1:1 path.
    when (readyForWire(message, arrivedOffline, ourDid)) {
        WireReadiness.READY -> Unit
        WireReadiness.BEHIND_FAILED -> return markFailed(message)
        WireReadiness.NOT_CONNECTED -> return holdOrFail(message)
    }

    // As on the 1:1 path: nothing is sent while the mediator refuses this build
    if (heldForUpdate(message)) return message

    // Pin the message id so every recipient files this under the same id we do. An attachment
    // message goes to each member that can take its descriptor, and as the protocol fallback text
    // to every other one, under the same id; neither is backed up. The payload is built for
    // every current member, a replay to some of them included, so each one gets what a first
    // send would have given them.
    val rootOf = devices.fanOut(roots)
    val memberDids = rootOf.keys.toList()
    val envelopeFor: (String) -> String = when (payload) {
        Payload.TEXT -> {
            val envelope = chatEnvelope(message)
            val same: (String) -> String = { envelope }
            same
        }
        Payload.ATTACHMENTS -> {
            val attachments = attachmentPayloadOf(message, roots, conversationType) ?: return markFailed(message)
            val descriptor = attachmentEnvelope(message, attachments)
            val fallback = chatEnvelope(message.copy(content = attachments.fallbackText))
            val byMember: (String) -> String = { recipientDid -> if ((rootOf[recipientDid] ?: recipientDid) in attachments.descriptorRecipients) descriptor else fallback }
            byMember
        }
    }
    val backUp = payload == Payload.TEXT

    // The claim sits inside the try: Room can commit a claimed row and still resume with a
    // cancellation, and the finally fails every row the attempt left in SENDING
    var recipientDids: List<String> = emptyList()
    var held = false
    val delivered = try {
        recipientDids = claimRecipients(message.id, memberDids, toFailedRecipients)
        val outcome = sendCopies(message, envelopeFor, backUp, ourDid, recipientDids, group = conversationType == ConversationType.GROUP)
        held = outcome.held
        outcome.delivered
    } finally {
        // A copy that failed to pack, that the mediator refused or did not answer, or that an
        // exception or a cancellation cut short. NonCancellable for the reason dispatch settles
        // that way. A fan-out the mediator held for an update leaves its rows as they are.
        if (!held) withContext(NonCancellable) { messageDao.failSendingRecipients(message.id, clock()) }
    }

    // The mediator refused this build: the message and the copies still owed stay SENDING
    if (held) return getMessage(message.id) ?: message

    if (toFailedRecipients) {
        if (delivered < recipientDids.size) {
            Logger.w(TAG, "Group message replay reached $delivered of ${recipientDids.size} recipient(s)")
        }
        // A replay that reached somebody is the first the other devices hear of a message whose first attempt reached nobody; they file it once
        if (delivered > 0) syncSent(message.conversationId, envelopeFor(memberDids.first()), message)
        // The message reached somebody before this replay, so its status stays as it is
        return getMessage(message.id) ?: message
    }

    // A recipient an earlier attempt reached counts as well as one this attempt reached
    val rows = messageDao.getRecipients(message.id)
    val reachedEarlier = rows.any { it.status == MessageRecipientStatus.SENT.name || it.status == MessageRecipientStatus.DELIVERED.name }
    if (delivered == 0 && !reachedEarlier) {
        // Copies waiting for a session are not a failure: the message stays SENDING until they go
        if (rows.any { it.status == MessageRecipientStatus.AWAITING_SESSION.name }) return leaveWaiting(message)
        // Everyone it was for has closed their account: never told, as in `sendToPeer`
        if (rows.isNotEmpty() && rows.all { it.status == MessageRecipientStatus.GONE.name }) {
            memberDids.firstOrNull()?.let { syncSent(message.conversationId, envelopeFor(it), message) }
            return settle(message, MessageStatus.SENT)
        }
        Logger.e(TAG, "Group message reached none of ${recipientDids.size} recipient(s)")
        return markFailed(message)
    }

    if (delivered < recipientDids.size) {
        Logger.w(TAG, "Group message reached $delivered of ${recipientDids.size} recipient(s)")
    }

    // A member whose receipt reached a FAILED message already confirmed it, and the first
    // member to confirm is what turns a group message DELIVERED
    val confirmed = rows.any { it.status == MessageRecipientStatus.DELIVERED.name }
    syncSent(message.conversationId, envelopeFor(memberDids.first()), message)
    return settle(message, if (confirmed) MessageStatus.DELIVERED else MessageStatus.SENT)
}

/**
 * Picks who this attempt sends [messageId] to among the current members [memberDids], and
 * moves each one's recipient row to `SENDING` before any copy leaves.
 *
 * A message with no rows yet, on its first attempt or sent before v11, goes to every member,
 * each written a row in `SENDING`. A message that has rows goes only to its `FAILED`
 * recipients who are members now, each claimed `FAILED → SENDING` by compare-and-set: a
 * recipient who left keeps their `FAILED` row, a member who joined after the message has no
 * row and is not sent it, and a row a receipt moved to `DELIVERED` first is not claimed. With
 * [onlyFailed] (a replay of a message that reached somebody) a message without rows goes to
 * nobody.
 *
 * @return the recipients claimed, in member order
 */
internal suspend fun MessageRepositoryImpl.claimRecipients(messageId: String, memberDids: List<String>, onlyFailed: Boolean): List<String> {
    val now = clock()
    val rows = messageDao.getRecipients(messageId)
    if (rows.isEmpty() && !onlyFailed) {
        messageDao.insertRecipients(
            memberDids.map { recipientDid ->
                MessageRecipientEntity(
                    messageId = messageId,
                    recipientDid = recipientDid,
                    status = MessageRecipientStatus.SENDING.name,
                    updatedAt = now,
                )
            },
        )
        return memberDids
    }

    val failed = rows.filter { it.status == MessageRecipientStatus.FAILED.name }.mapTo(HashSet()) { it.recipientDid }
    return memberDids.filter { recipientDid ->
        recipientDid in failed &&
            messageDao.transitionRecipientStatus(messageId, recipientDid, RECIPIENT_RESEND_FROM, MessageRecipientStatus.SENDING.name, now) > 0
    }
}

/** Moves [recipientDid]'s row of [messageId] `SENDING → SENT` once the socket took its copy. */
internal suspend fun MessageRepositoryImpl.recipientSent(messageId: String, recipientDid: String) {
    messageDao.transitionRecipientStatus(
        messageId = messageId,
        recipientDid = recipientDid,
        from = RECIPIENT_SETTLE_FROM,
        to = MessageRecipientStatus.SENT.name,
        now = clock(),
    )
}

/** Moves [recipientDid]'s row of [messageId] `SENDING → GONE` once the mediator answered `gone`: no replay claims it. */
internal suspend fun MessageRepositoryImpl.recipientGone(messageId: String, recipientDid: String) {
    messageDao.transitionRecipientStatus(
        messageId = messageId,
        recipientDid = recipientDid,
        from = RECIPIENT_SETTLE_FROM,
        to = MessageRecipientStatus.GONE.name,
        now = clock(),
    )
}

/** What one group fan-out did: [delivered] copies the mediator queued, and whether it [held] the rest for an update. */
internal class FanOut(val delivered: Int, val held: Boolean)

/**
 * The group fan-out: the members in chunks of [AppConstants.Mediator.FAN_OUT_CHUNK_SIZE], each
 * chunk's copies packed and written together. A copy that fails to pack is left out of its chunk.
 * Each copy's recipient row goes `SENDING → SENT` when the mediator ACKs that copy, and stays
 * `SENDING` for the caller to fail when it does not.
 *
 * A chunk the mediator refuses with `update_required` ends the fan-out, since every later copy
 * would be refused the same way.
 */
internal suspend fun MessageRepositoryImpl.sendCopies(
    message: Message,
    envelopeFor: (String) -> String,
    backUp: Boolean,
    ourGroupDid: String,
    recipientDids: List<String>,
    group: Boolean = true,
): FanOut {
    var delivered = 0
    var backedUp = !backUp

    val packCopy: suspend (String) -> RoutedFrame? = { recipientDid ->
        try {
            naviaManager.packRouted(message = envelopeFor(recipientDid), from = ourGroupDid, to = recipientDid)
        } catch (e: CancellationException) {
            throw e
        } catch (e: RatchetNoSessionException) {
            // The copy waits for a session with this member: its row is not failed and spends no retry
            messageDao.transitionRecipientStatus(message.id, recipientDid, RECIPIENT_SETTLE_FROM, MessageRecipientStatus.AWAITING_SESSION.name, clock())
            null
        } catch (e: Exception) {
            Logger.e(TAG, "Failed to pack a group message copy: ${e.javaClass.simpleName}")
            null
        }
    }

    for (chunk in recipientDids.chunked(AppConstants.Mediator.FAN_OUT_CHUNK_SIZE)) {
        // Each copy with the recipient it is for, so the copies the mediator took name their rows
        val packChunk: suspend () -> List<Pair<String, RoutedFrame>> = {
            chunk.mapNotNull { recipientDid -> packCopy(recipientDid)?.let { recipientDid to it } }
        }
        val copies = packChunk()
        if (copies.isEmpty()) continue
        if (isGone(message)) break

        // One backup copy is enough: the plaintext is identical across recipients, and the
        // Navia store is keyed by message id.
        if (!backedUp) {
            backedUp = true
            backUpPackedMessage(message.id, copies.first().second.frame)
        }

        val wire = sendConfirmed(copies, "Failed to send a group message copy", packCopy, Payment({ it }, ourGroupDid, group), onGone = { recipientDid -> recipientGone(message.id, recipientDid) }) { recipientDid -> recipientSent(message.id, recipientDid) }
        delivered += wire.acked.size
        wire.acked.forEach {
            receipts.releaseBehind(message.conversationId, it)
            followers.get().releaseBehind(it)
        }
        if (wire.acked.size < copies.size && !wire.held) {
            Logger.e(TAG, "The mediator took ${wire.acked.size} of ${copies.size} copies of a group message")
        }
        if (wire.held) return FanOut(delivered, held = true)
    }
    return FanOut(delivered, held = false)
}

/** What a send puts on the wire. */
internal enum class Payload {
    /** The text in the message's `content`. */
    TEXT,

    /** The descriptor of the message's uploaded items (`docs/protocols/attachments.md`, "On the device" step 4). */
    ATTACHMENTS,
}
