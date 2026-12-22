package com.nyx.nyxchat.domain.repository

import com.nyx.nyxchat.domain.model.MessageReaction
import kotlinx.coroutines.flow.Flow

/**
 * The reactions held on a chat's messages, read from `message_reactions`: ours and everyone
 * else's, the ones that arrived as `reaction` frames and the ones we tapped. Setting ours is
 * [ControlOutboxRepository.react], since it is written together with the frames it owes.
 */
interface MessageReactionRepository {

    /**
     * The reactions on the messages of [conversationId], oldest first, which ends when the app locks.
     * A removed reaction is not one. Emits again as one is added, replaced or removed, and drops the
     * reactions of a message that is deleted or expires.
     */
    fun observeReactions(conversationId: String): Flow<List<MessageReaction>>
}
