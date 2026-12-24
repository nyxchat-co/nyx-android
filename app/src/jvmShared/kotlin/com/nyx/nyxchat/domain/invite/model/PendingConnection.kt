package com.nyx.nyxchat.domain.invite.model

import com.nyx.nyxchat.constants.AppConstants

/**
 * A connection this device offered by generating a QR code, stored until the scanner's INVITE
 * arrives (or the record expires).
 *
 * This is the record an incoming INVITE is validated against: it proves *we* minted the nonce and
 * the pairwise DID the INVITE is addressed to, so a stranger who merely learned a pairwise DID
 * cannot make the accept modal appear.
 */
data class PendingConnection(
    /** The pairwise DID published in the QR code — the INVITE must be addressed to it. */
    val myPairwiseDid: String,
    /** Our mediator-facing DID at the time the QR was generated. */
    val myServerDid: String,
    /** The nonce published in the QR code; also the storage key for this record. */
    val nonce: String,
    /** The name we labelled this pending contact with. */
    val contactName: String,
    /** When the QR code was generated, epoch millis. */
    val createdAt: Long,
    /**
     * The sender whose INVITE this device is accepting, once an INVITE-ACCEPT to it may have gone
     * out: recorded right before the send and removed with the record when the accept is
     * committed. Null while no accept has been sent. While it is set, the nonce is answered for
     * that sender alone ([isAcceptedForAnotherSender]), and the accept is finished from it when
     * the mediator never confirmed it.
     */
    val acceptedSenderDid: String? = null,
    /** The name that sender gave in its INVITE, kept with [acceptedSenderDid]. */
    val acceptedSenderName: String? = null,
    /**
     * When [acceptedSenderDid] was recorded, epoch millis. The time left to finish that accept
     * counts from here ([hasLiveAccept]), not from [createdAt].
     */
    val acceptedAt: Long? = null,
    /**
     * True once the code has left the screen it was shown on: shared or copied as a link, or its
     * image shared. Set for good; it only ever turns true. A code that was never exported can be
     * held only by a device that saw the screen, which is what an in-person verification rests on.
     */
    val exported: Boolean = false,
    /** A QR code or link, or a one-time word code (`docs/protocols/word-codes.md`). */
    val kind: Kind = Kind.QR,
    /** When the slot of a [Kind.CODE] expires at the mediator, epoch millis; 0 for a QR code. */
    val expiresAt: Long = 0L,
    /** The mediator slot id of a [Kind.CODE], kept to drop it on a refresh. */
    val slotId: String? = null,
    /** The DID whose INVITE a [Kind.CODE] first answered; no other sender's INVITE for it is shown after. */
    val requestedBy: String? = null,
    /** The note of that INVITE, shown in the accept modal. Peer text: bounded and cleaned when it was read. */
    val requestNote: String? = null,
    /** The owner declined the request of a [Kind.CODE]: it is answered no more, and nothing was sent. */
    val declined: Boolean = false,
    /**
     * The secret this code's chat will share with the contact, 32 random bytes in unpadded base64url,
     * minted with the code. It goes in the INVITE-ACCEPT and is kept on the chat, where it tags the
     * contact for recognition. Secret: never logged.
     */
    val pairSecret: String? = null,
    /**
     * The chat a verified `contact-merge` told the chat of this accept to fold into, kept here because the frame
     * came before the chat was ACTIVE. The accept does the fold once it has activated the chat.
     */
    val mergeInto: String? = null,
) {

    // The pair secret, the nonce and the DIDs name the code and the chat made from it
    override fun toString(): String = "PendingConnection(kind=$kind)"
    enum class Kind { QR, CODE }

    val isCode: Boolean get() = kind == Kind.CODE

    /**
     * True when no request is accepted against this record any more: a QR code older than
     * [AppConstants.Invite.PENDING_REQUEST_TTL_MS], or a word code more than
     * [AppConstants.Invite.CODE_REQUEST_WINDOW_MS] past its slot's expiry. The time past the 24 hours is for a
     * request made in time ([answeredUntil]) that the owner sees late. A recorded accept outlives this
     * ([isExpiredFor]).
     *
     * @param now current time in epoch millis
     */
    fun isExpired(now: Long): Boolean = if (isCode) {
        now - expiresAt > AppConstants.Invite.CODE_REQUEST_WINDOW_MS
    } else {
        now - createdAt > AppConstants.Invite.PENDING_REQUEST_TTL_MS
    }

    /**
     * The last instant an INVITE may reach the mediator and still be answered, in epoch millis. For a QR code or
     * link this is when the mediator drops its ML-KEM key ([AppConstants.Invite.INVITE_KEY_TTL_MS]). The missing key
     * alone does not enforce that: a scanner that fetched it can hold on to it.
     */
    val answeredUntil: Long
        get() = if (isCode) expiresAt + AppConstants.Invite.CODE_REQUEST_WINDOW_MS else createdAt + AppConstants.Invite.INVITE_KEY_TTL_MS

    /**
     * True when an accept is recorded and still has time to be finished: less than
     * [AppConstants.Invite.UNCONFIRMED_ACCEPT_TTL_MS] since [acceptedAt]. A record written before
     * [acceptedAt] existed counts from [createdAt].
     *
     * @param now current time in epoch millis
     */
    fun hasLiveAccept(now: Long): Boolean = acceptedSenderDid != null &&
        now - (acceptedAt ?: createdAt) <= AppConstants.Invite.UNCONFIRMED_ACCEPT_TTL_MS

    /** The last instant a frame to this invite's DID still matters, in epoch millis: [answeredUntil], or the end of a live accept ([hasLiveAccept]). */
    fun writtenToUntil(now: Long): Long = if (hasLiveAccept(now)) {
        maxOf(answeredUntil, (acceptedAt ?: createdAt) + AppConstants.Invite.UNCONFIRMED_ACCEPT_TTL_MS)
    } else {
        answeredUntil
    }

    /**
     * True when an accept of [senderDid]'s INVITE can no longer be made against this record.
     *
     * Until an accept is recorded, this is the record's own time ([isExpired]). Once one is, the nonce
     * is bound to [acceptedSenderDid] alone ([isAcceptedForAnotherSender]), so that time is no longer
     * needed to stop a replay. That sender may already show the chat as live, and its accept has
     * [AppConstants.Invite.UNCONFIRMED_ACCEPT_TTL_MS] from [acceptedAt] to be finished
     * ([hasLiveAccept]), even past the record's own time.
     *
     * @param now current time in epoch millis
     */
    fun isExpiredFor(senderDid: String, now: Long): Boolean = if (acceptedSenderDid != null && acceptedSenderDid == senderDid) {
        !hasLiveAccept(now)
    } else {
        isExpired(now)
    }

    /**
     * True while this record still matters: a request for it can still be accepted, or an accept
     * recorded on it can still be finished.
     *
     * @param now current time in epoch millis
     */
    fun isLive(now: Long): Boolean = !isExpired(now) || hasLiveAccept(now)

    /**
     * True when [invitedDid] is the pairwise DID this pending connection was minted for.
     */
    fun matchesInvitedDid(invitedDid: String): Boolean = myPairwiseDid.isNotBlank() && myPairwiseDid == invitedDid

    /**
     * True when an INVITE-ACCEPT for this nonce may already have reached a sender other than
     * [senderDid]: a second scan of the same QR code, answered first. That sender may already be
     * live, so only it can still be answered.
     */
    fun isAcceptedForAnotherSender(senderDid: String): Boolean = acceptedSenderDid != null && acceptedSenderDid != senderDid
}
