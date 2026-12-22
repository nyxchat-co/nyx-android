package com.nyx.nyxchat.domain.message.usecase

import com.nyx.nyxchat.domain.repository.MessageLifetimeRepository
import com.nyx.nyxchat.domain.repository.ViewOnceOpen
import javax.inject.Inject

/**
 * Takes the one look at a received view-once photo or video. True goes to exactly one caller, once;
 * the viewer shows the item only on that answer and closes it out with [ConsumeViewOnceUseCase]
 * when it leaves.
 */
class OpenViewOnceUseCase @Inject constructor(
    private val lifetime: MessageLifetimeRepository,
) {
    suspend operator fun invoke(messageId: String): Boolean = lifetime.openViewOnce(messageId) == ViewOnceOpen.OPENED
}
