package com.nyx.nyxchat.data.repository

import com.nyx.nyxchat.data.local.database.dao.MessageDao
import com.nyx.nyxchat.data.local.database.endOnLock
import com.nyx.nyxchat.domain.model.MessageReaction
import com.nyx.nyxchat.domain.repository.MessageReactionRepository
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

/** [MessageReactionRepository] over Room. */
@Singleton
class MessageReactionRepositoryImpl @Inject constructor(
    private val messageDao: MessageDao,
) : MessageReactionRepository {

    override fun observeReactions(conversationId: String): Flow<List<MessageReaction>> = messageDao.observeReactions(conversationId).endOnLock().map { rows ->
        rows.mapNotNull { row -> row.emoji?.let { MessageReaction(row.messageId, row.reactorDid, it, row.at) } }
    }.distinctUntilChanged()
}
