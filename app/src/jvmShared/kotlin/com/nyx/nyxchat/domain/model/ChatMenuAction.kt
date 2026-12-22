package com.nyx.nyxchat.domain.model

/**
 * Actions available in the chat screen's own menu. The chat list and the Whistles list offer
 * [ConversationAction]s instead.
 */
enum class ChatMenuAction {
    CHAT,
    MUTE,
    UNMUTE,
    DELETE,

    /** In-conversation search; offered only by the chat screen's own menu. */
    SEARCH,
}
