package com.nyx.nyxchat.domain.whistle.usecase

import com.nyx.nyxchat.domain.model.AppError
import com.nyx.nyxchat.domain.model.Result
import com.nyx.nyxchat.domain.whistle.model.WhistleCloseReason
import com.nyx.nyxchat.domain.whistle.repository.WhistleRepository
import javax.inject.Inject

/** Closes a whistle from the source side (`reason = source_left` unless stated otherwise). */
class CloseWhistleUseCase @Inject constructor(
    private val whistleRepository: WhistleRepository,
) {
    suspend operator fun invoke(
        conversationId: String,
        reason: WhistleCloseReason = WhistleCloseReason.SOURCE_LEFT,
    ): Result<Unit> {
        if (conversationId.isBlank()) {
            return Result.Error(AppError.ValidationError("Conversation id is required"))
        }
        return whistleRepository.closeWhistle(conversationId, reason)
    }
}
