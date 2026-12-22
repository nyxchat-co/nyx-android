package com.nyx.nyxchat.domain.model

/**
 * Enum representing different search filter options in the search screen.
 * Used to filter search results by type (Messages, Groups, People).
 */
enum class SearchFilter(val displayNameKey: String) {
    MESSAGES("filter_messages"),
    GROUPS("filter_groups"),
    PEOPLE("filter_people"),
}
