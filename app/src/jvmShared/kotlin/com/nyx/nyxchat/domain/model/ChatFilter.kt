package com.nyx.nyxchat.domain.model

/**
 * Enum representing different conversation filter options in the chats screen.
 * Used to filter conversations by type (All, Messages, Groups) or by what is unread.
 */
enum class ChatFilter(val displayNameKey: String) {
    ALL("filter_all"),
    MESSAGES("filter_messages"),
    GROUPS("filter_groups"),
    UNREAD("filter_unread"),
}
