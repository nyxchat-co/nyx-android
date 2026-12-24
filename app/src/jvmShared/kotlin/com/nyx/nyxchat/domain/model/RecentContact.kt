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
    /** Colours the avatar: the id of the direct chat with this person, else their DID in the group they were found in. */
    val avatarSeed: String = userId,
    /** The picture the chat list draws for this person: their direct chat's, or the one their member row shows in the group they were found in. */
    val avatar: AvatarRef? = null,
)
