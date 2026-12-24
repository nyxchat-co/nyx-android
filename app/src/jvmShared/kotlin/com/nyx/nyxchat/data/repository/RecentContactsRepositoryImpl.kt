package com.nyx.nyxchat.data.repository

import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import com.nyx.nyxchat.data.local.database.dao.ConversationDao
import com.nyx.nyxchat.data.local.database.dao.GroupInviteDao
import com.nyx.nyxchat.data.local.database.dao.GroupMemberDao
import com.nyx.nyxchat.data.local.database.endOnLock
import com.nyx.nyxchat.data.local.database.entity.ConversationEntity
import com.nyx.nyxchat.domain.model.AvatarRef
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.model.RecentContact
import com.nyx.nyxchat.domain.repository.RecentContactsRepository
import com.nyx.nyxchat.domain.search.SearchText
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Implementation of RecentContactsRepository using Room database.
 *
 * Derives recent contacts and searchable people from conversation participants.
 */
@Singleton
class RecentContactsRepositoryImpl @Inject constructor(
    private val conversationDao: ConversationDao,
    private val groupInviteDao: GroupInviteDao,
    private val groupMemberDao: GroupMemberDao,
) : RecentContactsRepository {

    override fun getRecentContacts(limit: Int): Flow<List<RecentContact>> = conversationDao.getVisibleConversations().endOnLock().combine(nicknames()) { conversations, nicknames ->
        // Filter to direct conversations only and extract participant info
        val recentContacts = mutableListOf<RecentContact>()

        for (conversation in conversations) {
            if (conversation.type == ConversationType.DIRECT.name) {
                try {
                    // Parse participants JSON to extract the other participant
                    val type = object : TypeToken<List<com.nyx.nyxchat.domain.model.Participant>>() {}.type
                    val participants = Gson().fromJson<List<com.nyx.nyxchat.domain.model.Participant>>(conversation.participants, type)

                    // Find the other participant (not current user)
                    val otherParticipant = participants.find { !it.isCurrentUser }

                    if (otherParticipant != null) {
                        recentContacts.add(
                            RecentContact(
                                userId = otherParticipant.userId,
                                displayName = nicknames[conversation.id] ?: otherParticipant.displayName,
                                avatarUrl = null, // The picture is held by the chat, see avatar
                                lastContactedAt = conversation.timestamp,
                                avatarSeed = conversation.id,
                                avatar = conversation.picture(),
                            ),
                        )
                    }
                } catch (e: Exception) {
                    // Skip conversations with invalid participant data
                    continue
                }
            }
        }

        recentContacts
            .distinctBy { it.userId } // Remove duplicates
            .sortedByDescending { it.lastContactedAt }
            .take(limit)
    }

    override fun searchPeople(query: String, limit: Int): Flow<List<RecentContact>> {
        if (query.isBlank()) {
            return kotlinx.coroutines.flow.flowOf(emptyList())
        }

        // Search from conversation participants (people the user has actually interacted with)
        // This is consistent with how recent contacts works
        val matches = SearchText.matcherFor(query)
        return conversationDao.getVisibleConversations().endOnLock().combine(nicknames()) { conversations, nicknames ->
            val matchingContacts = mutableListOf<RecentContact>()
            val directChatIds = conversations.filter { it.type == ConversationType.DIRECT.name }.mapTo(HashSet()) { it.id }
            for (conversation in conversations) {
                // Once per group that has a match: how its members look in the group, so a person looks as in its member list
                var looks: Map<String, MemberLook>? = null
                // Search both direct and group conversations for participants
                try {
                    val type = object : TypeToken<List<com.nyx.nyxchat.domain.model.Participant>>() {}.type
                    val participants = Gson().fromJson<List<com.nyx.nyxchat.domain.model.Participant>>(conversation.participants, type)

                    // Find participants matching the query (excluding current user)
                    for (participant in participants) {
                        // A nickname belongs to the one other person of a direct chat
                        val nickname = nicknames[conversation.id]?.takeIf { conversation.type == ConversationType.DIRECT.name }
                        if (!participant.isCurrentUser &&
                            (matches(participant.displayName) || nickname?.let(matches) == true)
                        ) {
                            val isDirect = conversation.type == ConversationType.DIRECT.name
                            val look = if (isDirect) {
                                null
                            } else {
                                (looks ?: memberLooks(conversationDao, groupInviteDao, groupMemberDao, conversation.id).also { looks = it })[participant.userId]
                            }
                            matchingContacts.add(
                                RecentContact(
                                    userId = participant.userId,
                                    displayName = nickname ?: participant.displayName,
                                    avatarUrl = null,
                                    lastContactedAt = conversation.timestamp,
                                    avatarSeed = if (isDirect) conversation.id else look?.seed ?: participant.userId,
                                    avatar = if (isDirect) conversation.picture() else look?.picture,
                                ),
                            )
                        }
                    }
                } catch (e: Exception) {
                    continue
                }
            }

            // A person met in their own chat and in a group is one person: the chat's id seeds both rows, and the chat's row comes first
            matchingContacts
                .sortedByDescending { it.avatarSeed in directChatIds }
                .distinctBy { it.userId }
                .distinctBy { it.avatarSeed }
                .sortedBy { it.displayName.lowercase() }
                .take(limit)
        }
    }

    /** The picture the chat list draws for a direct chat, or null when it has none. */
    private fun ConversationEntity.picture(): AvatarRef? = if (type == ConversationType.DIRECT.name && hasAvatar) AvatarRef(id, avatarRev) else null

    private fun nicknames(): Flow<Map<String, String>> = conversationDao.observeNicknames().endOnLock().map { rows -> rows.associate { it.id to it.nickname } }
}
