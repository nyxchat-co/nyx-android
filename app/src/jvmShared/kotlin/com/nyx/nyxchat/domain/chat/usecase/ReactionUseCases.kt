package com.nyx.nyxchat.domain.chat.usecase

import com.nyx.nyxchat.di.ApplicationScope
import com.nyx.nyxchat.domain.chat.ReactionOutcome
import com.nyx.nyxchat.domain.chat.ReactionUsage
import com.nyx.nyxchat.domain.control.usecase.FlushControlOutboxUseCase
import com.nyx.nyxchat.domain.model.MessageReaction
import com.nyx.nyxchat.domain.repository.ControlOutboxRepository
import com.nyx.nyxchat.domain.repository.FlushCause
import com.nyx.nyxchat.domain.repository.MessageReactionRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

/** The reactions on the messages of a chat, for the strip under each bubble. */
@Singleton
class ObserveReactionsUseCase @Inject constructor(
    private val repository: MessageReactionRepository,
) {
    operator fun invoke(conversationId: String): Flow<List<MessageReaction>> = repository.observeReactions(conversationId)
}

/**
 * Reacts to a message with an emoji, or takes the reaction back when it is the one we hold:
 * the reaction is stored and queued for the other side in one transaction, then the control outbox
 * is flushed in the application scope, so leaving the chat right after the tap does not cancel the
 * send, and a device that is offline keeps the reaction owed until it can go.
 */
@Singleton
class ReactToMessageUseCase @Inject constructor(
    private val repository: ControlOutboxRepository,
    private val usage: ReactionUsage,
    private val flush: FlushControlOutboxUseCase,
    @ApplicationScope private val scope: CoroutineScope,
) {

    suspend operator fun invoke(messageId: String, emoji: String): ReactionOutcome {
        val outcome = repository.react(messageId, emoji)
        if (outcome == ReactionOutcome.SET) usage.record(emoji)
        if (outcome != ReactionOutcome.REFUSED) scope.launch { flush(FlushCause.Message(messageId)) }
        return outcome
    }
}
