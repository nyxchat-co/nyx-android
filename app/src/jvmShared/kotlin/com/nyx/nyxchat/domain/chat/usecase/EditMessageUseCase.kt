package com.nyx.nyxchat.domain.chat.usecase

import com.nyx.nyxchat.di.ApplicationScope
import com.nyx.nyxchat.domain.chat.EditOutcome
import com.nyx.nyxchat.domain.control.usecase.FlushControlOutboxUseCase
import com.nyx.nyxchat.domain.model.LinkPreview
import com.nyx.nyxchat.domain.model.Mention
import com.nyx.nyxchat.domain.repository.ControlOutboxRepository
import com.nyx.nyxchat.domain.repository.FlushCause
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Edits a message of ours: the text is replaced here and the edit queued for the other side
 * in one transaction, then the control outbox is flushed in the application scope, so leaving the
 * chat right after Send does not cancel the send, and a device that is offline keeps the edit owed
 * until it can go.
 */
@Singleton
class EditMessageUseCase @Inject constructor(
    private val repository: ControlOutboxRepository,
    private val flush: FlushControlOutboxUseCase,
    @ApplicationScope private val scope: CoroutineScope,
) {

    suspend operator fun invoke(messageId: String, text: String, linkPreview: LinkPreview?, mentions: List<Mention> = emptyList()): EditOutcome {
        val outcome = repository.editMessage(messageId, text, linkPreview, mentions)
        if (outcome == EditOutcome.EDITED) scope.launch { flush(FlushCause.Message(messageId)) }
        return outcome
    }
}
