package com.nyx.nyxchat.domain.invite.model

/**
 * Why an incoming invitation was refused.
 *
 * A typed reason rather than a message string: the refusal is decided in the data layer but has to
 * be shown to the user in one of eleven locales, so the wording belongs to the UI layer and only
 * the reason crosses the boundary.
 */
enum class InvitationRejectionReason {
    /** No pending connection was ever stored under this nonce — the invitation was unsolicited. */
    UNKNOWN_NONCE,

    /** The nonce is ours, but the invitation names a different pairwise DID than we published. */
    DID_MISMATCH,

    /** The INVITE was sent after the code ran out, or the pending connection is past its time. */
    EXPIRED,

    /**
     * The nonce is ours, but an accept of another INVITE carrying it (a second scan of the same QR
     * code) may already have reached that INVITE's sender. See
     * [PendingConnection.isAcceptedForAnotherSender].
     */
    ANOTHER_SCAN_ACCEPTED,

    /** The owner declined the request for this one-time word code; nothing was sent, and it is answered no more. */
    CODE_DECLINED,

    /** The word code was already requested by another sender; the first request is the only one shown. */
    CODE_ANOTHER_REQUEST,

    /** Nothing receives on the requester's DID any more: they deleted the chat, or their app gave up waiting. */
    REQUESTER_GONE,
}
