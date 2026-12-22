package com.nyx.nyxchat.data.repository

import com.nyx.nyxchat.data.local.database.dao.MessageDao
import com.nyx.nyxchat.data.local.database.endOnLock
import com.nyx.nyxchat.domain.model.MessageType
import com.nyx.nyxchat.domain.model.PinnedMessage
import com.nyx.nyxchat.domain.repository.MessagePinRepository
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

/** [MessagePinRepository] over Room. */
@Singleton
class MessagePinRepositoryImpl @Inject constructor(
    private val messageDao: MessageDao,
) : MessagePinRepository {

    override fun observePins(conversationId: String): Flow<List<PinnedMessage>> = messageDao.observePinned(conversationId).endOnLock().map { rows ->
        rows.mapNotNull { row ->
            val pinnedAt = row.pinnedAt ?: return@mapNotNull null
            val until = row.pinnedUntil ?: return@mapNotNull null
            PinnedMessage(row.id, row.senderId, MessageType.valueOf(row.type), row.content, pinnedAt, until)
        }
    }.distinctUntilChanged()
}
