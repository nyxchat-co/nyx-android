package com.nyx.nyxchat.domain.model

/**
 * Domain model representing a recent contact.
 * Used for displaying recently contacted users in search.
 */
data class RecentContact(
    val userId: String,
    val displayName: String,
    val avatarUrl: String?,
    val lastContactedAt: Long,
)
