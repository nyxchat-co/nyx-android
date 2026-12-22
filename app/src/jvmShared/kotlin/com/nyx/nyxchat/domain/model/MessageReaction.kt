package com.nyx.nyxchat.domain.model

/**
 * One person's reaction to one message: [reactorDid] is the DID the reaction came from in the
 * chat, ours included, and [at] the reactor's counter, which orders the reactions of a message.
 * A removed reaction is not one.
 */
data class MessageReaction(
    val messageId: String,
    val reactorDid: String,
    val emoji: String,
    val at: Long,
) {
    // Names a message and a person in a chat
    override fun toString(): String = "MessageReaction(redacted)"
}
