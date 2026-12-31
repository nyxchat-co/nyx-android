package com.nyx.nyxchat.data.repository

import com.nyx.nyxchat.data.local.database.dao.ConversationDao
import com.nyx.nyxchat.data.local.database.dao.GroupMemberDao
import com.nyx.nyxchat.data.local.database.dao.byChat
import com.nyx.nyxchat.data.local.database.endOnLock
import com.nyx.nyxchat.data.local.database.entity.ConversationEntity
import com.nyx.nyxchat.data.local.database.mapper.ConversationMapper
import com.nyx.nyxchat.domain.model.AvatarRef
import com.nyx.nyxchat.domain.model.ContactLocal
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
    private val groupMemberDao: GroupMemberDao,
) : RecentContactsRepository {

    override fun getRecentContacts(limit: Int): Flow<List<RecentContact>> = conversationDao.getVisibleConversations().endOnLock().combine(locals()) { conversations, locals ->
        // Filter to direct conversations only and extract participant info
        val recentContacts = mutableListOf<RecentContact>()

        for (conversation in conversations) {
            if (conversation.type == ConversationType.DIRECT.name) {
                try {
                    // Parse participants JSON to extract the other participant
                    val participants = ConversationMapper.toDomainModel(conversation).participants

                    // Find the other participant (not current user)
                    val otherParticipant = participants.find { !it.isCurrentUser }

                    if (otherParticipant != null) {
                        recentContacts.add(
                            RecentContact(
                                userId = otherParticipant.userId,
                                displayName = locals[conversation.id]?.nickname ?: otherParticipant.displayName,
                                avatarUrl = null, // The picture is held by the chat, see avatar
                                lastContactedAt = conversation.timestamp,
                                avatarSeed = conversation.id,
                                avatar = conversation.picture(locals[conversation.id]),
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
        return combine(conversationDao.getVisibleConversations().endOnLock(), locals(), conversationDao.observeMemberContacts()) { conversations, locals, contacts ->
            val matchingContacts = mutableListOf<RecentContact>()
            for (conversation in conversations) {
                // Once per group that has a match: how its members look in the group, so a person looks as in its member list
                var looks: Map<String, MemberLook>? = null
                // Search both direct and group conversations for participants
                try {
                    val participants = ConversationMapper.toDomainModel(conversation).participants

                    // Find participants matching the query (excluding current user)
                    for (participant in participants) {
                        // A nickname belongs to the one other person of a direct chat
                        val nickname = locals[conversation.id]?.nickname?.takeIf { conversation.type == ConversationType.DIRECT.name }
                        if (!participant.isCurrentUser &&
                            (matches(participant.displayName) || nickname?.let(matches) == true)
                        ) {
                            val isDirect = conversation.type == ConversationType.DIRECT.name
                            val look = if (isDirect) {
                                null
                            } else {
                                (looks ?: groupMemberDao.memberLooks(conversation.id, contacts).also { looks = it })[participant.userId]
                            }
                            matchingContacts.add(
                                RecentContact(
                                    // A contact found in a group opens their own chat
                                    userId = look?.contact?.pairwiseDid ?: participant.userId,
                                    displayName = nickname ?: look?.contact?.nickname ?: participant.displayName,
                                    avatarUrl = null,
                                    lastContactedAt = conversation.timestamp,
                                    avatarSeed = if (isDirect) conversation.id else look?.seed ?: participant.userId,
                                    avatar = if (isDirect) conversation.picture(locals[conversation.id]) else look?.contact?.picture,
                                ),
                            )
                        }
                    }
                } catch (e: Exception) {
                    continue
                }
            }

            // A person met in their own chat and in a group is one person: the chat's id seeds both rows, so a seed is shown once
            matchingContacts
                .distinctBy { it.userId }
                .distinctBy { it.avatarSeed }
                .sortedBy { it.displayName.lowercase() }
                .take(limit)
        }
    }

    /** The picture the chat list draws for a direct chat, or null when it has none. */
    private fun ConversationEntity.picture(local: ContactLocal?): AvatarRef? = if (type == ConversationType.DIRECT.name) AvatarRef.ofContact(id, local?.pictureRev, hasAvatar, avatarRev) else null

    private fun locals(): Flow<Map<String, ContactLocal>> = conversationDao.observeLocals().endOnLock().map { it.byChat() }
}
