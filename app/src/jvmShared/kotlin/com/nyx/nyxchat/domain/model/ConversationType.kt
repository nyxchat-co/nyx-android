package com.nyx.nyxchat.domain.model

/**
 * Type of conversation
 */
enum class ConversationType {
    DIRECT, // One-on-one chat with a person
    GROUP, // Group chat with multiple people
    WHISTLE, // Chat with company/organization (news outlets, NGOs, etc.)
    NOTE_TO_SELF, // The account's own notes: stored here and synced to the account's other devices only
}
