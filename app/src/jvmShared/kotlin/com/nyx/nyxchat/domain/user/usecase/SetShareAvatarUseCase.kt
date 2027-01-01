package com.nyx.nyxchat.domain.user.usecase

import com.nyx.nyxchat.di.ApplicationScope
import com.nyx.nyxchat.domain.control.usecase.FlushControlOutboxUseCase
import com.nyx.nyxchat.domain.repository.ControlOutboxRepository
import com.nyx.nyxchat.domain.repository.FlushCause
import com.nyx.nyxchat.domain.sync.SentSync
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import javax.inject.Inject

/** Turns our picture on or off for one contact; the contact is owed the picture or its removal. */
class SetShareAvatarUseCase @Inject constructor(
    private val controlOutbox: ControlOutboxRepository,
    private val flush: FlushControlOutboxUseCase,
    @ApplicationScope private val scope: CoroutineScope,
    private val sync: SentSync = SentSync.None,
) {
    suspend operator fun invoke(conversationId: String, share: Boolean): Boolean {
        if (!controlOutbox.setShareAvatar(conversationId, share)) return false
        scope.launch {
            // Queued first, as the flush waits on the contact; it then leaves behind the contact's frame too
            if (!share) sync.conversationsChanged(listOf(conversationId), shareAvatar = false)
            flush(FlushCause.Chat(conversationId))
        }
        return true
    }
}
