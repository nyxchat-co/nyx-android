package com.nyx.nyxchat.data.devices

import com.nyx.nyxchat.data.local.database.dao.ConversationDao
import com.nyx.nyxchat.data.local.database.dao.GroupMemberDao
import com.nyx.nyxchat.data.local.database.entity.ConversationEntity
import com.nyx.nyxchat.data.local.database.mapper.ConversationMapper
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.ConversationType
import javax.inject.Inject
import javax.inject.Singleton

/** One of our roots: our DID in a direct chat or a group, the chat it belongs to and the peer roots there. */
class OwnRootChat(val root: String, val conversationId: String, val peers: List<String>, val lastActivity: Long) {
    override fun toString() = "OwnRootChat(peers=${peers.size})"
}

/** Our roots, as the chats name them (protocol 7.6): what a device list is signed for. */
@Singleton
class OwnRoots @Inject constructor(
    private val conversationDao: ConversationDao,
    private val groupMemberDao: GroupMemberDao,
) {

    /** Every ACTIVE direct chat and every group we are in, the most recently active first. */
    suspend fun all(): List<OwnRootChat> {
        val chats = ArrayList<OwnRootChat>()
        for (entity in conversationDao.getActiveDirectConversations()) {
            val participants = ConversationMapper.toDomainModel(entity).participants
            val own = participants.firstOrNull { it.isCurrentUser }?.userId ?: continue
            val peer = participants.firstOrNull { !it.isCurrentUser }?.userId ?: continue
            chats += OwnRootChat(own, entity.id, listOf(peer), entity.timestamp)
        }
        for (groupId in groupMemberDao.getOurGroups()) {
            val own = groupMemberDao.getOurGroupDid(groupId) ?: continue
            val chat = conversationDao.getConversationById(groupId) ?: continue
            chats += OwnRootChat(own, groupId, groupMemberDao.getOtherMembers(groupId).map { it.groupDid }, chat.timestamp)
        }
        return chats.sortedByDescending { it.lastActivity }
    }

    /** The direct chat [conversationId] while the other person has not answered; null in any other state. */
    suspend fun waiting(conversationId: String): OwnRootChat? = conversationDao.getConversationById(conversationId)?.let(::waitingChat)

    /** Every direct chat whose other person has not answered. */
    suspend fun allWaiting(): List<OwnRootChat> = conversationDao.getConversationsByType(ConversationType.DIRECT.name).mapNotNull(::waitingChat)

    private fun waitingChat(entity: ConversationEntity): OwnRootChat? {
        if (entity.type != ConversationType.DIRECT.name || entity.status != ConversationStatus.PENDING.name) return null
        val participants = ConversationMapper.toDomainModel(entity).participants
        val own = participants.firstOrNull { it.isCurrentUser }?.userId ?: return null
        val peer = participants.firstOrNull { !it.isCurrentUser }?.userId ?: return null
        return OwnRootChat(own, entity.id, listOf(peer), entity.timestamp)
    }

    /** Our root in the chat [conversationId], a direct chat or a group, or null when there is none. */
    suspend fun rootOfConversation(conversationId: String): String? {
        val entity = conversationDao.getConversationById(conversationId) ?: return null
        if (entity.type == ConversationType.GROUP.name) return groupMemberDao.getOurGroupDid(conversationId)
        if (entity.type != ConversationType.DIRECT.name) return null
        return ConversationMapper.toDomainModel(entity).participants.firstOrNull { it.isCurrentUser }?.userId
    }

    /** The chat our root [root] belongs to, or null when no ACTIVE direct chat and no group has it. */
    suspend fun of(root: String): OwnRootChat? {
        for (entity in conversationDao.findAnyConversationCandidates(root)) {
            if (entity.type != ConversationType.DIRECT.name || entity.status != ConversationStatus.ACTIVE.name) continue
            val participants = ConversationMapper.toDomainModel(entity).participants
            if (participants.none { it.isCurrentUser && it.userId == root }) continue
            val peer = participants.firstOrNull { !it.isCurrentUser }?.userId ?: continue
            return OwnRootChat(root, entity.id, listOf(peer), entity.timestamp)
        }
        val member = groupMemberDao.findAllRowsByGroupDid(root).firstOrNull { it.isSelf } ?: return null
        val chat = conversationDao.getConversationById(member.groupId) ?: return null
        return OwnRootChat(root, member.groupId, groupMemberDao.getOtherMembers(member.groupId).map { it.groupDid }, chat.timestamp)
    }
}
