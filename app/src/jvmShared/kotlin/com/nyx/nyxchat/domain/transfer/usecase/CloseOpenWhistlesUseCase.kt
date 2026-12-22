package com.nyx.nyxchat.domain.transfer.usecase

import com.nyx.nyxchat.domain.chats.usecase.GetConversationsIncludingHiddenUseCase
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.model.Result
import com.nyx.nyxchat.domain.whistle.model.WhistleCloseReason
import com.nyx.nyxchat.domain.whistle.usecase.CloseWhistleUseCase
import com.nyx.nyxchat.utils.logging.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import javax.inject.Inject

/**
 * Closes every open or pending whistle, hidden ones included, before the old phone is erased:
 * whistle threads never move to the new phone, so the organisation is told the source left. Best effort and bounded: a close
 * that fails is skipped, and the whole pass stops after [BUDGET_MILLIS].
 */
class CloseOpenWhistlesUseCase @Inject constructor(
    private val getConversations: GetConversationsIncludingHiddenUseCase,
    private val closeWhistle: CloseWhistleUseCase,
) {
    /** The number of whistles closed. */
    suspend operator fun invoke(budgetMillis: Long = BUDGET_MILLIS): Int {
        var closed = 0
        withTimeoutOrNull(budgetMillis) {
            val open = try {
                getConversations().first().filter { it.type == ConversationType.WHISTLE && it.status != ConversationStatus.CLOSED }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.w(TAG, "Whistles not listed: ${e.javaClass.simpleName}")
                emptyList()
            }
            for (whistle in open) {
                try {
                    if (closeWhistle(whistle.id, WhistleCloseReason.SOURCE_LEFT) is Result.Success) closed++
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Logger.w(TAG, "A whistle was not closed: ${e.javaClass.simpleName}")
                }
            }
        }
        return closed
    }

    companion object {
        /** A close goes over Tor: its link may need up to a minute to come up, so the pass is longer than a clearnet one. */
        const val BUDGET_MILLIS = 90_000L
        private const val TAG = "CloseOpenWhistles"
    }
}
