package com.nyx.nyxchat.data.local.database.mapper

import com.nyx.nyxchat.data.local.database.entity.GroupInviteEntity
import com.nyx.nyxchat.data.local.database.entity.GroupMemberEntity
import com.nyx.nyxchat.data.local.database.entity.IncomingGroupInviteEntity
import com.nyx.nyxchat.domain.control.ChatTimer
import com.nyx.nyxchat.domain.model.GroupInvite
import com.nyx.nyxchat.domain.model.GroupInviteStatus
import com.nyx.nyxchat.domain.model.GroupMember
import com.nyx.nyxchat.domain.model.IncomingGroupInvite
import com.nyx.nyxchat.domain.model.PeerBundle
import org.json.JSONException
import org.json.JSONObject

/**
 * Mapper for converting between group-related entities and domain models.
 */
object GroupMapper {

    // GroupInvite (Outgoing)

    fun toDomainModel(entity: GroupInviteEntity): GroupInvite = GroupInvite(
        id = entity.id,
        groupId = entity.groupId,
        inviteeContactId = entity.inviteePairwiseDid,
        inviterGroupDid = entity.inviterGroupDid,
        nonce = entity.nonce,
        contactName = entity.contactName,
        createdAt = entity.createdAt,
        // A status a later version added reads as one that no longer counts
        status = GroupInviteStatus.entries.firstOrNull { it.name == entity.status } ?: GroupInviteStatus.EXPIRED,
    )

    fun toEntity(invite: GroupInvite): GroupInviteEntity = GroupInviteEntity(
        id = invite.id,
        groupId = invite.groupId,
        inviteePairwiseDid = invite.inviteeContactId,
        inviterGroupDid = invite.inviterGroupDid,
        nonce = invite.nonce,
        contactName = invite.contactName,
        createdAt = invite.createdAt,
        status = invite.status.name,
    )

    fun toDomainModels(entities: List<GroupInviteEntity>): List<GroupInvite> = entities.map { toDomainModel(it) }

    // IncomingGroupInvite

    fun toIncomingDomainModel(entity: IncomingGroupInviteEntity): IncomingGroupInvite = IncomingGroupInvite(
        id = entity.id,
        groupId = entity.groupId,
        groupName = entity.groupName.orEmpty(),
        inviterGroupDid = entity.inviterGroupDid,
        inviterPairwiseDid = entity.inviterPairwiseDid,
        inviterName = entity.inviterName,
        nonce = entity.nonce,
        receivedAt = entity.receivedAt,
        adminDid = entity.adminDid,
        bundle = entity.rk?.let { stored ->
            try {
                PeerBundle.decode(JSONObject(stored))
            } catch (e: JSONException) {
                null
            }
        },
        timer = if (entity.timerSecs != null && entity.timerRev != null) ChatTimer(entity.timerSecs, entity.timerRev) else null,
    )

    fun toIncomingEntity(
        invite: IncomingGroupInvite,
        id: String,
        status: String = "PENDING",
    ): IncomingGroupInviteEntity = IncomingGroupInviteEntity(
        id = id,
        groupId = invite.groupId,
        groupName = invite.groupName.takeIf { it.isNotBlank() },
        inviterGroupDid = invite.inviterGroupDid,
        inviterPairwiseDid = invite.inviterPairwiseDid,
        inviterName = invite.inviterName,
        nonce = invite.nonce,
        receivedAt = invite.receivedAt,
        status = status,
        adminDid = invite.adminDid,
        rk = invite.bundle?.encoded()?.toString(),
        timerSecs = invite.timer?.secs,
        timerRev = invite.timer?.rev,
    )

    fun toIncomingDomainModels(entities: List<IncomingGroupInviteEntity>): List<IncomingGroupInvite> = entities.map { toIncomingDomainModel(it) }

    // GroupMember

    fun toMemberDomainModel(entity: GroupMemberEntity): GroupMember = GroupMember(
        name = entity.displayName,
        groupDid = entity.groupDid,
    )

    fun toMemberEntity(
        member: GroupMember,
        groupId: String,
        isSelf: Boolean = false,
        addedAt: Long = System.currentTimeMillis(),
        addedByDid: String? = null,
    ): GroupMemberEntity = GroupMemberEntity(
        groupId = groupId,
        groupDid = member.groupDid,
        displayName = member.name,
        isSelf = isSelf,
        addedAt = addedAt,
        addedByDid = addedByDid,
    )

    fun toMemberDomainModels(entities: List<GroupMemberEntity>): List<GroupMember> = entities.map { toMemberDomainModel(it) }
}
