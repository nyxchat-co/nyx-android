package com.nyx.nyxchat.data.repository

import com.nyx.nyxchat.data.local.database.dao.ConversationDao
import com.nyx.nyxchat.data.local.database.dao.GroupInviteDao
import com.nyx.nyxchat.data.local.database.dao.GroupMemberDao
import com.nyx.nyxchat.data.local.database.entity.ConversationEntity
import com.nyx.nyxchat.data.local.database.entity.GroupMemberEntity
import com.nyx.nyxchat.data.local.database.mapper.ConversationMapper
import com.nyx.nyxchat.domain.model.AvatarRef
import com.nyx.nyxchat.domain.model.GroupMemberLeftReason
import com.nyx.nyxchat.domain.model.Participant
import com.nyx.nyxchat.domain.model.ParticipantRole

/**
 * Moves the member [from] of [groupId] to the group DID [to], and keeps [from] in the group as a tombstone moved at [at], with [to] as
 * its successor: the group's retired DIDs. A roster is add-only and a stale one still lists the old DID, and a tombstone is what it
 * skips ([applyMemberRoster]); the occupancy checks go on counting the DID, so nobody can be given it again; a removal that names it
 * finds the member through the successor ([currentDidOf]).
 *
 * When [to] already has a row in the group (a roster from a member who applied the move named it first), it is the same member: the old
 * row only becomes the tombstone.
 *
 * What named the member by the old DID follows: who added whom, our record of the group's creator, and the invites that name them.
 * Runs inside the caller's transaction.
 */
internal suspend fun GroupMemberDao.moveDid(groupId: String, from: String, to: String, at: Long) {
    val row = getMember(groupId, from) ?: return
    if (getMember(groupId, to) != null) {
        retireInto(groupId, from, to, at)
    } else {
        renameMemberDid(groupId, from, to)
        insertMember(row.copy(groupDid = from, isSelf = false, adminDid = null, leftAt = at, leftReason = GroupMemberLeftReason.MOVED.name, movedTo = to))
    }
    repointAddedBy(groupId, from, to)
    repointAdmin(groupId, from, to)
    repointAccepter(groupId, from, to)
    repointInviter(groupId, from, to)
}

/**
 * The first DID of each member of [rows] (every row of a group, tombstones included): a moved member's rows chain
 * through `movedTo`, so the walk back from the current DID ends at the DID the member joined with.
 */
internal fun firstDids(rows: List<GroupMemberEntity>): Map<String, String> {
    val before = rows.filter { it.leftReason == GroupMemberLeftReason.MOVED.name && it.movedTo != null }.associate { it.movedTo!! to it.groupDid }
    return rows.associate { row ->
        var first = row.groupDid
        // A chain is never longer than the moves there are; the bound only ends a loop in bad data
        repeat(before.size) { first = before[first] ?: return@repeat }
        row.groupDid to first
    }
}

/** The direct chat of each member who is a contact whose pairwise DID an invite of this group tied to the member's group DID. */
internal suspend fun contactChats(conversationDao: ConversationDao, groupInviteDao: GroupInviteDao, groupId: String): Map<String, ConversationEntity> {
    val chats = mutableMapOf<String, ConversationEntity>()
    for (link in groupInviteDao.linksForGroup(groupId)) {
        val chat = ConversationMapper.firstWithParticipant(conversationDao.findDirectConversationCandidates(link.pairwiseDid), link.pairwiseDid) ?: continue
        chats[link.groupDid] = chat
    }
    return chats
}

/** How a member of a group looks: the direct chat of the contact they are, if any, with its picture, and the DID they joined with. */
internal class MemberLook(val chatId: String?, val firstDid: String, val picture: AvatarRef?) {
    /** What colours the member: the id of their direct chat, else the DID they joined with. */
    val seed: String get() = chatId ?: firstDid
}

/** How each member of [groupId] looks, by group DID, read once for the group from one lookup, so the member list and the searches agree. */
internal suspend fun memberLooks(conversationDao: ConversationDao, groupInviteDao: GroupInviteDao, groupMemberDao: GroupMemberDao, groupId: String): Map<String, MemberLook> {
    val chats = contactChats(conversationDao, groupInviteDao, groupId)
    return firstDids(groupMemberDao.getAllRowsForGroup(groupId)).mapValues { (did, firstDid) ->
        val chat = chats[did]
        MemberLook(chat?.id, firstDid, chat?.takeIf { it.hasAvatar }?.let { AvatarRef(it.id, it.avatarRev) })
    }
}

/** The DID [did] stands for now: the one a member who moved went to, followed through every move; [did] itself for anybody else. */
internal suspend fun GroupMemberDao.currentDidOf(groupId: String, did: String): String {
    var current = did
    repeat(MAX_MOVES) {
        val row = getMember(groupId, current) ?: return current
        val next = row.movedTo
        if (row.leftReason != GroupMemberLeftReason.MOVED.name || next == null) return current
        current = next
    }
    return current
}

/**
 * Rewrites the participants of [groupId] from its current members, keeping the roles the conversation holds; [movedFrom] to [movedTo]
 * is the move that was just made, whose role follows the member to the new DID. Read inside the caller's transaction, after the move.
 */
internal suspend fun rebuildGroupParticipants(
    conversationDao: ConversationDao,
    groupMemberDao: GroupMemberDao,
    groupId: String,
    movedFrom: String,
    movedTo: String,
) {
    val conversation = conversationDao.getConversationById(groupId) ?: return
    val existing = ConversationMapper.toDomainModel(conversation)
    val roles = existing.participants.associate { (if (it.userId == movedFrom) movedTo else it.userId) to it.role }
    val participants = groupMemberDao.getMembersForGroupSnapshot(groupId).map { member ->
        Participant(
            userId = member.groupDid,
            displayName = member.displayName,
            avatarUrl = null,
            role = roles[member.groupDid] ?: ParticipantRole.MEMBER,
            joinedAt = member.addedAt,
            isCurrentUser = member.isSelf,
        )
    }
    conversationDao.updateConversation(ConversationMapper.toEntity(existing.copy(participants = participants)))
}

private const val MAX_MOVES = 8
