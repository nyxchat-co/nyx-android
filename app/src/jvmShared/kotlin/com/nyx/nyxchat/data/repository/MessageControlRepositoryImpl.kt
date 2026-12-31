package com.nyx.nyxchat.data.repository

import com.nyx.nyxchat.data.local.database.dao.AvatarDao
import com.nyx.nyxchat.data.local.database.dao.ContactDao
import com.nyx.nyxchat.data.local.database.dao.ConversationDao
import com.nyx.nyxchat.data.local.database.dao.GroupMemberDao
import com.nyx.nyxchat.data.local.database.dao.MessageDao
import com.nyx.nyxchat.data.local.database.entity.ConversationAvatarEntity
import com.nyx.nyxchat.data.local.database.entity.PendingOpKind
import com.nyx.nyxchat.data.local.database.mapper.ConversationMapper
import com.nyx.nyxchat.data.local.database.transaction.DatabaseTransactionRunner
import com.nyx.nyxchat.domain.chat.PinRules
import com.nyx.nyxchat.domain.control.ChatTimer
import com.nyx.nyxchat.domain.control.MessageEditFrame
import com.nyx.nyxchat.domain.control.PinFrame
import com.nyx.nyxchat.domain.control.ProfileAvatar
import com.nyx.nyxchat.domain.control.ProfileCodec
import com.nyx.nyxchat.domain.control.ProfileName
import com.nyx.nyxchat.domain.control.ReactionFrame
import com.nyx.nyxchat.domain.control.Revisions
import com.nyx.nyxchat.domain.control.SystemLineCodec
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.model.MessageStatus
import com.nyx.nyxchat.domain.repository.ControlOutcome
import com.nyx.nyxchat.domain.repository.MessageControlRepository
import javax.inject.Inject
import javax.inject.Singleton

/**
 * [MessageControlRepository] over Room. The writes themselves are [MessageControlOps], shared with
 * the transactions that store a message and apply what waited for it.
 *
 * A frame whose target is stored is applied if the target is in the frame's conversation. One whose
 * target is not stored is dropped when a tombstone names it (the message was deleted or expired
 * here, and stays gone) and parked otherwise.
 */
@Singleton
class MessageControlRepositoryImpl internal constructor(
    private val messageDao: MessageDao,
    private val conversationDao: ConversationDao,
    private val contactDao: ContactDao,
    private val groupMemberDao: GroupMemberDao,
    private val avatarDao: AvatarDao,
    private val transaction: DatabaseTransactionRunner,
    private val clock: () -> Long,
) : MessageControlRepository {

    @Inject
    constructor(
        messageDao: MessageDao,
        conversationDao: ConversationDao,
        contactDao: ContactDao,
        groupMemberDao: GroupMemberDao,
        avatarDao: AvatarDao,
        transaction: DatabaseTransactionRunner,
    ) : this(messageDao, conversationDao, contactDao, groupMemberDao, avatarDao, transaction, System::currentTimeMillis)

    override suspend fun applyChatTimer(conversationId: String, byDid: String, timer: ChatTimer, receivedAt: Long?): Boolean = transaction {
        MessageControlOps.adoptTimer(messageDao, conversationDao, conversationId, timer, byDid, lineAt = receivedAt ?: clock())
    }

    override suspend fun applyPeerName(conversationId: String, peerDid: String, name: ProfileName, receivedAt: Long?): Boolean = transaction {
        val conversation = conversationDao.getConversationById(conversationId)?.takeIf { it.type == ConversationType.DIRECT.name } ?: return@transaction false
        val was = ConversationMapper.toDomainModel(conversation).participants.firstOrNull { it.userId == peerDid && !it.isCurrentUser }?.displayName
            ?: return@transaction false
        if (!replaces(name.rev, conversation.nameRev)) return@transaction false

        conversationDao.setNameRev(conversationId, name.rev)
        contactDao.setDisplayName(conversationId, name.value)
        if (was != name.value) {
            MessageControlOps.renameParticipant(conversationDao, conversation, peerDid, name.value)
            messageDao.insertNewMessage(MessageControlOps.systemLine(conversationId, SystemLineCodec.nameContent(peerDid, was, name.value), receivedAt ?: clock()))
        }
        true
    }

    override suspend fun applyDeviceRestored(conversationId: String) = transaction {
        conversationDao.clearVerified(conversationId)
        messageDao.insertNewMessage(MessageControlOps.systemLine(conversationId, SystemLineCodec.restoredContent(), clock()))
    }

    override suspend fun applyMemberName(groupId: String, memberDid: String, name: ProfileName): Boolean = transaction {
        val member = groupMemberDao.getMember(groupId, memberDid)?.takeIf { !it.isSelf && it.leftAt == null } ?: return@transaction false
        if (!replaces(name.rev, member.nameRev)) return@transaction false

        groupMemberDao.setMemberName(groupId, memberDid, name.value, name.rev)
        conversationDao.getConversationById(groupId)?.let { MessageControlOps.renameParticipant(conversationDao, it, memberDid, name.value) }
        true
    }

    override suspend fun applyGroupName(groupId: String, byDid: String, name: ProfileName, receivedAt: Long?): Boolean = transaction {
        val conversation = conversationDao.getConversationById(groupId)?.takeIf { it.type == ConversationType.GROUP.name } ?: return@transaction false
        if (groupMemberDao.getAdminDid(groupId) != byDid || !replaces(name.rev, conversation.nameRev)) return@transaction false

        conversationDao.setGroupName(groupId, name.value, name.rev)
        if (conversation.displayName != name.value) {
            messageDao.insertNewMessage(MessageControlOps.systemLine(groupId, SystemLineCodec.groupNameContent(byDid, name.value), receivedAt ?: clock()))
        }
        true
    }

    override suspend fun hasGroupCreator(groupId: String): Boolean = groupMemberDao.getAdminDid(groupId) != null

    override suspend fun applyPeerAvatar(conversationId: String, avatar: ProfileAvatar): Boolean = transaction {
        val conversation = conversationDao.getConversationById(conversationId)?.takeIf { it.type == ConversationType.DIRECT.name } ?: return@transaction false
        if (!replaces(avatar.rev, conversation.avatarRev)) return@transaction false

        storeAvatar(conversationId, avatar)
        true
    }

    override suspend fun applyGroupAvatar(groupId: String, byDid: String, avatar: ProfileAvatar, receivedAt: Long?): Boolean = transaction {
        val conversation = conversationDao.getConversationById(groupId)?.takeIf { it.type == ConversationType.GROUP.name } ?: return@transaction false
        if (groupMemberDao.getAdminDid(groupId) != byDid || !replaces(avatar.rev, conversation.avatarRev)) return@transaction false

        storeAvatar(groupId, avatar)
        messageDao.insertNewMessage(MessageControlOps.systemLine(groupId, SystemLineCodec.groupPictureContent(byDid), receivedAt ?: clock()))
        true
    }

    /** Replaces the picture [conversationId] holds with [avatar]'s, or deletes it when [avatar] has none, and records the revision. */
    private suspend fun storeAvatar(conversationId: String, avatar: ProfileAvatar) {
        val jpeg = avatar.jpeg
        if (jpeg == null) avatarDao.delete(conversationId) else avatarDao.put(ConversationAvatarEntity(conversationId, jpeg))
        conversationDao.setAvatarState(conversationId, avatar.rev, jpeg != null)
    }

    override suspend fun applyReaction(conversationId: String, reactorDid: String, frame: ReactionFrame, payload: String): ControlOutcome = transaction {
        val now = clock()
        val target = messageDao.findBySenderAndWireId(frame.targetSender, frame.targetId)
        when {
            target == null -> parkUnlessTombstoned(conversationId, frame.targetSender, frame.targetId, PendingOpKind.REACTION, reactorDid, payload, frame.at, now)
            target.conversationId != conversationId -> ControlOutcome.IGNORED
            MessageControlOps.applyReaction(messageDao, target, reactorDid, frame.emoji, frame.at) -> {
                conversationDao.touch(conversationId)
                ControlOutcome.APPLIED
            }
            else -> ControlOutcome.IGNORED
        }
    }

    override suspend fun hasReactionsToOurMessagesSince(since: Long): Boolean = messageDao.countReactionsToOurMessagesSince(since) > 0

    override suspend fun applyEdit(conversationId: String, authorDid: String, frame: MessageEditFrame, payload: String): ControlOutcome = transaction {
        val now = clock()
        val target = messageDao.findBySenderAndWireId(authorDid, frame.id)
        when {
            target == null -> parkUnlessTombstoned(conversationId, authorDid, frame.id, PendingOpKind.EDIT, authorDid, payload, frame.at, now)
            target.conversationId != conversationId -> ControlOutcome.IGNORED
            else -> {
                val inGroup = conversationDao.getConversationById(conversationId)?.type == ConversationType.GROUP.name
                if (!MessageControlOps.applyEdit(messageDao, target, authorDid, frame, inGroup)) return@transaction ControlOutcome.IGNORED
                // A mention a message gains while it is unread marks the chat, silently: the message already notified
                if (inGroup && target.status != MessageStatus.READ.name && frame.mentions.isNotEmpty()) {
                    val ourDid = groupMemberDao.getOurGroupDid(conversationId)
                    if (frame.mentions.any { it.did == ourDid }) conversationDao.markMention(conversationId)
                }
                ControlOutcome.APPLIED
            }
        }
    }

    override suspend fun applyPin(conversationId: String, actorDid: String, frame: PinFrame, payload: String): ControlOutcome = transaction {
        val now = clock()
        val target = messageDao.findBySenderAndWireId(frame.targetSender, frame.targetId)
        when {
            frame.at > now + PinRules.MAX_AT_AHEAD_MS -> ControlOutcome.IGNORED
            target == null -> parkUnlessTombstoned(conversationId, frame.targetSender, frame.targetId, PendingOpKind.PIN, actorDid, payload, frame.at, now)
            target.conversationId != conversationId -> ControlOutcome.IGNORED
            MessageControlOps.applyPin(messageDao, target, actorDid, frame, now) -> ControlOutcome.APPLIED
            else -> ControlOutcome.IGNORED
        }
    }

    override suspend fun applyParked() = transaction {
        val now = clock()
        for (stored in messageDao.getMessagesWithPendingOps()) {
            val inGroup = conversationDao.getConversationById(stored.conversationId)?.type == ConversationType.GROUP.name
            MessageControlOps.applyParked(messageDao, stored, now, inGroup)
        }
    }

    override suspend fun pruneExpired(): Int = transaction {
        val now = clock()
        messageDao.prunePendingOps(now - MessageControlOps.PARKED_RETENTION_MS) + messageDao.pruneTombstones(now)
    }

    private suspend fun parkUnlessTombstoned(
        conversationId: String,
        targetSenderDid: String,
        targetWireId: String,
        kind: PendingOpKind,
        actorDid: String,
        payload: String,
        at: Long,
        now: Long,
    ): ControlOutcome {
        if (messageDao.isTombstoned(targetSenderDid, targetWireId, now)) return ControlOutcome.IGNORED
        val parked = MessageControlOps.park(messageDao, conversationId, targetSenderDid, targetWireId, kind, actorDid, payload, at, now)
        return if (parked) ControlOutcome.PARKED else ControlOutcome.IGNORED
    }

    /** Whether a peer's [rev] replaces the [stored] one; one past the ceiling of [Revisions] replaces nothing. */
    private fun replaces(rev: Long, stored: Long): Boolean {
        val now = clock()
        return Revisions.isSound(rev, now) && ProfileCodec.supersedes(rev, Revisions.held(stored, now))
    }
}
