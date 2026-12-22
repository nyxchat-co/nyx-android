package com.nyx.nyxchat.domain.invite.model

/**
 * Outcome of accepting a connection invitation.
 *
 * Accepting is the irreversible step of the pairing flow, so its failure modes are modelled
 * explicitly instead of being flattened into an exception message the UI would have to display
 * verbatim.
 */
sealed interface AcceptInvitationResult {
    /**
     * The invitation was accepted and a conversation now exists. [alreadyAccepted] is set when an
     * earlier attempt made it: this call only found it, so nothing about a new chat applies.
     */
    data class Success(val conversationId: String, val alreadyAccepted: Boolean = false) : AcceptInvitationResult

    /** The invitation failed validation against our pending connections. */
    data class Rejected(val reason: InvitationRejectionReason) : AcceptInvitationResult

    /** The socket is not authenticated, and nothing was packed or sent: the person can try again online. */
    data object NeedsConnection : AcceptInvitationResult

    /** Something else went wrong — network, packing, storage. */
    data class Failed(val message: String?) : AcceptInvitationResult
}
