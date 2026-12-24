package com.nyx.nyxchat.data.repository

import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import com.nyx.nyxchat.data.local.database.dao.ConversationDao
import com.nyx.nyxchat.data.local.database.endOnLock
import com.nyx.nyxchat.data.local.database.entity.ConversationEntity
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
                                avatarUrl = null, // Avatars handled separately via encrypted storage
                                lastContactedAt = conversation.timestamp,
                                avatarSeed = conversation.id,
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
            // Once for the whole list: the direct chat of each person, so a member of a group looks as in the chat list
            val directChats = directChatIds(conversations)

            for (conversation in conversations) {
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
                            matchingContacts.add(
                                RecentContact(
                                    userId = participant.userId,
                                    displayName = nickname ?: participant.displayName,
                                    avatarUrl = null,
                                    lastContactedAt = conversation.timestamp,
                                    avatarSeed = if (conversation.type == ConversationType.DIRECT.name) conversation.id else directChats[participant.userId] ?: participant.userId,
                                ),
                            )
                        }
                    }
                } catch (e: Exception) {
                    continue
                }
            }

            matchingContacts
                .distinctBy { it.userId }
                .sortedBy { it.displayName.lowercase() }
                .take(limit)
        }
    }

    private fun directChatIds(conversations: List<ConversationEntity>): Map<String, String> {
        val type = object : TypeToken<List<com.nyx.nyxchat.domain.model.Participant>>() {}.type
        val ids = mutableMapOf<String, String>()
        for (conversation in conversations) {
            if (conversation.type != ConversationType.DIRECT.name) continue
            val participants = runCatching { Gson().fromJson<List<com.nyx.nyxchat.domain.model.Participant>>(conversation.participants, type) }.getOrNull() ?: continue
            participants.filter { !it.isCurrentUser }.forEach { ids.putIfAbsent(it.userId, conversation.id) }
        }
        return ids
    }

    private fun nicknames(): Flow<Map<String, String>> = conversationDao.observeNicknames().endOnLock().map { rows -> rows.associate { it.id to it.nickname } }
}
