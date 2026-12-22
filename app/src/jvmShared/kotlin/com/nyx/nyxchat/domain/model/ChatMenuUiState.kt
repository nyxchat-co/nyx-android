package com.nyx.nyxchat.domain.model

/**
 * UI state for the sheet of one conversation, opened from a recent contact.
 * Simple state management for pure UI functionality.
 */
data class ChatMenuUiState(
    val shouldShowModal: Boolean = false,
    val selectedConversation: Conversation? = null,
)
