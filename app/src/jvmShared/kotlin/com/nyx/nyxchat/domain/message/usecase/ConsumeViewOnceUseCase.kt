package com.nyx.nyxchat.domain.message.usecase

import com.nyx.nyxchat.domain.repository.MessageLifetimeRepository
import javax.inject.Inject

/**
 * Deletes the item of a view-once message once it has been looked at: its file, its picture and the
 * cache of both. The row stays as the "Opened" line. Safe to call again.
 */
class ConsumeViewOnceUseCase @Inject constructor(
    private val lifetime: MessageLifetimeRepository,
) {
    suspend operator fun invoke(messageId: String) = lifetime.consumeViewOnce(messageId)
}
