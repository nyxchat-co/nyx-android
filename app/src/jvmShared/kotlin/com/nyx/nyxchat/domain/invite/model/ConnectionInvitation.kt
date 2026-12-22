package com.nyx.nyxchat.domain.invite.model

/**
 * Represents a connection invitation received from another user
 */
data class ConnectionInvitation(
    val inviteId: String,
    val senderName: String,
    val senderDid: String,
    val receiverDid: String, // My pairwise DID (from INVITE's "to" field)
    val message: String? = null,
    val timestamp: Long,
    val expiresAt: Long? = null,
    /** The optional note of a request made with a one-time word code: peer text, bounded and cleaned. Never set for a QR code. */
    val note: String? = null,
    /** The request came to a one-time word code of ours, not to a QR code. */
    val fromCode: Boolean = false,
)
