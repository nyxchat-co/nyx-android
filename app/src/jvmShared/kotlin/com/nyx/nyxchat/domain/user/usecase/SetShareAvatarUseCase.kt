package com.nyx.nyxchat.domain.user.usecase

import com.nyx.nyxchat.di.ApplicationScope
import com.nyx.nyxchat.domain.control.usecase.FlushControlOutboxUseCase
import com.nyx.nyxchat.domain.repository.ControlOutboxRepository
import com.nyx.nyxchat.domain.repository.FlushCause
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import javax.inject.Inject

/** Turns our picture on or off for one contact; the contact is owed the picture or its removal. */
class SetShareAvatarUseCase @Inject constructor(
    private val controlOutbox: ControlOutboxRepository,
    private val flush: FlushControlOutboxUseCase,
    @ApplicationScope private val scope: CoroutineScope,
) {
    suspend operator fun invoke(conversationId: String, share: Boolean): Boolean {
        if (!controlOutbox.setShareAvatar(conversationId, share)) return false
        scope.launch { flush(FlushCause.Chat(conversationId)) }
        return true
    }
}
