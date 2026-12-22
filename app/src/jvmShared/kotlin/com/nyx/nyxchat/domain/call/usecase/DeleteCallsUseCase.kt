package com.nyx.nyxchat.domain.call.usecase

import com.nyx.nyxchat.domain.call.CallLogRepository
import javax.inject.Inject

/** Removes calls from this device's log. The peer is not told. */
class DeleteCallsUseCase @Inject constructor(private val repository: CallLogRepository) {
    suspend operator fun invoke(callIds: List<String>) = repository.delete(callIds)

    suspend fun forContact(conversationId: String) = repository.deleteFor(conversationId)

    suspend fun all() = repository.clear()
}
