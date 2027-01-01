package com.nyx.nyxchat.data.call

import com.nyx.nyxchat.data.local.database.dao.ConversationDao
import com.nyx.nyxchat.data.local.database.entity.CallEntity
import com.nyx.nyxchat.data.local.database.mapper.ConversationMapper
import com.nyx.nyxchat.domain.call.CallLogRepository
import com.nyx.nyxchat.domain.call.CallLogRow
import com.nyx.nyxchat.domain.devices.ChatSetups
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.canBeCalled
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import javax.inject.Inject
import javax.inject.Singleton

/** The call log read from Room; both DAOs are lazy, so building it opens no database. */
@Singleton
class CallLogRepositoryImpl @Inject constructor(
    private val store: CallLogStore,
    private val conversations: dagger.Lazy<ConversationDao>,
    private val chats: dagger.Lazy<ChatSetups>,
) : CallLogRepository {
    override fun observeAll(): Flow<List<CallLogRow>> = withRows(store.observeAll())

    override fun observeFor(conversationId: String): Flow<List<CallLogRow>> = withRows(store.observeFor(conversationId))

    /** A chat a linked device cannot write in yet takes no call either, nor does one it may not call from. */
    private fun withRows(calls: Flow<List<CallEntity>>): Flow<List<CallLogRow>> = combine(calls, flow { emitAll(chats.get().observeNoCall()) }) { rows, notReady -> rowsOf(rows, notReady) }

    override suspend fun delete(callIds: List<String>) = store.drop(callIds)

    override suspend fun deleteFor(conversationId: String) = store.dropForConversation(conversationId)

    override suspend fun clear() = store.dropAll()

    private suspend fun rowsOf(rows: List<CallEntity>, notReady: Set<String>): List<CallLogRow> {
        val contacts = mutableMapOf<String, Conversation?>()
        return rows.mapNotNull { row ->
            // A row written by a newer build with a value this one does not know is skipped, not a crash
            val call = ConversationMapper.callOf(row) ?: return@mapNotNull null
            val contact = contacts.getOrPut(row.conversationId) {
                conversations.get().let { dao ->
                    dao.getConversationById(row.conversationId)?.let { ConversationMapper.toDomainModel(it, local = dao.localOf(row.conversationId)) }
                }
            }
            CallLogRow(
                callId = row.callId,
                conversationId = row.conversationId,
                name = contact?.displayName,
                direction = call.direction,
                media = call.media,
                outcome = call.outcome,
                startedAtMs = row.createdAt,
                durationMs = if (row.connectedAt != null && row.endedAt != null) row.endedAt - row.connectedAt else null,
                canCall = contact?.canBeCalled() == true && row.conversationId !in notReady,
                avatar = contact?.avatarRef,
            )
        }
    }
}
