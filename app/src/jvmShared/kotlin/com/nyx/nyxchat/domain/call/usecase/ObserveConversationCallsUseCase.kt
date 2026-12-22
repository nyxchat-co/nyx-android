package com.nyx.nyxchat.domain.call.usecase

import com.nyx.nyxchat.domain.call.CallLogRepository
import com.nyx.nyxchat.domain.call.CallLogRow
import kotlinx.coroutines.flow.Flow
import javax.inject.Inject

class ObserveConversationCallsUseCase @Inject constructor(private val repository: CallLogRepository) {
    operator fun invoke(conversationId: String): Flow<List<CallLogRow>> = repository.observeFor(conversationId)
}
