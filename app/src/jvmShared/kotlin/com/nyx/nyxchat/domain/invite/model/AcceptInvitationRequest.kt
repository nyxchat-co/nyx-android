package com.nyx.nyxchat.domain.invite.model

/**
 * Request to accept a connection invitation
 */
data class AcceptInvitationRequest(
    val inviteId: String,
    val senderDid: String,
    val senderName: String,
    // My pairwise DID (from INVITE's "to" field)
    val receiverDid: String,
)
