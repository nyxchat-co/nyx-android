package com.nyx.nyxchat.data.repository

import com.nyx.nyxchat.BuildConfig
import com.nyx.nyxchat.data.local.database.entity.GroupMemberEntity
import com.nyx.nyxchat.data.local.database.mapper.ConversationMapper
import com.nyx.nyxchat.data.navia.MediatorAuthAdvertiser
import com.nyx.nyxchat.data.repository.GroupRepositoryImpl.Companion.GROUP_FLOW_TAG
import com.nyx.nyxchat.domain.control.ChatTimer
import com.nyx.nyxchat.domain.group.GroupFailure
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.model.Participant
import com.nyx.nyxchat.domain.model.ParticipantRole
import com.nyx.nyxchat.utils.DisplayNameSanitizer
import com.nyx.nyxchat.utils.logging.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import java.security.SecureRandom
import java.util.UUID

// How GroupRepositoryImpl creates a group and files the messages of a conversation we promote
// into one.

internal suspend fun GroupRepositoryImpl.openGroup(groupName: String): Result<Conversation> {
    // The limit and the cleaning of a rename, so the name we keep is the one members are shown
    val name = DisplayNameSanitizer.sanitize(groupName)
    if (name.isBlank()) return Result.failure(IllegalArgumentException("Group name cannot be empty"))
    return try {
        Logger.i(GROUP_FLOW_TAG, "Creating new group")

        // Generate unique group DID for this group. The service endpoint is the mediator's own
        // origin (https://host), the one it minted its DID with, from the build's mediator URL.
        val mediatorEndpoint = mediatorOrigin.origin
            ?: return Result.failure(IllegalStateException("Mediator origin is not configured"))
        val groupDid = receiveDids.create(mediatorEndpoint, listOf(BuildConfig.FIXED_MEDIATOR_DID))
        Logger.d(GROUP_FLOW_TAG, "Generated a group DID")

        // Until the group is stored, nothing on this device answers for the DID, while the
        // AUTH below can leave it registered with the mediator. Every exit before that (a
        // failed AUTH, a failed write, a throw or a cancellation) withdraws it, as
        // acceptIncomingInvite does.
        var created = false
        try {
            // Send AUTH to register this DID with the mediator
            val authResult = sendAuthForDid(groupDid)
            if (authResult.isFailure) {
                return Result.failure(authResult.exceptionOrNull() ?: GroupFailure.AuthFailed())
            }

            // Create group ID. The group conversation is stored under this same id, so a
            // conversation id and a protocol group_id are interchangeable for groups.
            val groupId = UUID.randomUUID().toString()
            val currentTime = System.currentTimeMillis()

            // Our name inside the group comes from the user profile, never from the group name
            val ourDisplayName = ourDisplayName()

            // Create self as first member, and as the group's creator: the only member who
            // may remove another (`docs/protocols/groups.md`, "Leaving and removal")
            val selfMember = GroupMemberEntity(
                groupId = groupId,
                groupDid = groupDid,
                displayName = ourDisplayName,
                isSelf = true,
                addedAt = currentTime,
                addedByDid = null,
                adminDid = groupDid,
            )

            val selfParticipant = Participant(
                userId = groupDid,
                displayName = ourDisplayName,
                avatarUrl = null,
                role = ParticipantRole.ADMIN,
                joinedAt = currentTime,
                isCurrentUser = true,
            )

            val conversation = Conversation(
                id = groupId,
                name = name,
                participants = listOf(selfParticipant),
                lastMessage = null,
                unreadCount = 0,
                isPinned = false,
                createdAt = currentTime,
                updatedAt = currentTime,
                type = ConversationType.GROUP,
                status = ConversationStatus.ACTIVE,
                avatarUrl = null,
            )

            // One transaction, so a failed write leaves no member row holding the DID it
            // withdraws
            transaction {
                groupMemberDao.insertMember(selfMember)
                conversationDao.insertConversation(ConversationMapper.toEntity(conversation))
            }
            created = true
            receiveDids.bind(groupDid, groupId)
            sync.get().chatMade()

            Logger.i(GROUP_FLOW_TAG, "Group created")
            Result.success(conversation)
        } finally {
            if (!created) withdrawUnusedGroupDid(groupDid)
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Logger.e(GROUP_FLOW_TAG, "Failed to create group: ${e.javaClass.simpleName}")
        Result.failure(e)
    }
}

/**
 * Creates the local conversation row for a group we just joined.
 *
 * Participants are filled in by [updateConversationParticipants] from the member table, so
 * this only has to establish the row and its name. A [timer] the invite carried is the group's
 * disappearing-messages setting from the start; a conversation that exists keeps its own.
 */
internal suspend fun GroupRepositoryImpl.createGroupConversation(
    groupId: String,
    groupName: String,
    timer: ChatTimer? = null,
) {
    // `insertConversation` is REPLACE and messages cascade on conversation delete, so
    // re-inserting an existing group conversation destroys its message history.
    if (conversationDao.getConversationById(groupId) != null) {
        Logger.d(GROUP_FLOW_TAG, "Group conversation already exists, keeping it and its history")
        // A group we join again adopts the setting its invite carries when that supersedes the one we kept
        if (timer != null) {
            MessageControlOps.adoptTimer(messageDao, conversationDao, groupId, timer, byDid = null, lineAt = System.currentTimeMillis())
        }
        return
    }

    val currentTime = System.currentTimeMillis()

    val conversation = Conversation(
        id = groupId,
        name = groupName,
        participants = emptyList(),
        lastMessage = null,
        unreadCount = 0,
        isPinned = false,
        createdAt = currentTime,
        updatedAt = currentTime,
        type = ConversationType.GROUP,
        status = ConversationStatus.ACTIVE,
        avatarUrl = null,
        disappearSecs = timer?.secs ?: 0,
        disappearRev = timer?.rev ?: 0,
    )

    conversationDao.insertConversation(ConversationMapper.toEntity(conversation))
}

/**
 * Files our messages in a group we joined again under [ourNewGroupDid]. Runs before
 * [updateConversationParticipants] rebuilds the participant list.
 *
 * Our messages from before the leave were sent from the group DID we left from. The leave kept
 * that DID on the conversation's participant list as ours, but the rebuild keeps only the
 * current members, and the chat, the chat-list preview and search know one DID per
 * conversation as ours. Without this, our old messages would read as a stranger's, and
 * opening the chat would mark them read. The old DID is never used again: a group DID is made
 * for one membership and nothing is sent from it after the leave but the leave itself.
 */
internal suspend fun GroupRepositoryImpl.fileOurOldMessagesUnder(groupId: String, ourNewGroupDid: String) {
    val conversation = conversationDao.getConversationById(groupId) ?: return
    val ourOldDids = ConversationMapper.toDomainModel(conversation).participants
        .filter { it.isCurrentUser && it.userId != ourNewGroupDid }
        .map { it.userId }
    if (ourOldDids.isEmpty()) return
    messageDao.reassignSender(groupId, ourOldDids, ourNewGroupDid)
    // Our reactions are ours under the same DID: the strip highlights the reactor that is us
    messageDao.reassignReactor(groupId, ourOldDids, ourNewGroupDid)
}

/**
 * Discards a group DID that [createGroup] or [acceptIncomingInvite] minted and then did not
 * store: the closing advertise ([MediatorAuthAdvertiser.advertiseLater]), since no member row
 * holds the DID and nothing on this device receives on it. Its [sendAuthForDid] may have
 * registered it, a timed-out one included, and the mediator would otherwise keep routing to it
 * until its 30-day purge.
 *
 * The writer sends it on its own scope, so a caller cancelled meanwhile does not stop it, and
 * it waits for any advertise of the DID still in hand. Best effort, as every closing advertise.
 */
internal suspend fun GroupRepositoryImpl.withdrawUnusedGroupDid(did: String) {
    Logger.d(GROUP_FLOW_TAG, "Discarding a group DID that was not stored")
    mediatorAuthAdvertiser.advertiseLater(did)
    withContext(NonCancellable) { receiveDids.discard(did) }
}

internal fun GroupRepositoryImpl.generateSecureNonce(): String {
    val random = SecureRandom()
    val bytes = ByteArray(16)
    random.nextBytes(bytes)
    return bytes.joinToString("") { "%02x".format(it) }
}
