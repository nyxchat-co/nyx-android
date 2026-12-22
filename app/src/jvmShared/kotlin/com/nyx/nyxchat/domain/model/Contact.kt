package com.nyx.nyxchat.domain.model

/**
 * Domain model representing a contact that can be selected for starting new chats.
 * Used in the New Contact screen for displaying available contacts.
 */
data class Contact(
    val id: String,
    val displayName: String,
    val avatarUrl: String?,
    val isSelected: Boolean = false,
)
