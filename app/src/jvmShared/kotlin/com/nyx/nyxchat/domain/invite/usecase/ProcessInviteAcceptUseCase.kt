package com.nyx.nyxchat.domain.invite.usecase

import com.nyx.nyxchat.domain.control.InviteVerificationCodec
import com.nyx.nyxchat.domain.control.usecase.ApplyDefaultChatTimerUseCase
import com.nyx.nyxchat.domain.control.usecase.OwePeerProfileUseCase
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.model.DidCommTypes
import com.nyx.nyxchat.domain.repository.ContactRepository
import com.nyx.nyxchat.domain.repository.ContactVerificationRepository
import com.nyx.nyxchat.domain.repository.MessageRepository
import com.nyx.nyxchat.domain.whistle.ReceiveDidFactory
import com.nyx.nyxchat.utils.DisplayNameSanitizer
import com.nyx.nyxchat.utils.isStoreFailure
import com.nyx.nyxchat.utils.logging.Logger
import com.nyx.nyxchat.utils.logging.redact
import kotlinx.coroutines.CancellationException
import org.json.JSONException
import org.json.JSONObject
import javax.inject.Inject

/**
 * The scanner's side of pairing: turns the PENDING DIRECT conversation it created for a scanned QR
 * code ACTIVE when the inviter's INVITE-ACCEPT arrives.
 *
 * An accept is bound to exactly one PENDING row by two DIDs:
 *  - `from` is the QR code's DID, the inviter's pairwise DID. Navia's sender proof binds it to the
 *    frame: its unpack returns no accept whose sender it did not prove, so such a frame touches no
 *    conversation or contact.
 *  - `to[0]` is our own pairwise DID on that row. Scanning the same QR code twice leaves one
 *    PENDING row per scan, all with the same peer and each with its own DID of ours, and the
 *    inviter answers only the INVITE it accepted. The row whose own DID is `to[0]` is that one.
 *
 * The row goes ACTIVE once (a compare-and-set from PENDING), and only then is the peer written to
 * Contacts. When the accept says `shown` and the row's code was read with the camera, the same write
 * verifies the chat, and it takes the chat's pair secret from the accept's `pair`
 * ([ContactVerificationRepository.activateScan]). The other PENDING rows for the same peer are removed: the inviter answers one scan per
 * code (it refuses every other scan once an accept is recorded, and burns the nonce when the accept
 * commits), so they can never go live, and left in place they would keep their DIDs advertised to
 * the mediator until the wait for an accept ends. A message is filed by its `from` alone, so one of the
 * peer's messages that arrived before this accept may sit in such a row; it moves to the row that went live
 * rather than being deleted with the other. Each row is removed only if it is still PENDING when
 * the delete runs, so an accept can never remove a row that is ACTIVE.
 *
 * Known limitation: the `delivered` receipt for such a message is not recovered. The receipt goes
 * out when the message is stored, from our DID on the row it was filed in
 * ([MessageRepository.sendDeliveredReceipt]). That row can be a sibling the accept is not
 * addressed to when the QR code was scanned twice and the peer's message arrived ahead of its
 * accept. The receipt then comes from a DID the inviter never paired with, so the inviter matches
 * it to no conversation and never applies it, and the peer keeps a single tick on that message.
 * The message itself is kept: the fold moves it to the row that went live. Nothing re-sends the
 * receipt from the live row's DID.
 *
 * A word code's accept also carries `known`, the owner's recognition tags. When one is the tag of a chat
 * of this device, the new chat is the same person as that one: the new chat is folded into the old one
 * and the old one's peer is told ([ContactVerificationRepository.mergeChats]), with no question asked. A
 * QR or link accept carries none, since the code's owner published its tags before the scan.
 *
 * The handler applies an accept before the next inbound frame is dispatched, so the peer's first
 * messages, which follow the accept, already find the leftover rows gone.
 *
 * `body.nonce` is required, because it is part of the frame's wire format, but it is not compared
 * with the nonce in the QR code: the inviter echoes it back, and the sender proof on `from`
 * already binds the accept to the QR code's DID. Late delivery is accepted, with no age check,
 * because a genuine accept can sit in the mediator's queue indefinitely and refusing it would
 * leave the inviter's side ACTIVE and this side PENDING.
 *
 * Only a top-level INVITE-ACCEPT is read. No genuine frame reaches the handler as a forward: Navia
 * wraps every peer message in a `routing/2.0/forward` addressed to the mediator, and the mediator
 * unwraps it before it delivers. A forward that does reach the handler was built to be read here,
 * and its attachment is plaintext the outer frame's sender proof says nothing about; such a frame
 * is not an INVITE-ACCEPT.
 */
class ProcessInviteAcceptUseCase @Inject constructor(
    private val messageRepository: MessageRepository,
    private val contactRepository: ContactRepository,
    private val contactVerification: ContactVerificationRepository,
    private val applyDefaultChatTimer: ApplyDefaultChatTimerUseCase,
    private val owePeerProfile: OwePeerProfileUseCase,
    private val receiveDids: ReceiveDidFactory,
    private val newContactRings: com.nyx.nyxchat.domain.devices.NewContactRings = com.nyx.nyxchat.domain.devices.NewContactRings.None,
) {

    companion object {
        private const val TAG = "INVITE_FLOW_RECEIVER"
        private const val UNKNOWN_SENDER = "Unknown"
    }

    sealed class Result {
        data class Success(val conversationId: String, val senderName: String) : Result()
        data class Error(val message: String) : Result()
        object NotInviteAccept : Result()
    }

    /**
     * Process incoming DIDComm message and handle INVITE-ACCEPT.
     *
     * @return [Result.NotInviteAccept] for any other type, and [Result.Error] for an INVITE-ACCEPT
     *   whose sender is not authenticated, which stops the handler before INVITE parsing.
     */
    suspend operator fun invoke(didCommMessage: String): Result {
        return try {
            Logger.d(TAG, "[SENDER] 🔍 PARSING MESSAGE FOR INVITE-ACCEPT")
            val messageJson = JSONObject(didCommMessage)

            val messageType = messageJson.optString("type", "")
            Logger.d(TAG, "[SENDER] 🏷️ Type: '$messageType'")

            if (messageType != DidCommTypes.INVITE_ACCEPT) {
                return Result.NotInviteAccept
            }
            Logger.i(TAG, "[SENDER] 🎯 INVITE-ACCEPT MESSAGE!")

            // Parse the INVITE-ACCEPT
            parseInviteAccept(messageJson)
        } catch (e: JSONException) {
            // Only a frame that cannot be read is a result. A failure of a conversation lookup or
            // write propagates, so the inbound journal keeps the frame instead of ACKing an accept
            // that never activated its conversation.
            Logger.e(TAG, "[SENDER] ❌ PARSE ERROR: ${e.javaClass.simpleName}")
            // By type only: org.json quotes the frame it could not read, and the handler logs this
            Result.Error("Failed to parse INVITE-ACCEPT: ${e.javaClass.simpleName}")
        }
    }

    /**
     * Parse INVITE-ACCEPT fields and update conversation status
     */
    private suspend fun parseInviteAccept(acceptJson: JSONObject): Result {
        Logger.i(TAG, "[SENDER] 📝 PARSING INVITE-ACCEPT FIELDS")

        val body = acceptJson.optJSONObject("body")
            ?: return Result.Error("Missing message body")

        // Required by the wire format, never compared: the inviter echoes the QR code's nonce, and
        // the sender proof on `from` already binds this accept to the QR code's DID.
        val nonce = body.optString("nonce", "")

        // "ime" is the peer's display name: attacker-controlled text on its way into local
        // storage and the contact list, so it is bounded here rather than trusted.
        val senderName = DisplayNameSanitizer.cut(body.optString("ime", ""), DisplayNameSanitizer.MAX_CODE_POINTS)
            .ifBlank { UNKNOWN_SENDER }
        val from = acceptJson.optString("from", "")
        // Our own pairwise DID on the row this accept answers.
        val myDid = acceptJson.optJSONArray("to")?.optString(0, "").orEmpty()

        Logger.d(TAG, "[SENDER] 📝 Nonce: ${redact(nonce)}")
        Logger.d(TAG, "[SENDER] 🆔 From DID: ${redact(from)}")

        if (nonce.isBlank() || from.isBlank() || myDid.isBlank()) {
            return Result.Error("Missing required fields")
        }

        Logger.i(TAG, "[SENDER] 🔍 SEARCHING FOR PENDING CONVERSATION")

        val candidates = messageRepository.findPendingDirectConversations(from)
        val conversation = candidates.firstOrNull { candidate ->
            candidate.participants.firstOrNull { it.isCurrentUser }?.userId == myDid
        }
        if (conversation == null) {
            // Fixed text: both DIDs came in on this frame, and neither belongs in a log.
            Logger.w(TAG, "[SENDER] No PENDING conversation matches this INVITE-ACCEPT")
            val active = repairContactOfActiveRow(from, myDid, senderName)
            // A replay of an accept that went ACTIVE and died before its merge was made
            active?.let { mergeIntoKnownChat(it.id, body, from, nonce) }?.let { return Result.Success(it, senderName) }
            return Result.Error("No pending conversation for this invite")
        }

        // Update status to ACTIVE with optimistic locking (only if currently PENDING)
        // This prevents race conditions if duplicate INVITE-ACCEPT messages arrive
        Logger.i(TAG, "[SENDER] 🔄 UPDATING CONVERSATION TO ACTIVE WITH OPTIMISTIC LOCK...")
        // The accept's `shown` says the code never left its screen. It is a claim of the proven
        // sender, and it verifies the contact only on a row whose code this device read with its
        // camera; the activation is one write, so the row is never ACTIVE and unverified by a crash
        val updateSuccess = contactVerification.activateScan(
            conversationId = conversation.id,
            shown = InviteVerificationCodec.parseShown(body),
            pair = InviteVerificationCodec.parsePair(body),
        )

        if (!updateSuccess) {
            Logger.w(TAG, "[SENDER] ⚠️ Conversation was not PENDING or already processed (race condition avoided)")
            val active = repairContactOfActiveRow(from, myDid, senderName)
            active?.let { mergeIntoKnownChat(it.id, body, from, nonce) }?.let { return Result.Success(it, senderName) }
            return Result.Error("Conversation was already activated or not in PENDING state")
        }

        Logger.i(TAG, "[SENDER] 🎉 CONVERSATION UPDATED TO ACTIVE!")

        receiveDids.bind(myDid, conversation.id)
        applyDefaultChatTimer(conversation.id, byPerson = false)

        removeSiblingPendingConversations(
            siblings = candidates.filter { it.id != conversation.id },
            activatedConversationId = conversation.id,
        )

        var kept = conversation.id
        try {
            storeContact(conversation, from, senderName)
            Logger.i(TAG, "[SENDER] ✅ INVITE-ACCEPT PROCESSED")
            mergeIntoKnownChat(conversation.id, body, from, nonce)?.let { kept = it }
        } finally {
            // Behind both, so that the chat goes out with its contact and is not one that was folded; owed after a failure too, since the
            // accept that runs again finds the chat active and owes nothing
            newContactRings.contactActive(kept)
            owePeerProfile(kept, handshake = true)
        }
        return Result.Success(kept, senderName)
    }

    /**
     * Folds [conversationId] into the chat of this device that the accept's `known` tags name.
     *
     * @return the chat that stays, or null when the accept named none or the merge was not done.
     */
    private suspend fun mergeIntoKnownChat(conversationId: String, body: JSONObject, from: String, nonce: String): String? {
        val known = InviteVerificationCodec.parseKnown(body) ?: return null
        val chat = contactVerification.recognise(known, from, nonce, excluding = conversationId, includingBlocked = false) ?: return null
        if (!contactVerification.mergeChats(keeping = chat.conversationId, folding = conversationId)) return null
        Logger.i(TAG, "[SENDER] The new chat is a contact's - folded into the old one")
        return chat.conversationId
    }

    /**
     * The connection is live, so the peer belongs in Contacts. The name the user typed for them
     * when scanning beats the one the peer sent about itself; the peer's own name is only a
     * fallback for a conversation that never captured one.
     *
     * Best-effort: the conversation is already ACTIVE and the chat works without a contact row, so
     * only a store that failed is thrown: the accept then runs again and stores it ([repairContactOfActiveRow]).
     */
    private suspend fun storeContact(conversation: Conversation, from: String, senderName: String) {
        val knownName = conversation.participants
            .firstOrNull { !it.isCurrentUser }
            ?.displayName
            ?.takeIf { it.isNotBlank() }
            ?: senderName
        try {
            contactRepository.upsertDirectContact(
                conversationId = conversation.id,
                peerDid = from,
                displayName = knownName,
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (e.isStoreFailure()) throw e
            Logger.w(TAG, "[SENDER] Could not store the new contact: ${e.javaClass.simpleName}")
        }
    }

    /**
     * A redelivered accept whose row is already ACTIVE: the process may have died after the row
     * went ACTIVE and before its contact was stored, so our DID is bound and the contact written again
     * (an upsert, so a stored one is only refreshed), as `InviteRepositoryImpl` does for the accepting
     * side. Only a DIRECT ACTIVE row of this peer on our own DID counts. The accept itself is still
     * refused, unless the row's merge was still owed: the accept's `known` tags are read again and the merge is done.
     */
    private suspend fun repairContactOfActiveRow(from: String, myDid: String, senderName: String): Conversation? {
        return try {
            val active = messageRepository.findConversationByParticipantDid(from)?.takeIf {
                it.type == ConversationType.DIRECT &&
                    it.status == ConversationStatus.ACTIVE &&
                    it.participants.firstOrNull { participant -> participant.isCurrentUser }?.userId == myDid &&
                    it.participants.firstOrNull { participant -> !participant.isCurrentUser }?.userId == from
            } ?: return null
            receiveDids.bind(myDid, active.id)
            storeContact(active, from, senderName)
            active
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (e.isStoreFailure()) throw e
            Logger.w(TAG, "[SENDER] Could not look for the active row: ${e.javaClass.simpleName}")
            null
        }
    }

    /**
     * Removes the other PENDING DIRECT rows for the peer whose accept just activated
     * [activatedConversationId], moving any message already filed in one of them to that row.
     *
     * Each is a second scan of the same QR code. The inviter answers one scan per code, so none of
     * them can go live. The repository re-checks each row's status inside the
     * delete, so a row that went ACTIVE since [siblings] was read is kept and not counted.
     *
     * Best effort, one row at a time. A row that cannot be removed stays PENDING and hidden. It
     * catches none of the peer's later messages, because routing prefers the ACTIVE row
     * ([MessageRepository.findConversationByParticipantDid]), but its DID stays advertised to the
     * mediator until the PENDING TTL runs out.
     */
    private suspend fun removeSiblingPendingConversations(
        siblings: List<Conversation>,
        activatedConversationId: String,
    ) {
        if (siblings.isEmpty()) return

        var removed = 0
        for (sibling in siblings) {
            try {
                if (messageRepository.removePendingDirectConversation(sibling.id, moveMessagesTo = activatedConversationId)) {
                    removed++
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // The type only: a throwable passed to Logger skips its sanitiser.
                Logger.w(TAG, "[SENDER] Could not remove a sibling PENDING conversation: ${e.javaClass.simpleName}")
            }
        }
        Logger.i(TAG, "[SENDER] Removed $removed of ${siblings.size} sibling PENDING conversation(s)")
    }
}
