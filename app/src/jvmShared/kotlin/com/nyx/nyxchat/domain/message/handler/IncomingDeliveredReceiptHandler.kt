package com.nyx.nyxchat.domain.message.handler

import com.nyx.nyxchat.domain.message.DeferredReceipts
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.model.DidCommTypes
import com.nyx.nyxchat.domain.model.MessageId
import com.nyx.nyxchat.domain.model.MessageStatus
import com.nyx.nyxchat.domain.repository.GroupRepository
import com.nyx.nyxchat.domain.repository.MessageRepository
import com.nyx.nyxchat.utils.logging.Logger
import com.nyx.nyxchat.utils.logging.redact
import kotlinx.coroutines.CancellationException
import org.json.JSONException
import org.json.JSONObject
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Applies `delivered` receipts to our own outbound messages (`docs/protocols/whistles.md`, "Messages, receipts and the ratchet").
 *
 * The mirror image of the receipt [com.nyx.nyxchat.domain.chat.handler.IncomingChatMessageHandler]
 * sends: a peer that has stored our message answers with
 * `https://didcomm.org/navia/1.0/delivered` and `body.ids`, and each matching row moves
 * `SENDING`/`SENT → DELIVERED`, or `FAILED → DELIVERED` in a direct or whistle conversation.
 *
 * There is no read receipt in this system, by design — `DELIVERED` is as far as a status ever
 * travels off this device.
 *
 * ## What a receipt is allowed to do
 *
 * Routing is not authorisation. The mediator will forward a `delivered` frame from any DID that
 * knows ours, and a receipt flips the status of our own message, which only the peer that stored
 * the message may do. So the sender comes first: `from` is a plaintext DIDComm header chosen by
 * whoever built the frame, and Navia's unpack proves it, returning a message only when `from` is
 * the DID of the key the frame was authenticated with. A receipt whose sender it could not prove
 * never reaches this handler. Three things are checked before a single row moves:
 *
 *  1. `from` has to resolve to a conversation — a pairwise/whistle participant DID, or a group
 *     member's group DID. A stranger's DID resolves to nothing and the receipt moves nothing (it
 *     is held in memory, see below).
 *  2. the message named by each id has to belong to *that* conversation. Otherwise a peer we do
 *     chat with could confirm messages from a conversation they are not in, given the id.
 *  3. the message has to be ours. A receipt names a message its sender received from us, so each id
 *     is looked up as the wire id of a message *we* sent, under the DID we speak as in that
 *     conversation ([MessageRepository.findMessage]). An id is unique per sender, so an inbound
 *     message may carry the same wire id as one of ours, and it is never the one a receipt means:
 *     confirming an inbound message is meaningless and would repaint somebody else's row.
 *
 * With `from` proven, checks 1 and 2 hold a peer to its own conversation. Before Navia 1.4.0 the
 * FFI left `from` unbound to the sender key, and a spoofed `from` stayed harmless because the frame
 * must *also* name a message id: ids are UUID v4 (`docs/protocols/whistles.md`, "Transport: one socket over Tor per whistle"), so a sender holds ids
 * only from conversations it is genuinely in, and check 2 rejects an id from any conversation but
 * the one `from` resolves to. That unguessability stays as a second layer behind the proven
 * sender. Keep ids random: a scheme that makes them sequential or derivable leaves the flag as the
 * only guard.
 *
 * `SENDING` and `SENT` move. A receipt can land while the send path is still working on the row —
 * a group fan-out still packing for later members, or the gap between the socket write and the
 * status write — and the send path settles only from `SENDING` by compare-and-set, so it leaves a
 * `DELIVERED` row as it found it.
 *
 * `FAILED` moves too in a direct or whistle conversation, because an attempt can be marked failed
 * after its frame has left the device: a send cancelled between the socket write and the settle,
 * or a row recovered after a process death. The receipt is credible for the same reasons as any
 * other: checks 1–3 hold, and a frame that never left the device carries an id nobody else holds,
 * so no receipt can name it. In a group, `FAILED` stays for the outbox: one member's receipt says
 * nothing about the members whose copies never left, and the replay reaches them under the same
 * id while the members who already hold it de-duplicate.
 *
 * In a group the receipt also settles the confirming member's own copy
 * ([MessageRepository.markRecipientDelivered], `docs/protocols/groups.md`, "Reliability"), whatever the message's
 * status: from `FAILED` too, since the frame clearly arrived, and also on a message another member
 * confirmed first. The outbox then owes that member nothing.
 *
 * `DELIVERED`/`READ` are terminal — which is also what makes the group rule ("the first member to
 * confirm wins") fall out for free rather than needing a counter.
 *
 * ## A receipt that arrives before its whistle accept
 *
 * An operator's browser sends the receipt for a whistle's first message from the per-thread
 * DID, once it has stored the message, which the source sends after the accept that introduces
 * that DID. Redelivery through a stale socket at the mediator can still bring the receipt first, while the whistle is `PENDING` and the thread DID resolves to nothing.
 * An authenticated receipt with usable ids whose `from` resolves to nothing is therefore held in
 * [DeferredReceipts] under that DID, and the whistle handler calls [replayDeferred] once the accept
 * has been handled. The replay resolves `from` afresh and runs checks 1–3 again, so a held receipt
 * moves exactly what it would have moved had it arrived after the accept, and a stranger's held
 * receipt keeps resolving to nothing until the holder evicts it.
 */
@Singleton
class IncomingDeliveredReceiptHandler @Inject constructor(
    private val messageRepository: MessageRepository,
    private val groupRepository: GroupRepository,
    private val deferredReceipts: DeferredReceipts,
) {

    suspend fun handleMessage(message: String) {
        // Ids taken from the holder for this receipt's sender; put back if a failure interrupts.
        var heldFrom = ""
        var heldInFlight: List<String> = emptyList()
        try {
            val json = JSONObject(message)
            if (json.optString(FIELD_TYPE, "") != DidCommTypes.DELIVERED) {
                // Exact match. Every handler sees every frame, so anything else is the normal
                // case and not an error.
                return
            }

            val from = json.optString(FIELD_FROM, "")
            if (from.isBlank()) {
                Logger.d(TAG, "Receipt with no sender DID ignored")
                return
            }

            val ids = readIds(json)
            if (ids.isEmpty()) {
                Logger.d(TAG, "Receipt with no usable ids ignored")
                return
            }

            val conversation = resolveConversation(from)
            if (conversation == null) {
                // A DID nothing on this device talks to yet. Nothing moves now: a status flips only
                // for a sender that resolves. The ids are held under the DID, because a whistle's
                // thread DID reads exactly like this until its accept lands, and redelivery can
                // bring the receipt first. The replay after the accept runs every check again.
                deferredReceipts.defer(from, ids)
                Logger.d(
                    TAG,
                    "Receipt from ${redact(from)} matches no conversation - ignored, " +
                        "${ids.size} id(s) held for a later accept",
                )
                return
            }

            // A sender that resolves also settles what was held for it: a replay that a failure
            // interrupted put its ids back, and this receipt, from the same DID, is their trigger.
            heldFrom = from
            heldInFlight = deferredReceipts.take(from)
            val toApply = (ids + heldInFlight).distinct()

            // The device of the sender that held the message: its own copy is the one the receipt settles
            val via = json.optString(FIELD_VIA, "").takeIf { it.isNotBlank() }
            val confirmed = applyToConversation(from, conversation, toApply, via)
            if (confirmed == null) {
                // No DID of ours on the conversation, or a receipt claiming to come from us. The
                // held ids can apply no better than the live ones, so they go too.
                heldInFlight = emptyList()
                Logger.d(TAG, "Receipt with no usable sender relationship - ignored")
                return
            }
            heldInFlight = emptyList()

            // A count only: message ids and DIDs are the metadata this app protects.
            Logger.d(TAG, "Delivered receipt moved $confirmed of ${toApply.size} id(s) to DELIVERED")
        } catch (e: CancellationException) {
            // The handler runs on the WebSocket scope; swallowing a cancellation here would keep
            // the coroutine alive past the disconnect that caused it.
            if (heldInFlight.isNotEmpty()) deferredReceipts.defer(heldFrom, heldInFlight)
            throw e
        } catch (e: JSONException) {
            // The same bytes read the same way on every run, so a retry cannot help: settled, and
            // the journal ACKs it. Fixed text only.
            if (heldInFlight.isNotEmpty()) deferredReceipts.defer(heldFrom, heldInFlight)
            Logger.d(TAG, "Unreadable delivered receipt ignored")
        } catch (e: Exception) {
            if (heldInFlight.isNotEmpty()) deferredReceipts.defer(heldFrom, heldInFlight)
            // No identifiers: the type is the most this may say about a frame that failed to parse.
            // Rethrown: the journal keeps the frame PENDING and sends no ACK, so it is handled again.
            Logger.e(TAG, "Exception while handling a delivered receipt: ${e.javaClass.simpleName}")
            throw e
        }
    }

    /**
     * Applies the receipts held for [from] now that something may have bound that DID, and
     * returns how many rows moved to `DELIVERED`.
     *
     * The whistle handler calls this after every accept, with the accept's `from`. The accept is
     * only the trigger: `from` is resolved here afresh, through the same lookup and checks a live
     * receipt meets, so the held ids move only when the repository really did bind that DID. Ids
     * whose DID still resolves to nothing go back to the holder, and so do ids a failure
     * interrupted; a redelivered accept is de-duplicated at dispatch, so their trigger is the next
     * receipt from that DID that resolves, which [handleMessage] drains the holder for. A second
     * application is harmless, because the move is a compare-and-set and `DELIVERED` is terminal.
     */
    suspend fun replayDeferred(from: String): Int {
        val ids = deferredReceipts.take(from)
        if (ids.isEmpty()) return 0

        return try {
            val conversation = resolveConversation(from)
            if (conversation == null) {
                deferredReceipts.defer(from, ids)
                Logger.d(TAG, "Held receipt still matches no conversation - ${ids.size} id(s) kept")
                return 0
            }

            val confirmed = applyToConversation(from, conversation, ids)
            if (confirmed == null) {
                Logger.d(TAG, "Held receipt with no usable sender relationship - ignored")
                return 0
            }

            // A count only, as for a live receipt.
            Logger.d(TAG, "Held receipt moved $confirmed of ${ids.size} id(s) to DELIVERED")
            confirmed
        } catch (e: CancellationException) {
            // Keep the ids for the next receipt from this DID; the WebSocket scope still has to see
            // the cancellation.
            deferredReceipts.defer(from, ids)
            throw e
        } catch (e: Exception) {
            deferredReceipts.defer(from, ids)
            // Rethrown: the whistle accept that triggered the replay fails with it, and the journal handles it again.
            Logger.e(TAG, "Exception while applying held delivered receipts: ${e.javaClass.simpleName}")
            throw e
        }
    }

    /**
     * Applies [ids], wire ids of messages we sent, from [from] to [conversation], checks 2 and 3 per id.
     *
     * @return how many rows moved, or null when the conversation has no DID of ours or [from] is
     *   that DID, which leaves the whole receipt without a sender relationship to act on.
     */
    private suspend fun applyToConversation(from: String, conversation: Conversation, ids: List<String>, via: String? = null): Int? {
        val ourDid = ourDidIn(conversation)
        if (ourDid == null || ourDid == from) return null

        val deliverable = deliverableIn(conversation.type)
        // In a group, `from` is the member whose copy the receipt confirms, or the device of that member it came through. In a
        // direct chat only a linked device has a copy of its own
        val recipientDid = (via ?: from).takeIf { conversation.type == ConversationType.GROUP || via != null }
        var confirmed = 0
        for (id in ids) {
            if (applyReceipt(id, conversation.id, ourDid, deliverable, recipientDid)) confirmed++
        }
        return confirmed
    }

    /**
     * Moves one message from a status in [deliverable] to `DELIVERED` (`SENDING`/`SENT`, plus
     * `FAILED` outside groups), or leaves it exactly as it was. In a group, [recipientDid]'s copy
     * of it moves to `DELIVERED` first, whatever the message's status.
     *
     * @return whether the message's row actually moved.
     */
    private suspend fun applyReceipt(
        messageId: String,
        conversationId: String,
        ourDid: String,
        deliverable: Set<MessageStatus>,
        recipientDid: String?,
    ): Boolean {
        // Unknown ids are ignored (`docs/protocols/whistles.md`, "Messages, receipts and the ratchet"). A receipt for a message this device
        // never had is the ordinary outcome of a reinstall, not an error. The id is the wire id of a
        // message we sent: an inbound row that carries the same id is another sender's, and the
        // lookup never returns it.
        val message = messageRepository.findMessage(ourDid, messageId) ?: return false

        // The receipt only carries authority over the channel it arrived on.
        if (message.conversationId != conversationId) return false

        // The member's own copy, before the status pre-filter: a FAILED copy is settled even when
        // the message is FAILED, and a member who confirms after the first one still leaves the
        // outbox's list of who is owed a replay.
        if (recipientDid != null) messageRepository.markRecipientDelivered(message.id, recipientDid)

        // SENDING and SENT are the statuses a receipt may move, and FAILED outside groups; a
        // group's FAILED row stays for the outbox. DELIVERED and READ are already at or past the
        // target, which is exactly how the first member of a group to confirm wins and the rest
        // no-op. The move itself is a compare-and-set whose from-set the repository picks from
        // the stored conversation type (the group set when that type is unknown), so the
        // pre-filter here only saves a round trip, and the database decides a status that changed
        // since the read above.
        if (message.status !in deliverable) return false

        return messageRepository.markDelivered(message.id)
    }

    /**
     * The statuses a receipt may move in a conversation of [type].
     *
     * A direct or whistle message has a single recipient, so that recipient's receipt settles it
     * even from `FAILED`. A group message goes to every member, and a `FAILED` one is still owed
     * to the members whose copies never left, so the outbox keeps it.
     */
    private fun deliverableIn(type: ConversationType): Set<MessageStatus> = when (type) {
        ConversationType.DIRECT, ConversationType.WHISTLE -> DELIVERABLE_SINGLE_RECIPIENT
        ConversationType.GROUP -> DELIVERABLE
        // Nothing of a note is ever sent, so no receipt can move one
        ConversationType.NOTE_TO_SELF -> emptySet()
    }

    /**
     * Reads `body.ids`: the ids that meet `docs/protocols/whistles.md`, "Transport: one socket over Tor per whistle", capped and de-duplicated.
     *
     * The protocol filter runs first and the cap second, the order the organisation gateway's
     * `parse_ids` reads a receipt in. Only an id inside the protocol can name a stored message, so an id
     * outside it is skipped without a lookup and spends none of the cap, and the rest of the
     * receipt still applies.
     *
     * The cap is the only thing standing between a hostile peer and an unbounded run of database
     * lookups on the receive path — the frame is already decrypted and authenticated as coming
     * from *some* DID by the time it arrives here, which says nothing about its size.
     */
    private fun readIds(json: JSONObject): List<String> {
        val body = json.optJSONObject(FIELD_BODY) ?: return emptyList()
        val ids = body.optJSONArray(FIELD_IDS) ?: return emptyList()

        // One past the cap, so an oversized receipt can be told apart without reading all of it.
        val valid = (0 until ids.length()).asSequence()
            .map { index -> ids.optString(index) }
            .filter(MessageId::isValid)
            .take(MAX_IDS + 1)
            .toList()

        if (valid.size > MAX_IDS) {
            Logger.d(TAG, "Receipt carried more than $MAX_IDS valid ids - applying the first $MAX_IDS")
        }

        return valid.take(MAX_IDS).distinct()
    }

    /**
     * Maps the receipt's `from` DID onto the conversation it is entitled to speak about.
     *
     * Same two-step resolution the chat handler uses, and for the same reason: a pairwise peer
     * (or an organisation's per-thread DID after the whistle accept rebinds it) appears on a
     * conversation's participants, while a group member's group DID appears only in the member
     * table until the roster is known.
     *
     * A whistle that has not been accepted yet resolves to nothing, because the repository's
     * pairwise lookup excludes `PENDING` whistles — which is what keeps the organisation's
     * *shared* opener DID from confirming a message on a thread it does not own. The thread DID
     * resolves once the accept has rebound the organisation participant to it, which is when
     * [replayDeferred] runs.
     */
    private suspend fun resolveConversation(from: String): Conversation? {
        messageRepository.findConversationByParticipantDid(from)?.let { return it }

        // `findGroupIdByMemberDid` never resolves our own group DID (its contract, pinned in
        // GroupRepositoryImplMembersTest). The `ourDid == from` guard in the caller covers it
        // either way.
        val groupId = groupRepository.findGroupIdByMemberDid(from) ?: return null

        return messageRepository.getConversationById(groupId)
    }

    /**
     * The DID this device speaks as inside [conversation] — the `senderId` its outbound rows carry.
     *
     * A group lists every member as a participant, so `isCurrentUser` is not what picks ours out
     * there; the member table is the only record of which group DID is ours.
     */
    private suspend fun ourDidIn(conversation: Conversation): String? = when (conversation.type) {
        ConversationType.GROUP -> groupRepository.getOurGroupDid(conversation.id)
        else -> conversation.participants.firstOrNull { it.isCurrentUser }?.userId
    }

    private companion object {
        const val TAG = "DELIVERED_RECEIPT_FLOW"

        const val FIELD_TYPE = "type"
        const val FIELD_FROM = "from"
        const val FIELD_VIA = "via"
        const val FIELD_BODY = "body"
        const val FIELD_IDS = "ids"

        /** Upper bound on ids honoured from one receipt. */
        const val MAX_IDS = 256

        /** What a receipt moves in any conversation. */
        val DELIVERABLE = setOf(MessageStatus.SENDING, MessageStatus.SENT)

        /** What a receipt moves where its sender is the message's only recipient. */
        val DELIVERABLE_SINGLE_RECIPIENT = DELIVERABLE + MessageStatus.FAILED

        /** Identifiers are truncated to this many characters before they reach a log. */
    }
}
