package com.nyx.nyxchat.data.devices

import com.nyx.nyxchat.data.local.database.dao.ConversationDao
import com.nyx.nyxchat.data.local.database.dao.DeviceDao
import com.nyx.nyxchat.data.local.database.dao.GroupMemberDao
import com.nyx.nyxchat.data.local.database.dao.GroupRemoveOutboxDao
import com.nyx.nyxchat.data.local.database.dao.MessageDao
import com.nyx.nyxchat.data.local.database.mapper.ConversationMapper
import com.nyx.nyxchat.data.local.database.transaction.DatabaseTransactionRunner
import com.nyx.nyxchat.data.repository.RosterLock
import com.nyx.nyxchat.data.repository.moveDid
import com.nyx.nyxchat.data.repository.rebindSender
import com.nyx.nyxchat.data.repository.rebuildGroupParticipants
import com.nyx.nyxchat.domain.devices.LinkedRootMover
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.storage.StorageClock
import kotlinx.coroutines.sync.withLock
import javax.inject.Inject
import javax.inject.Singleton

/**
 * What a linked device does when the main device sends the list of a new root (`sync lists` after a `did-rebind`, protocol
 * 7.6): the device DIDs follow the new root, the list of the old root is retired, and a direct chat or a group names the new
 * root as ours. It is the local half of what the main device does when its move of a group is confirmed: it sends nothing and
 * moves no pay marks.
 */
@Singleton
class LinkedRootMove @Inject constructor(
    private val dao: DeviceDao,
    private val conversationDao: ConversationDao,
    private val messageDao: MessageDao,
    private val groupMemberDao: GroupMemberDao,
    private val groupRemoveOutbox: GroupRemoveOutboxDao,
    private val rosterLock: RosterLock,
    private val transaction: DatabaseTransactionRunner,
    private val clock: StorageClock,
) : LinkedRootMover {

    /** Moves the root [old] to [new] on this device. */
    override suspend fun move(old: String, new: String) = rosterLock.mutex.withLock {
        transaction {
            dao.moveDevices(old, new)
            dao.deleteList(old)
            for (entity in conversationDao.findAnyConversationCandidates(old)) {
                if (entity.type != ConversationType.DIRECT.name) continue
                val participants = ConversationMapper.toDomainModel(entity).participants
                if (participants.none { it.isCurrentUser && it.userId == old }) continue
                val moved = participants.map { if (it.isCurrentUser) it.copy(userId = new) else it }
                messageDao.rebindSender(entity.id, old, new)
                conversationDao.updateParticipants(entity.id, ConversationMapper.serializeParticipants(moved))
            }
            for (row in groupMemberDao.findAllRowsByGroupDid(old).filter { it.isSelf }) moveGroup(row.groupId, old, new)
        }
    }

    /** A roster that already names [new] has made a row of it: it is the same member as our own row, and is folded into it. */
    private suspend fun moveGroup(groupId: String, old: String, new: String) {
        if (groupMemberDao.getMember(groupId, new)?.isSelf == false) groupMemberDao.deleteMemberByDid(groupId, new)
        groupMemberDao.moveDid(groupId, old, new, clock.nowMillis())
        messageDao.rebindSender(groupId, old, new)
        groupRemoveOutbox.reown(groupId, old, new)
        rebuildGroupParticipants(conversationDao, groupMemberDao, groupId, old, new)
    }
}
