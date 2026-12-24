package com.nyx.nyxchat.data.pay

import com.nyx.nyxchat.constants.AppConstants
import com.nyx.nyxchat.data.local.database.dao.ConversationDao
import com.nyx.nyxchat.data.local.database.dao.DeviceDao
import com.nyx.nyxchat.data.local.database.dao.GroupMemberDao
import com.nyx.nyxchat.data.local.database.dao.MessageDao
import com.nyx.nyxchat.data.local.database.entity.ConversationEntity
import com.nyx.nyxchat.data.local.database.mapper.ConversationMapper
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.pay.ActiveChat
import com.nyx.nyxchat.domain.pay.ActiveChats
import javax.inject.Inject

/** [ActiveChats] from the chat tables, never from the marks: a restored backup and a new month have no marks to read. */
class RoomActiveChats internal constructor(
    private val conversations: ConversationDao,
    private val messages: MessageDao,
    private val members: GroupMemberDao,
    private val devices: DeviceDao,
    private val clock: () -> Long,
) : ActiveChats {
    @Inject
    constructor(conversations: ConversationDao, messages: MessageDao, members: GroupMemberDao, devices: DeviceDao) : this(conversations, messages, members, devices, System::currentTimeMillis)

    override suspend fun since(millis: Long): List<ActiveChat> {
        val main = devices.isMain()
        return conversations.activeSince(millis, askedSince = clock() - AppConstants.Invite.PENDING_REQUEST_TTL_MS).mapNotNull { row ->
            val own = ownDid(row) ?: return@mapNotNull null
            // A linked device is written to on a DID of its own; the one the chat names is the main device's to pay for
            if (!main) return@mapNotNull devices.thisDeviceOf(own)?.let { ActiveChat(it, emptyList()) }
            // A code we answered: only the DID its accept comes to is named
            if (row.status == ConversationStatus.PENDING.name) return@mapNotNull ActiveChat(own, emptyList())
            val wrote = messages.lastSentFrom(row.id, own, millis)
            ActiveChat(own, if (wrote == null) emptyList() else peers(row, wrote))
        }
    }

    private suspend fun ownDid(row: ConversationEntity): String? = if (row.type == ConversationType.GROUP.name) {
        members.getSelfMember(row.id)?.takeIf { it.leftAt == null }?.groupDid
    } else {
        ConversationMapper.toDomainModel(row).participants.firstOrNull { it.isCurrentUser }?.userId
    }

    /** A member who joined after [wrote], our last message, has had nothing from us yet. */
    private suspend fun peers(row: ConversationEntity, wrote: Long): List<String> = if (row.type == ConversationType.GROUP.name) {
        members.getOtherMembers(row.id).filter { it.addedAt <= wrote }.map { it.groupDid }
    } else {
        ConversationMapper.toDomainModel(row).participants.filter { !it.isCurrentUser }.map { it.userId }
    }
}
