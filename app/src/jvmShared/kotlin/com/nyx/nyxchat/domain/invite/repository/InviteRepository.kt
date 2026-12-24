package com.nyx.nyxchat.domain.invite.repository

import com.nyx.nyxchat.domain.control.KnownTags
import com.nyx.nyxchat.domain.invite.model.AcceptInvitationRequest
import com.nyx.nyxchat.domain.invite.model.AcceptInvitationResult
import com.nyx.nyxchat.domain.invite.model.CodeTake
import com.nyx.nyxchat.domain.invite.model.ConnectionInvitation
import com.nyx.nyxchat.domain.invite.model.InvitationRejectionReason
import com.nyx.nyxchat.domain.invite.model.InviteCode
import com.nyx.nyxchat.domain.invite.model.PendingConnection
import com.nyx.nyxchat.domain.model.InviteKeys
import kotlinx.coroutines.flow.Flow

/**
 * Repository interface for managing invitations
 */
interface InviteRepository {
    /**
     * Generate a shareable invitation link/code
     */
    suspend fun generateInviteLink(contactName: String): Result<String>

    /**
     * Makes a one-time word code (`docs/protocols/word-codes.md`): a second invite of its own, with its own DID, whose
     * payload is sealed in a mediator slot for 24 hours. The words are returned once and kept nowhere. A failure after
     * the DID exists withdraws it. It revokes nothing, except the oldest code nobody has requested when the mediator's
     * cap of live slots is reached. The code made is the one [revokeLastShownCode] revokes.
     */
    suspend fun createInviteCode(): Result<InviteCode>

    /**
     * Puts the payment mark on the DID of every invite that can still be answered, when this account has tokens: a free
     * account that scans one has none to pay with. Nobody waits for it, and what fails is tried again on the next connection.
     */
    fun markInvites()

    /**
     * Revokes the word code of [nonce]: its slot is dropped, then its record and DID are withdrawn. A code that is
     * gone already counts as revoked. A slot that could not be reached is remembered and dropped again on the next connect.
     *
     * @return false when the slot could not be reached or the record not removed
     */
    suspend fun revokeInviteCode(nonce: String): Boolean

    /** Revokes the code [createInviteCode] made last, which survives leaving the screen and the process. True when there is none. */
    suspend fun revokeLastShownCode(): Boolean

    /**
     * The first INVITE for the word code of [nonce] came from [senderDid] with [note]: the code answers that sender
     * alone from now on.
     *
     * @return whether [senderDid] owns the request now; false for a QR code, a declined code or one another sender has requested
     */
    suspend fun recordCodeRequest(nonce: String, senderDid: String, note: String?): Boolean

    /** The owner declined the request for the word code of [nonce]: it is answered no more, and nothing is sent. */
    suspend fun declineCodeRequest(nonce: String)

    /**
     * Takes the slot [code] names with [claim], from our own DID [via], and opens it. The same claim asks again after a
     * lost answer and gets the blob again, so a failed take is resumed with the claim it started with. Nothing is shown
     * or sent before this; a code whose slot does not commit to it is [CodeTake.Invalid]. A failure inside is
     * [CodeTake.Unavailable]. [code] and [claim] stay the caller's to wipe.
     */
    suspend fun takeInviteCode(code: ByteArray, via: String, claim: ByteArray): CodeTake

    /** [did], a receive DID that came to nothing (a failed take), is advertised closed and, as a mailbox, closed on the mediator. */
    suspend fun withdrawInviteDid(did: String)

    /**
     * Accept a connection invitation.
     *
     * @param request The invitation acceptance request
     * @return [AcceptInvitationResult.Success] with the new conversation id, or a typed failure.
     * Rejections carry an [InvitationRejectionReason] rather than a message, so the UI can render
     * them in the user's locale. Success comes only once the mediator has confirmed it handled the
     * INVITE-ACCEPT, or when this invitation's accept was already committed. A Failed result
     * leaves the invitation acceptable, so the caller may retry; one that failed after the
     * INVITE-ACCEPT may have gone out is also finished by [resumeUnconfirmedAccepts].
     */
    suspend fun acceptInvitation(request: AcceptInvitationRequest): AcceptInvitationResult

    /**
     * Finishes every accept whose INVITE-ACCEPT may have gone out but was never confirmed by the
     * mediator: an unconfirmed send the user did not retry, an invitation dismissed after one, a
     * process that died before the confirmation. Each is sent again and committed like
     * [acceptInvitation]; the scanner applies an accept once, so a repeat changes nothing there.
     * Each has [com.nyx.nyxchat.constants.AppConstants.Invite.UNCONFIRMED_ACCEPT_TTL_MS] from the
     * moment it was recorded, even past its QR code's TTL; one older than that is left alone.
     * Does nothing while the socket is not connected.
     *
     * Runs in the background, so it never opens the secure store the app lock closes: a pass whose
     * own read or write finds it closed stops there, sends no cue on [unconfirmedAccepts], and
     * leaves every accept it had not finished recorded as it was for the next connection. When
     * only the send's confirmation finds it closed, the send counts as unconfirmed and cues one
     * more pass, which stops at its first read.
     *
     * @param onCommitted called with the conversation of each accept as soon as it is committed,
     * which is when that conversation is active. A pass cancelled at a later accept has already
     * reported the ones before it.
     * @return how many accepts were committed
     */
    suspend fun resumeUnconfirmedAccepts(onCommitted: (conversationId: String) -> Unit): Int

    /** [resumeUnconfirmedAccepts] for the accepts sent from [mailboxDid] alone, whose own link has just come up. Nothing of another mailbox is sent. */
    suspend fun resumeUnconfirmedAcceptsFrom(mailboxDid: String, onCommitted: (conversationId: String) -> Unit): Int

    /**
     * Emits each time an accept ends unfinished with its INVITE-ACCEPT possibly out: not confirmed
     * by the mediator, or confirmed but not committed here. A cue to run [resumeUnconfirmedAccepts]
     * again soon. On a socket that stays up (a confirmation lost behind a decode backlog, say) the
     * next authenticated connect can be hours away, while the scanner may already show the chat as
     * live.
     *
     * Hot, with no replay: an emission nobody collects is dropped, which is safe because every
     * authenticated connect resumes each recorded accept anyway. Emissions a slow collector has not
     * taken yet are merged into one.
     */
    val unconfirmedAccepts: Flow<Unit>

    /**
     * Send AUTH message to a scanned contact's DID
     * @param myDid My DID generated for this contact
     * @param contactDid The contact's DID from scanned QR
     * @return Result<String> Success with response or failure with error
     */
    suspend fun sendAuthMessage(myDid: String, contactDid: String): kotlin.Result<String>

    /**
     * Send INVITE message to a scanned contact
     * @param myDid My DID generated for this contact
     * @param contactDid The contact's DID from scanned QR
     * @param nonce The nonce from scanned QR
     * @param contactName My name to send to the contact
     * @param keys The `rk` of the scanned QR: the contact's keys but for the ML-KEM key, which is fetched from the mediator and checked against `kh`
     * @param kem The ML-KEM key a one-time word code carried, already checked against `kh`; null fetches it from the mediator
     * @param note The optional note of a word-code request, which goes in the INVITE's body
     * @return Result<String> Success with response or failure with error
     */
    suspend fun sendInviteMessage(
        myDid: String,
        contactDid: String,
        nonce: String,
        contactName: String,
        keys: InviteKeys,
        kem: ByteArray? = null,
        note: String? = null,
    ): kotlin.Result<String>

    /**
     * The recognition tags the code of [codeDid] and [nonce] publishes at the mediator (`docs/protocols/whistles.md`,
     * "Contact verification"), read from our own DID [via] (a mailbox asks on its own link) and opened with the code.
     * Null for any failure, an unreadable or missing blob included: a code that cannot be recognised is answered as a
     * stranger's.
     */
    suspend fun fetchKnownTags(codeDid: String, nonce: String, via: String): KnownTags?

    /** The QR codes still in their 24 hours, or with an accept still to be finished, that were never exported: a `contact-confirm` proves that its sender read one of them off this screen. */
    suspend fun shownCodes(): List<ShownCode>

    /**
     * Records that the code carrying [nonce] has left the screen it was shown on: its link was shared
     * or its image was. Set for good, because a code that was never exported can be held only by a
     * device that saw the screen, which is what an in-person verification rests on. Call it before
     * the code leaves, and let it leave only when this returns true.
     *
     * A record that already has an accept recorded is left as it is: that scan has been answered, so
     * a later export changes nothing about it, and the claim the accept made stays the one the retry
     * repeats. A nonce with no record (burned or swept) needs nothing.
     *
     * @return false when the record could not be read or written, so the export must not go ahead.
     */
    suspend fun markExported(nonce: String): Boolean

    /**
     * Look up the pending connection this device created when it generated a QR code carrying
     * [nonce].
     *
     * @return the record, or null when no such nonce was ever offered by this device (or the
     * record is unusable). Absence is the signal that an INVITE is unsolicited.
     * @throws Exception when the secure store could not be read, which says nothing about the
     * record: the caller must not take it for absence.
     */
    suspend fun findPendingConnection(nonce: String): PendingConnection?

    /**
     * Delete the pending connection stored under [nonce].
     *
     * Called once an invitation is accepted so the nonce cannot be replayed. Ignoring an
     * invitation deliberately leaves the record in place until it expires, so the same QR code
     * can still be scanned. The record's pairwise DID is then advertised again as it stands: with
     * no conversation on it, that is the closing advertise of a revoked invite
     * (`docs/protocols/push.md`, "Advertise attributes and hints"). The invitations stored for the nonce go with it: none of
     * them could be accepted any more.
     */
    suspend fun deletePendingConnection(nonce: String): kotlin.Result<Unit>

    /**
     * Pairwise DID of every pending connection this device offered that has not expired (the QR
     * codes a scanner may still answer with an INVITE), and of every one whose recorded accept can
     * still be finished ([resumeUnconfirmedAccepts]): that scanner may already be writing to it.
     * Distinct.
     *
     * Read-only: expired records are left for [sweepExpiredInvites].
     */
    suspend fun pendingInviteDids(): List<String>

    /**
     * Those of [pendingInviteDids] that have had [com.nyx.nyxchat.constants.AppConstants.Invite.INVITE_KEY_TTL_MS]
     * and only wait: for our answer to a stored request, or to be dropped. One with a recorded accept is not among
     * them, since that accept is still to be finished. Read-only.
     */
    suspend fun waitingInviteDids(): List<String>

    /**
     * Keeps on the pending record of the accept that made the chat of [ourDid] and [peerDid] that this chat folds into
     * [oldChatId], for a `contact-merge` that came before the chat was ACTIVE. The accept does the fold once the chat is
     * active. Not taken under the accept's lock: the frame is handled while the accept waits for the mediator.
     *
     * @return whether an accept of that peer on that DID is recorded and the merge was kept on it.
     */
    suspend fun parkMerge(ourDid: String, peerDid: String, oldChatId: String): Boolean

    /** [pendingInviteDids], but any failure to read the index or a record throws: for a caller that closes what no invite holds. */
    suspend fun pendingInviteDidsStrict(): List<String>

    /** The DIDs of the records [pendingInviteDidsStrict] leaves out: expired and not yet swept by [sweepExpiredInvites], so their DIDs may still be bound on the mediator. Any failure to read throws. */
    suspend fun expiredInviteDidsStrict(): List<String>

    /**
     * Removes every pending connection past its time, except one whose recorded accept can
     * still be finished, with the invitations stored for it, and asks for each removed offer's
     * pairwise DID to be advertised again as it now stands: with no conversation on it, the closing advertise of an expired invite
     * (`docs/protocols/push.md`, "Advertise attributes and hints"). That advertise goes out on the advertise writer's own scope,
     * best effort, and only on a connection whose session lists `push/1`.
     *
     * [generateInviteLink] sweeps once the socket is connected, and the re-advertise pass of a
     * connection that lists `push/1` sweeps at its start. Skipped while an accept runs; the next
     * sweep takes it.
     */
    suspend fun sweepExpiredInvites()

    /**
     * Removes every pending connection that no request can reach any more: [PendingConnection.answeredUntil] was
     * before [since], no request is stored for it and no accept is recorded on it. The caller has had a connection
     * up since [since] for long enough that whatever the mediator still held for the DID has come, so a request made
     * in time would be stored by now. Until then the record keeps the DID, and the socket it is received on, in use.
     *
     * A removed mailbox is closed on the mediator; any other DID is left to the caller to advertise as closed.
     *
     * @param receivedOn whether the connection the caller speaks of carries a DID
     * @return the DIDs of the removed records; none while an accept runs, or when a store cannot be read
     */
    suspend fun dropUnansweredInvites(since: Long, receivedOn: suspend (did: String) -> Boolean): List<String>

    /**
     * Stores an incoming INVITE the user has still to answer, so the handler that parsed it can
     * finish and the frame be ACKed: the accept modal reads it from here after the PIN. The same
     * invitation (nonce and sender) stored again changes nothing.
     *
     * @return true when this call stored it, false when it was already waiting
     */
    suspend fun storePendingInvitation(invitation: ConnectionInvitation): Boolean

    /**
     * The invitations waiting for the user's answer, oldest first, re-emitted on each change. Rows
     * whose pending connection is gone or expired can no longer be accepted, and are removed when the
     * flow starts.
     */
    fun observePendingInvitations(): Flow<List<ConnectionInvitation>>

    /**
     * The user answered the invitation of [inviteId] from [senderDid], by ignoring it or by
     * accepting it: it is not offered again. An accept also removes the other scans of the same
     * nonce ([acceptInvitation]).
     */
    suspend fun removePendingInvitation(inviteId: String, senderDid: String)
}

/** A code this device shows: its [nonce] and the pairwise DID [did] it was made for. */
class ShownCode(val nonce: String, val did: String) {
    // The DID and the nonce name the code
    override fun toString(): String = "ShownCode"
}
