package com.nyx.nyxchat.domain.model

/**
 * A pinned message as the banner under the chat header shows it: who sent it, what it is, and the
 * pin's counter [pinnedAt], which orders a chat's pins. [until] is when the pin ends, 0 for forever.
 */
data class PinnedMessage(
    val messageId: String,
    val senderId: String,
    val type: MessageType,
    val text: String,
    val pinnedAt: Long,
    val until: Long,
) {
    // Names a message and a person in a chat
    override fun toString(): String = "PinnedMessage(type=$type)"
}
