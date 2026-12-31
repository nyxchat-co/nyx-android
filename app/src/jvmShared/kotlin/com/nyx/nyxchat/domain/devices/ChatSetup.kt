package com.nyx.nyxchat.domain.devices

import kotlinx.coroutines.flow.Flow

/** Why a chat takes no message on this linked device yet. */
enum class ChatSetup {
    /** A chat the link brought: it is written in on the main device. */
    NOT_SET_UP,

    /** A chat made after the link, which waits its turn for a mailbox here. */
    BEING_SET_UP,
}

fun interface ChatSetups {

    /**
     * What keeps the person from writing in [conversationId] on this device, anew at each change: null on the main device, below Maximum, and
     * from the moment the chat has a DID of this device.
     */
    fun observe(conversationId: String): Flow<ChatSetup?>
}

class ObserveChatSetupUseCase @javax.inject.Inject constructor(private val setups: ChatSetups) {
    operator fun invoke(conversationId: String): Flow<ChatSetup?> = setups.observe(conversationId)
}
