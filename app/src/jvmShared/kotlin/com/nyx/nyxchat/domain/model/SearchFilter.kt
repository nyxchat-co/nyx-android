package com.nyx.nyxchat.domain.model

/**
 * Enum representing different search filter options in the search screen.
 * Used to filter search results by type (Messages, Groups, People).
 * [EVERYTHING] finds chats by name and messages of every kind at once, for a list that shows no filters.
 */
enum class SearchFilter(val displayNameKey: String) {
    MESSAGES("filter_messages"),
    GROUPS("filter_groups"),
    PEOPLE("filter_people"),
    EVERYTHING("filter_all"),
}
