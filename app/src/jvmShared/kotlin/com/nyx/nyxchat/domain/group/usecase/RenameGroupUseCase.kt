package com.nyx.nyxchat.domain.group.usecase

import com.nyx.nyxchat.di.ApplicationScope
import com.nyx.nyxchat.domain.control.usecase.FlushControlOutboxUseCase
import com.nyx.nyxchat.domain.repository.ControlOutboxRepository
import com.nyx.nyxchat.domain.repository.FlushCause
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Renames a group we created and sends the new name to its members. The change is stored with its
 * system line and queued in one transaction, then the outbox is flushed in the application scope,
 * so leaving the chat right after does not cancel the send. Only the creator may rename: the
 * repository refuses anyone else.
 */
class RenameGroupUseCase @Inject constructor(
    private val controlOutbox: ControlOutboxRepository,
    private val flush: FlushControlOutboxUseCase,
    @ApplicationScope private val scope: CoroutineScope,
) {
    suspend operator fun invoke(groupId: String, name: String): Boolean {
        val renamed = controlOutbox.renameGroup(groupId, name)
        if (renamed) scope.launch { flush(FlushCause.Chat(groupId)) }
        return renamed
    }
}
