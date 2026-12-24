package com.nyx.nyxchat.data.repository

import com.nyx.nyxchat.data.local.database.entity.ChatDeleteOutboxEntity
import com.nyx.nyxchat.data.local.database.entity.ConversationEntity
import com.nyx.nyxchat.data.local.database.mapper.ConversationMapper
import com.nyx.nyxchat.data.navia.NaviaClosedException
import com.nyx.nyxchat.domain.control.SystemLineCodec
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.utils.logging.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext

// How MessageRepositoryImpl finds, merges and deletes conversations.

internal suspend fun MessageRepositoryImpl.pendingDirectWith(peerDid: String): List<Conversation> {
    // A blank DID would turn the LIKE into '%%' and match every DIRECT row.
    if (peerDid.isBlank()) return emptyList()

    // The SQL restricts to DIRECT and pattern matches the serialized participants, which also
    // carry display names and our own DID. So each candidate is confirmed on the deserialized
    // participants: the peer (the participant that is not us) must be [peerDid] exactly.
    // ConversationMapper.hasParticipant is not enough here, because it matches either side.
    return conversationDao.findDirectConversationCandidates(peerDid)
        .map { ConversationMapper.toDomainModel(it) }
        .filter { conversation ->
            conversation.type == ConversationType.DIRECT &&
                conversation.status == ConversationStatus.PENDING &&
                conversation.participants.firstOrNull { !it.isCurrentUser }?.userId == peerDid
        }
}

/**
 * Removes a conversation and everything local that hangs off it.
 *
 * No leave/delete frame goes to the peers unless [forEveryone] queues a `chat-delete` for the one
 * peer of an ACTIVE direct chat. Leaving a group is its own operation with its own protocol
 * message, so a group's members keep their copies of it. The mediator gets our
 * DID's closing advertise on a connection that lists `push/1`, so the DID stops waking the
 * device (`docs/protocols/push.md`, "Advertise attributes and hints").
 *
 * A group conversation's id is the protocol `group_id`, so the member, invite and roster
 * outbox tables key off the same value and can be cleaned up here without going through
 * GroupRepository. The outbox rows go in the same transaction: a deleted group keeps no
 * member group DIDs at rest, and there is nobody left to send its roster for.
 *
 * The pay marks of the conversation's peers go too: those of the peer of a direct or whistle
 * conversation, or of every other member of a group, whose DIDs are read from the member table
 * before its rows go. A DID that another conversation or group still lists keeps its marks
 * ([peerDidsListedNowhereElse]): a second scan of the same QR code puts the same peer DID on a
 * second DIRECT row.
 *
 * The attachment files of its messages are deleted after the commit, once no row names them
 * (`docs/protocols/attachments.md`, "On the device"); the orphan sweep at the next PIN catches any that a crash leaves.
 * The picked sources of the items not yet encrypted are let go then too, so a camera
 * recording's raw file goes with them.
 */
internal suspend fun MessageRepositoryImpl.eraseConversation(conversationId: String, forEveryone: Boolean) {
    // One transaction for up to eight writes across eight tables. Without it a failure halfway
    // through strands group members whose conversation is gone, and every observing Flow sees
    // each intermediate step as a real state.
    val deleted = transaction {
        val entity = conversationDao.getConversationById(conversationId) ?: return@transaction null

        // Read before the rows that hold it go, for the closing advertise below
        val ourDid = when (entity.type) {
            ConversationType.GROUP.name -> groupMemberDao.getOurGroupDid(conversationId)
            // A placeholder, not a DID: there is nothing to advertise a close for
            ConversationType.NOTE_TO_SELF.name -> null
            else -> ConversationMapper.toDomainModel(entity).participants.firstOrNull { it.isCurrentUser }?.userId
        }

        // Read before the member rows go.
        val peerDids = if (entity.type == ConversationType.GROUP.name) {
            groupMemberDao.getOtherMemberDids(conversationId)
        } else {
            listOfNotNull(peerDidOf(entity))
        }
        val forgottenPeerDids = peerDidsListedNowhereElse(peerDids, conversationId)

        // The peer is asked to delete the chat too, from the DID it knows us by. The row keeps both
        // DIDs, because nothing of the conversation is left when the frame is sent.
        if (forEveryone && entity.type == ConversationType.DIRECT.name && entity.status == ConversationStatus.ACTIVE.name) {
            val peerDid = peerDidOf(entity)
            if (ourDid != null && peerDid != null) chatDeleteOutboxDao.enqueue(ChatDeleteOutboxEntity(ourDid, peerDid, clock()))
        }

        // Read before the attachment rows go with their messages, for deleting after the commit
        val attachmentFiles = outgoingAttachments.localFilesOf(conversationId)
        val pickedSources = outgoingAttachments.pickedSourcesOf(conversationId)

        // The `messages` foreign key already cascades. Deleting explicitly as well keeps the
        // behaviour from depending on whether foreign-key enforcement is on for this connection.
        messageDao.deleteMessagesForConversation(conversationId)

        // The contact is a projection of this conversation and is filed under its id.
        // Leaving it behind puts a row in the Contacts tab that opens a chat that is gone.
        contactDao.deleteContactById(conversationId)

        if (entity.type == ConversationType.GROUP.name) {
            groupMemberDao.deleteAllMembersForGroup(conversationId)
            groupRosterOutboxDao.clearGroup(conversationId)
            groupInviteDao.deleteInvitesForGroup(conversationId)
            groupInviteDao.deleteIncomingInvitesForGroup(conversationId)
        }

        conversationDao.deleteConversationById(conversationId)
        Erased(ourDid, attachmentFiles, pickedSources, forgottenPeerDids + listOfNotNull(ourDid))
    } ?: return
    val (ourDid, attachmentFiles, pickedSources, forgotten) = deleted
    // The ciphertext files go once no row names them any more, and so does what an item not
    // yet encrypted was to be prepared from: a camera recording's raw file too (`docs/protocols/attachments.md`, "On the device")
    outgoingAttachments.deleteLocalFiles(attachmentFiles)
    outgoingAttachments.releaseSources(pickedSources)
    // Nothing receives on the DID any more: once the delete is committed, the writer sends its
    // one closing advertise, `wake: []` (`docs/protocols/push.md`, "Advertise attributes and hints")
    // Nothing renews a mark of a chat that is gone; a mailbox that carried it is marked closing, and stays open until a chat-delete still owed from it has left
    pay.forget(forgotten)
    ourDid?.let { did ->
        // A mailbox keeps its link until the sweep has closed it, hours later
        if (closeMailbox(did)) advertiseChanged(did, endsWhistleLink = true)
    }
}

/** Hands [did] to the closing sweep when it is a mailbox; true when there is nothing left to close, which is the answer for any other DID. */
private suspend fun MessageRepositoryImpl.closeMailbox(did: String): Boolean = try {
    withContext(NonCancellable) { receiveDids.discard(did) }
} catch (e: CancellationException) {
    throw e
} catch (e: Exception) {
    Logger.w(MessageRepositoryImpl.TAG, "A mailbox was not closed with its chat (${e.javaClass.simpleName})")
    false
}

/** What [eraseConversation] read before the rows went; [forgotten] are the DIDs whose pay marks are dropped. */
private data class Erased(val ourDid: String?, val attachmentFiles: List<String>, val pickedSources: List<String>, val forgotten: List<String>)

internal suspend fun MessageRepositoryImpl.mergePendingDirect(conversationId: String, moveMessagesTo: String): Boolean {
    if (conversationId == moveMessagesTo) return false

    // One transaction, so the status checked here is still the status when the row goes: an
    // accept that activated this row in the meantime keeps it.
    val removedDid = transaction {
        val entity = conversationDao.getConversationById(conversationId)
            ?.takeIf { it.type == ConversationType.DIRECT.name && it.status == ConversationStatus.PENDING.name }
            ?: return@transaction null
        val target = conversationDao.getConversationById(moveMessagesTo)
            ?.takeIf { it.type == ConversationType.DIRECT.name }
            ?: return@transaction null
        val peer = peerDidOf(entity)
        if (peer == null || peer != peerDidOf(target)) return@transaction null

        // A message routed here before the peer's other row went ACTIVE is the peer's, so it
        // moves to that row instead of going with this one. A contact is only written once a
        // row goes ACTIVE, so there is none to move; deleting by id keeps it that way.
        //
        // Known limitation: the message's `delivered` receipt already went out when it was
        // stored, from this row's DID (sendDeliveredReceipt reads our DID off the row the
        // message was filed in). When that is not the DID the peer paired with, as after a
        // second scan of the same QR code, the peer matches the receipt to nothing and keeps
        // a single tick on the message. The move does not resend it from the live row's DID.
        messageDao.moveAttachmentsToConversation(conversationId, moveMessagesTo)
        val moved = messageDao.moveMessagesToConversation(conversationId, moveMessagesTo)
        if (moved > 0) {
            conversationDao.addMovedMessageActivity(moveMessagesTo, entity.unreadCount, entity.timestamp)
        }
        contactDao.deleteContactById(conversationId)
        conversationDao.deleteConversationById(conversationId)
        ConversationMapper.toDomainModel(entity).participants.firstOrNull { it.isCurrentUser }?.userId.orEmpty()
    } ?: return false
    // The removed row counts as deleted: its DID gets the closing advertise (`docs/protocols/push.md`, "Advertise attributes and hints")
    mediatorAuthAdvertiser.advertiseLater(removedDid)
    return true
}

internal suspend fun MessageRepositoryImpl.dropEmptyPendingDirect(conversationId: String): Boolean {
    val forgotten = transaction {
        val entity = conversationDao.getConversationById(conversationId)
            ?.takeIf { it.type == ConversationType.DIRECT.name && it.status == ConversationStatus.PENDING.name }
            ?: return@transaction null
        if (messageDao.getLatestMessageForConversation(conversationId) != null) return@transaction null
        conversationDao.deleteConversationById(conversationId)
        peerDidsListedNowhereElse(listOfNotNull(peerDidOf(entity)), conversationId)
    } ?: return false
    pay.forget(forgotten)
    return true
}

internal suspend fun MessageRepositoryImpl.foldDirect(conversationId: String, keptId: String): Boolean {
    if (conversationId == keptId) return false

    val removedDid = transaction {
        val entity = conversationDao.getConversationById(conversationId)?.takeIf(::isActiveDirect) ?: return@transaction null
        conversationDao.getConversationById(keptId)?.takeIf(::isActiveDirect) ?: return@transaction null

        moveInto(entity, keptId)
        ConversationMapper.toDomainModel(entity).participants.firstOrNull { it.isCurrentUser }?.userId.orEmpty()
    } ?: return false
    pay.forget(listOf(removedDid))
    if (closeMailbox(removedDid)) advertiseChanged(removedDid, endsWhistleLink = true)
    return true
}

/** The messages of [entity] go to [keptId], and the row and its contact are deleted. */
private suspend fun MessageRepositoryImpl.moveInto(entity: ConversationEntity, keptId: String) {
    messageDao.moveAttachmentsToConversation(entity.id, keptId)
    val moved = messageDao.moveMessagesToConversation(entity.id, keptId)
    if (moved > 0) {
        conversationDao.addMovedMessageActivity(keptId, entity.unreadCount, entity.timestamp)
    }
    contactDao.deleteContactById(entity.id)
    conversationDao.deleteConversationById(entity.id)
}

internal suspend fun MessageRepositoryImpl.mendDirect(conversationId: String, keptId: String, contactRestored: Boolean, alongside: suspend () -> Unit): Boolean {
    if (conversationId == keptId) return false

    val (old, new) = transaction {
        val fresh = conversationDao.getConversationById(conversationId)?.takeIf(::isActiveDirect) ?: return@transaction null
        val kept = conversationDao.getConversationById(keptId)?.takeIf(::isActiveDirect) ?: return@transaction null
        val old = ConversationMapper.toDomainModel(kept).didPair() ?: return@transaction null
        val new = ConversationMapper.toDomainModel(fresh).didPair() ?: return@transaction null

        messageDao.rebindSender(keptId, old.ours, new.ours)
        messageDao.rebindSender(keptId, old.peer, new.peer)
        val participants = ConversationMapper.toDomainModel(kept).participants.map { it.copy(userId = if (it.isCurrentUser) new.ours else new.peer) }
        conversationDao.updateParticipants(keptId, ConversationMapper.serializeParticipants(participants))
        conversationDao.setPairing(keptId, fresh.pairSecret, fresh.verifiedVia, fresh.verifiedAt)
        alongside()
        moveInto(fresh, keptId)
        contactDao.setDid(keptId, new.peer)
        if (contactRestored && fresh.verifiedVia == null) {
            messageDao.insertNewMessage(MessageControlOps.systemLine(keptId, SystemLineCodec.restoredContent(), clock()))
        }
        old to new
    } ?: return false
    receiveDids.bind(new.ours, keptId)
    pay.forget(listOf(old.ours, old.peer))
    if (closeMailbox(old.ours)) advertiseChanged(old.ours, endsWhistleLink = true)
    advertiseChanged(new.ours, endsWhistleLink = false)
    sync.get().chatMended(keptId)
    return true
}

private class DidPair(val ours: String, val peer: String)

private fun Conversation.didPair(): DidPair? {
    val ours = participants.firstOrNull { it.isCurrentUser }?.userId
    val peer = participants.firstOrNull { !it.isCurrentUser }?.userId
    return if (ours.isNullOrBlank() || peer.isNullOrBlank() || ours == peer) null else DidPair(ours, peer)
}

private fun isActiveDirect(entity: ConversationEntity): Boolean = entity.type == ConversationType.DIRECT.name && entity.status == ConversationStatus.ACTIVE.name

/**
 * Those of [peerDids] that no conversation other than [conversationId] lists as a participant
 * and no other group has a row for, so the delete of [conversationId] may forget what was
 * exchanged with them.
 *
 * The same peer DID can be on two rows at once: a second scan of a QR code whose first scan is
 * already ACTIVE writes a PENDING DIRECT row for the same peer, and deletes it again when its
 * INVITE cannot be sent. That delete leaves the live row's pay marks alone.
 *
 * Two reads, however many DIDs a group has, the sources `GroupRepositoryImpl.didsClaimedOutside`
 * reads. Called inside the delete's transaction, so no row can list a DID between the check
 * and the delete.
 */
private suspend fun MessageRepositoryImpl.peerDidsListedNowhereElse(peerDids: List<String>, conversationId: String): List<String> {
    if (peerDids.isEmpty()) return peerDids
    val listedElsewhere = HashSet(groupMemberDao.getGroupDidsOutside(conversationId))
    for (participantsJson in conversationDao.getParticipantsOfOtherConversations(conversationId)) {
        listedElsewhere += ConversationMapper.participantIds(participantsJson)
    }
    return peerDids.filterNot { it in listedElsewhere }
}

/** The DID of the participant on a DIRECT or WHISTLE row that is not us, or null when there is none. */
private fun MessageRepositoryImpl.peerDidOf(entity: ConversationEntity): String? = ConversationMapper.toDomainModel(entity)
    .participants
    .firstOrNull { !it.isCurrentUser }
    ?.userId
    ?.takeIf { it.isNotBlank() }

/**
 * Also asks for our DID in the conversation to be advertised again when a mute with no end starts or
 * ends, so it takes `message` out of its wake types at once and an unmute puts it back
 * (`docs/protocols/push.md`, "Advertise attributes and hints"). A timed mute is never advertised, so changing one sends nothing.
 * A whistle account is the exception: it is never advertised, so a mute there is local only.
 */
internal suspend fun MessageRepositoryImpl.muteConversation(conversationId: String, mutedUntil: Long?) {
    val before = conversationDao.getConversationById(conversationId)?.mutedUntil
    conversationDao.updateMutedUntil(conversationId, mutedUntil)
    if (changesAlwaysMute(before, mutedUntil)) readvertiseOurDidIn(conversationId)
}

/** Whether going from the mute [before] to [after] starts or ends a mute with no end, the only one that is advertised. */
internal fun changesAlwaysMute(before: Long?, after: Long?): Boolean = (before == Conversation.MUTED_ALWAYS) != (after == Conversation.MUTED_ALWAYS)

/**
 * Asks the advertise writer to advertise our DID in [conversationId] again, as the app stores
 * it when the advertise is written. Returns at once; nothing is sent on a connection without
 * `push/1`.
 */
internal suspend fun MessageRepositoryImpl.readvertiseOurDidIn(conversationId: String) {
    val entity = conversationDao.getConversationById(conversationId) ?: return
    ourDidIn(ConversationMapper.toDomainModel(entity))?.let { advertiseChanged(it, endsWhistleLink = false) }
}

/**
 * The advertise after a change to the conversation [did] belongs to, unless [did] is a whistle
 * account: that is never advertised, since the mediator would then tie it to this account. A
 * whistle's deleted conversation ends its link instead ([endsWhistleLink]). A closed Navia
 * cannot tell, and cannot advertise either, so nothing is sent.
 */
private suspend fun MessageRepositoryImpl.advertiseChanged(did: String, endsWhistleLink: Boolean) {
    val whistle = try {
        whistleWire.carries(did)
    } catch (e: NaviaClosedException) {
        return
    }
    when {
        !whistle -> mediatorAuthAdvertiser.advertiseLater(did)
        endsWhistleLink -> whistleWire.retire(did)
    }
}
