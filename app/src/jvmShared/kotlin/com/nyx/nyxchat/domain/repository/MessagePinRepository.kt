package com.nyx.nyxchat.domain.repository

import com.nyx.nyxchat.domain.model.PinnedMessage
import kotlinx.coroutines.flow.Flow

/**
 * The pins held on a chat's messages, read from `messages`: the ones that arrived as `pin` frames
 * and the ones we set. Setting ours is [ControlOutboxRepository.setPin], since it is written
 * together with the frames it owes.
 */
interface MessagePinRepository {

    /**
     * The pinned messages of [conversationId], newest pin first, which ends when the app locks. A
     * pin past its end is still in the list: the caller reads the clock. Emits again as one is
     * added or removed, and drops the pin of a message that is deleted or expires.
     */
    fun observePins(conversationId: String): Flow<List<PinnedMessage>>
}
