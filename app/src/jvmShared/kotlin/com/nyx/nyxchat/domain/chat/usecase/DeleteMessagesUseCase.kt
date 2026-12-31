package com.nyx.nyxchat.domain.chat.usecase

import com.nyx.nyxchat.di.ApplicationScope
import com.nyx.nyxchat.domain.control.usecase.FlushControlOutboxUseCase
import com.nyx.nyxchat.domain.repository.DeleteForMeResult
import com.nyx.nyxchat.domain.repository.FlushCause
import com.nyx.nyxchat.domain.repository.MessageDeletionRepository
import com.nyx.nyxchat.domain.sync.SentSync
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Deletes the messages the user selected, for the user alone or as a request to everyone in the
 * chat (`docs/protocols/whistles.md`, "Messages, receipts and the ratchet").
 *
 * A delete for everyone erases the messages here and queues the request in one transaction, then
 * flushes the control outbox in the application scope: leaving the chat right after the tap does
 * not cancel the send, and a device that is offline keeps the request owed until it can go.
 */
@Singleton
class DeleteMessagesUseCase @Inject constructor(
    private val repository: MessageDeletionRepository,
    private val flush: FlushControlOutboxUseCase,
    @ApplicationScope private val scope: CoroutineScope,
    private val sync: SentSync = SentSync.None,
) {

    /** Removes [messageIds] of [conversationId] from this device only; how many went and how many stay. */
    suspend fun forMe(conversationId: String, messageIds: List<String>): DeleteForMeResult {
        val wireIds = sync.wireIdsOf(conversationId, messageIds)
        val result = repository.deleteForMe(conversationId, messageIds)
        if (result.removed > 0) sync.localDelete(conversationId, wireIds)
        return result
    }

    /**
     * Asks the other side of [conversationId] to remove [messageIds] and erases them here. All or
     * nothing: 0 when any one of them is not ours to delete for everyone, or the chat takes none.
     */
    suspend fun forEveryone(conversationId: String, messageIds: List<String>): Int {
        val deleted = repository.deleteForEveryone(conversationId, messageIds)
        if (deleted > 0) scope.launch { flush(FlushCause.Chat(conversationId)) }
        return deleted
    }
}
