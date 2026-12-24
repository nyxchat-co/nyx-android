package com.nyx.nyxchat.domain.invite.usecase

import com.nyx.nyxchat.domain.invite.model.ConnectionInvitation
import com.nyx.nyxchat.domain.invite.model.InvitationRejectionReason
import com.nyx.nyxchat.domain.invite.repository.InviteRepository
import com.nyx.nyxchat.domain.model.DidCommTypes
import com.nyx.nyxchat.domain.model.InboundReceivedAt
import com.nyx.nyxchat.utils.DisplayNameSanitizer
import com.nyx.nyxchat.utils.logging.Logger
import com.nyx.nyxchat.utils.logging.redact
import org.json.JSONException
import org.json.JSONObject
import javax.inject.Inject

/**
 * Use case to process incoming invitation messages from WebSocket.
 *
 * Parses DIDComm INVITE messages and creates [ConnectionInvitation] objects.
 *
 * Only a top-level INVITE is read. No genuine frame reaches the handler as a forward: Navia wraps
 * every peer message in a `routing/2.0/forward` addressed to the mediator, and the mediator unwraps
 * it before it delivers. A forward that does reach the handler was built to be read here, and its
 * attachment is plaintext the outer frame's sender proof says nothing about. Such a frame is not an
 * invitation and is dropped like any other type.
 *
 * ## The sender is proven
 * `from` is the DID the new conversation is bound to and every later message is sent to. It is a
 * plaintext header chosen by whoever built the frame, so Navia's unpack returns an INVITE only
 * when `from` is the DID of the key that authcrypted it: a frame whose sender is not proven gets no
 * pending-connection lookup, no modal and no reply, because it never reaches this class.
 *
 * ## Why parsing is not enough
 * A pairwise DID is not a secret: it travels in a QR code and through the mediator. Showing the
 * accept modal for any INVITE addressed to one of our DIDs would let anyone who learned a pairwise
 * DID summon that modal at will. So a parsed INVITE is only surfaced when it can be matched back
 * to a pending connection *this device* created — same nonce, same pairwise DID, sent while the code
 * was still valid. Everything else is dropped without a modal and without a reply.
 *
 * ## When it was sent
 * This device may see the INVITE days after it was sent, so the code's lifetime is judged by when the
 * mediator took the frame ([InboundReceivedAt.of]). The sender cannot set that time. A frame that carries
 * none counts as sent now.
 *
 * An INVITE that fails any check above is dropped without a word.
 */
class ProcessIncomingInvitationUseCase @Inject constructor(
    private val inviteRepository: InviteRepository,
) {

    companion object {
        private const val TAG = "INVITE_FLOW"

        /** The most code points of a request's note that are kept. */
        const val MAX_NOTE_CODE_POINTS = 140
    }

    sealed class Result {
        data class Success(val invitation: ConnectionInvitation) : Result()

        data class Error(val message: String) : Result()

        /**
         * A syntactically valid INVITE that this device did not solicit. Handled silently:
         * no modal, no reply, nothing that would confirm the DID is live.
         */
        data class Rejected(val reason: InvitationRejectionReason) : Result()
    }

    /**
     * Process incoming DIDComm message and extract invitation data.
     *
     * @return [Result.Error] for anything that is not an INVITE and for an INVITE whose sender is
     *   not authenticated; the handler logs both quietly and shows nothing.
     */
    suspend operator fun invoke(didCommMessage: String): Result {
        return try {
            Logger.d(TAG, "[RECEIVER] 🔍 PARSING MESSAGE")
            val messageJson = JSONObject(didCommMessage)

            val messageType = messageJson.optString("type", "")
            Logger.d(TAG, "[RECEIVER] 🏷️ Type: '$messageType'")

            if (messageType != DidCommTypes.INVITE) {
                return Result.Error("Not an invitation message - type was: '$messageType'")
            }
            Logger.i(TAG, "[RECEIVER] 🎯 INVITE MESSAGE DETECTED!")

            // Parse the invitation
            when (val parsed = parseInvitation(messageJson)) {
                is Result.Success -> validate(parsed.invitation, InboundReceivedAt.of(messageJson))
                else -> parsed
            }
        } catch (e: JSONException) {
            // Only a frame that cannot be read is a result. A failure of the pending-connection
            // lookup propagates, so the inbound journal keeps the frame instead of ACKing an
            // INVITE that was never judged.
            Logger.e(TAG, "[RECEIVER] ❌ PARSE ERROR: ${e.javaClass.simpleName}")
            // By type only: org.json quotes the frame it could not read, and the handler logs this
            Result.Error("Failed to parse invitation: ${e.javaClass.simpleName}")
        }
    }

    /**
     * Match a parsed invitation against the pending connection this device created when it
     * generated the QR code that carries [ConnectionInvitation.inviteId] as its nonce.
     *
     * @param receivedAt when the mediator took the INVITE, or null when the frame does not say
     */
    private suspend fun validate(invitation: ConnectionInvitation, receivedAt: Long?): Result {
        val pending = inviteRepository.findPendingConnection(invitation.inviteId)

        if (pending == null) {
            Logger.w(TAG, "[RECEIVER] 🚫 INVITE dropped - no pending connection for this nonce")
            return Result.Rejected(InvitationRejectionReason.UNKNOWN_NONCE)
        }

        if (!pending.matchesInvitedDid(invitation.receiverDid)) {
            Logger.w(
                TAG,
                "[RECEIVER] 🚫 INVITE dropped - addressed to ${redact(invitation.receiverDid)}, " +
                    "expected ${redact(pending.myPairwiseDid)}",
            )
            return Result.Rejected(InvitationRejectionReason.DID_MISMATCH)
        }

        val now = System.currentTimeMillis()
        if (pending.isExpired(now) || (receivedAt ?: now) > pending.answeredUntil) {
            Logger.w(TAG, "[RECEIVER] 🚫 INVITE dropped - pending connection expired")
            return Result.Rejected(InvitationRejectionReason.EXPIRED)
        }

        if (pending.isCode) {
            // A word code is answered by its requester alone, and a declined or already requested code shows
            // nothing more. Each of these is silent, so nothing says a contact entered it.
            val refusal = when {
                pending.declined -> InvitationRejectionReason.CODE_DECLINED
                pending.requestedBy != null && pending.requestedBy != invitation.senderDid -> InvitationRejectionReason.CODE_ANOTHER_REQUEST
                else -> null
            }
            if (refusal != null) {
                Logger.w(TAG, "[RECEIVER] 🚫 INVITE dropped - one-time code ($refusal)")
                return Result.Rejected(refusal)
            }
            if (pending.isAcceptedForAnotherSender(invitation.senderDid)) return Result.Rejected(InvitationRejectionReason.ANOTHER_SCAN_ACCEPTED)
            // Two requests judged side by side: the store settles which one owns the code
            if (!inviteRepository.recordCodeRequest(invitation.inviteId, invitation.senderDid, invitation.note)) {
                return Result.Rejected(InvitationRejectionReason.CODE_ANOTHER_REQUEST)
            }
            return Result.Success(invitation)
        }

        if (pending.isAcceptedForAnotherSender(invitation.senderDid)) {
            // A second scan of the same QR code, arriving after the first one was answered. That
            // accept may be live on the scanner already, so this one is never offered.
            Logger.w(TAG, "[RECEIVER] 🚫 INVITE dropped - this code was already answered for another scan")
            return Result.Rejected(InvitationRejectionReason.ANOTHER_SCAN_ACCEPTED)
        }

        Logger.i(TAG, "[RECEIVER] ✅ INVITE matched a pending connection")
        return Result.Success(invitation.copy(note = null))
    }

    /**
     * Parse invitation fields from the invitation JSON
     */
    private fun parseInvitation(invitationJson: JSONObject): Result {
        Logger.i(TAG, "[RECEIVER] 📝 PARSING INVITATION FIELDS")

        // Extract required fields
        val body = invitationJson.optJSONObject("body")
        if (body == null) {
            return Result.Error("Missing message body")
        }

        val nonce = body.optString("nonce", "")
        val from = invitationJson.optString("from", "")

        // "ime" is the sender's display name. It is attacker-controlled text that gets rendered in
        // the accept modal, so it is bounded here rather than trusted to be reasonable. Truncating
        // beats rejecting: an over-long name is a display problem, not an identity problem.
        val senderName = DisplayNameSanitizer.sanitize(body.optString("ime", ""))
            .ifBlank { "Unknown" }

        // Extract "to" field (my pairwise DID from the INVITE)
        val toArray = invitationJson.optJSONArray("to")
        val myPairwiseDid = if (toArray != null && toArray.length() > 0) {
            toArray.getString(0)
        } else {
            ""
        }

        Logger.d(TAG, "[RECEIVER] 📝 Nonce: ${redact(nonce)}")
        Logger.d(TAG, "[RECEIVER] 🆔 From DID (sender): ${redact(from)}")
        Logger.d(TAG, "[RECEIVER] 📮 To DID (my pairwise): ${redact(myPairwiseDid)}")

        if (nonce.isBlank() || from.isBlank() || myPairwiseDid.isBlank()) {
            return Result.Error("Missing required invitation fields (nonce, from, or to)")
        }

        val invitation = ConnectionInvitation(
            inviteId = nonce,
            senderName = senderName,
            senderDid = from,
            receiverDid = myPairwiseDid,
            message = "Wants to connect with you",
            timestamp = System.currentTimeMillis(),
            // The note of a word-code request: bounded and cleaned like the name, and dropped again for a QR code's pending
            note = DisplayNameSanitizer.sanitize(body.optString("note", ""), MAX_NOTE_CODE_POINTS).ifBlank { null },
        )

        return Result.Success(invitation)
    }
}
