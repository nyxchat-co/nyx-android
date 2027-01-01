package com.nyx.nyxchat.domain.chat.handler

import com.nyx.nyxchat.domain.control.InboundSync
import com.nyx.nyxchat.domain.group.PendingGroupFrameBuffer
import com.nyx.nyxchat.domain.message.DeliveredReceiptQueue
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.model.DidCommTypes
import com.nyx.nyxchat.domain.model.InboundReceivedAt
import com.nyx.nyxchat.domain.model.Message
import com.nyx.nyxchat.domain.model.MessageId
import com.nyx.nyxchat.domain.model.MessageStatus
import com.nyx.nyxchat.domain.model.MessageText
import com.nyx.nyxchat.domain.model.ReplyToCodec
import com.nyx.nyxchat.domain.notification.IncomingNotifier
import com.nyx.nyxchat.domain.notification.notifyStored
import com.nyx.nyxchat.domain.pay.PayParking
import com.nyx.nyxchat.domain.repository.GroupRepository
import com.nyx.nyxchat.domain.repository.IncomingStore
import com.nyx.nyxchat.domain.repository.MessageRepository
import com.nyx.nyxchat.utils.logging.Logger
import kotlinx.coroutines.CancellationException
import org.json.JSONException
import org.json.JSONObject
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Handles incoming chat messages from WebSocket
 * Saves them to Room database and updates conversation state
 *
 * Also queues the `delivered` receipt for what it stores (`docs/protocols/whistles.md`, "Messages, receipts and the ratchet"), which
 * [DeliveredReceiptQueue] holds a few seconds and sends with the other ids owed to that sender. Only basic
 * chat messages get one, because only they reach this handler — and that is the whole policy:
 * ACKs, receipts themselves, invites, group control frames and the whistle accept/close are
 * routed elsewhere and stay unacknowledged on purpose. Confirming a receipt would loop between
 * two clients forever, and none of the rest carry ids a peer tracks a status against. The
 * `auto_reply` and close-note rows are written by the whistle repository rather than here, so the
 * same structure excludes them: both ids belong to a handshake frame the gateway already knows
 * arrived.
 *
 * The sender is proven before a message gets here: `from` decides which conversation the row is
 * filed in and whose name it is shown under, and Navia's unpack returns a message only when `from`
 * is the DID of the key that authcrypted the frame. A frame whose sender it could not prove never
 * reaches a handler, so nothing is stored for it, the unread count stays as it was, and no receipt
 * goes out.
 *
 * A stored message goes to [IncomingNotifier] by its conversation's kind (`docs/protocols/push.md`, "What a woken app does"):
 * a whistle's as a whistle message, a contact's or a group's as a chat message. A muted
 * conversation notifies nobody, the same as its advertise without the `message` wake. The notifier
 * shows it only while the app is not in the foreground, which is how a message stored over a
 * socket that stays open in the background (decision B) reaches the user.
 */
@Singleton
class IncomingChatMessageHandler internal constructor(
    private val messageRepository: MessageRepository,
    private val groupRepository: GroupRepository,
    private val incomingNotifier: IncomingNotifier,
    private val receipts: DeliveredReceiptQueue,
    private val pendingFrames: PendingGroupFrameBuffer,
    private val parking: PayParking = PayParking(),
    private val clock: () -> Long,
) {
    @Inject
    constructor(
        messageRepository: MessageRepository,
        groupRepository: GroupRepository,
        incomingNotifier: IncomingNotifier,
        receipts: DeliveredReceiptQueue,
        pendingFrames: PendingGroupFrameBuffer,
        parking: PayParking = PayParking(),
    ) : this(messageRepository, groupRepository, incomingNotifier, receipts, pendingFrames, parking, System::currentTimeMillis)

    companion object {
        private const val TAG = "CHAT_MESSAGE_FLOW"
    }

    /**
     * Handle incoming chat message from WebSocket.
     *
     * A failure is logged and rethrown, so the inbound journal keeps the frame for a retry rather
     * than ACKing a message that was never stored. A frame that is not a chat message, or that
     * fails a check, returns without a throw: it can never succeed, and its ACK settles it.
     */
    suspend fun handleMessage(message: String) {
        try {
            val messageJson = JSONObject(message)
            val messageType = messageJson.optString("type", "")

            if (messageType != DidCommTypes.CHAT_MESSAGE) {
                return // Not a chat message, skip silently
            }

            // Extract message details
            val messageId = messageJson.optString("id", "")
            // Set only on a message our own other device sent, which the sync applier hands over as ours
            val ownConversationId = InboundSync.conversationOf(messageJson)
            val from = messageJson.optString("from", "")
            // A frame of a linked device of the sender: its receipt goes to that device, the one that sent it
            val receiptTo = messageJson.optString("via", "").ifBlank { from }
            val bodyContent = messageJson.optString("body", "")
            // When the mediator took it from the sender, so a message that waited while this device
            // was offline sits where it was sent; the arrival time when there is none
            val timestamp = InboundReceivedAt.timestampOf(messageJson, clock())

            // The id becomes this row's wire id, so it has to meet `docs/protocols/whistles.md`, "Transport: one socket over Tor per whistle"
            // like it does on the organisation gateway. InboundPipeline.dispatch already drops a
            // message whose id does not; this covers a raw frame that reaches the handler past
            // that gate, and treats such an id like a missing one.
            if (!MessageId.isValid(messageId) || from.isBlank()) {
                Logger.e(TAG, "Invalid message: missing or malformed required fields")
                return
            }

            // A replayed message has to add nothing a second time. The journal replays a frame
            // whose first run died part way, and bumping the conversation timestamp and unread
            // count again resurfaces a conversation the user has already read. A message is
            // identified by its sender and the id the sender gave it: two members of a group may
            // pick the same id, and both messages are stored. What is stored under this pair is
            // this message, replayed, and only its receipt, which the first run may not have sent,
            // goes out again (the sender's compare-and-set takes it once).
            val existing = messageRepository.findMessage(from, messageId)
            if (existing != null) {
                if (ownConversationId == null) replayed(existing, receiptTo, messageId)
                return
            }

            val conversation = if (ownConversationId != null) messageRepository.getConversationById(ownConversationId) else resolveConversation(from)
            if (conversation == null) {
                // A group member whose roster has not arrived yet: kept, and handled again once it does
                pendingFrames.hold(messageJson, from, messageId)
                return
            }
            val conversationId = conversation.id

            // A message this device deleted or let expire stays gone when its sender sends it again
            // (a resend after a ratchet reset): no row, no unread, no notification, no receipt.
            if (messageRepository.isTombstoned(from, messageId)) {
                Logger.d(TAG, "Message with a tombstone dropped")
                return
            }

            // Create message entity. senderId is the DID the message came from: a pairwise DID
            // for a 1:1 chat, a member's group DID for a group. Either way it matches a
            // participant on the conversation, which is how the UI resolves it to a name.
            //
            // A reply's body is an object holding the text and the quote; a plain body comes back
            // as it arrived (see ReplyToCodec.splitBody). Whistle threads come through here as well.
            val (text, replyTo, linkPreview, timer, mentions) = ReplyToCodec.splitBody(
                bodyContent,
                isWhistle = conversation.type == ConversationType.WHISTLE,
                isGroup = conversation.type == ConversationType.GROUP,
            )
            if (MessageText.isOverReceivedBudget(text)) {
                Logger.w(TAG, "Chat text over the budget dropped")
                return
            }

            // The row keeps the random local id createTextMessage mints; the frame's id is its wire
            // id, which only has to be unique per sender.
            val incomingMessage = Message.createTextMessage(
                conversationId = conversationId,
                senderId = from,
                content = text,
            ).copy(
                replyTo = replyTo,
                linkPreview = linkPreview,
                mentions = mentions,
                wireId = messageId,
                timestamp = timestamp,
                status = if (ownConversationId != null) MessageStatus.SENT else MessageStatus.DELIVERED,
                // The message's own lifetime; its clock starts when the chat is read
                ttlSecs = timer?.secs?.takeIf { it > 0 },
            )

            // Store the row, bump the conversation timestamp and increment unread. Inbound handlers
            // run one at a time, yet the chat screen resets the same counter concurrently with this
            // receive path, so the repository increments it in a single UPDATE rather than a
            // read-then-write.
            //
            // The pair is checked again inside that transaction, so a frame that raced the lookup
            // above is a replay too: a receipt, and no notification for what is not new.
            //
            // A timer the message carries is also the sender's view of the chat's setting, which the
            // repository adopts in the same transaction when it supersedes ours.
            if (ownConversationId != null) {
                // Ours: no unread, no notification, no receipt
                messageRepository.saveSentCopy(incomingMessage, timer, InboundSync.sentAtOf(messageJson))
                return
            }
            val result = if (timer != null) {
                messageRepository.saveIncomingMessage(incomingMessage, timer)
            } else {
                messageRepository.saveIncomingMessage(incomingMessage)
            }
            if (result == IncomingStore.REPLAY) {
                replayed(incomingMessage, receiptTo, messageId)
                return
            }

            // A frame from the peer funded this side's DID, so a send parked for want of a token may go now
            if (conversation.type == ConversationType.GROUP) parking.inboundGroupFrame() else parking.inboundFrom(from)

            // Stored, so the user may hear of it. Before the receipt, whose failure must not cost
            // the notification; the notifier itself never throws. A muted chat stays silent,
            // mentions and replies included: only its unread count and the @ mark show it.
            if (!conversation.isMuted && !InboundSync.isLate(messageJson)) incomingNotifier.notifyStored(conversation)

            // Confirm the message to its sender, after the write and never before: the sender
            // stops chasing a message once it is confirmed. The receipt is queued, not sent: the
            // queue holds it a few seconds and sends every id owed to this sender in this
            // conversation as one frame, so the frame is not an instant echo of the delivery. That
            // is a queue in memory, and a receipt lost with the process, or to a socket drop, is
            // not resent unless the sender repeats the frame, which sends it again above.
            receipts.enqueue(conversationId = conversationId, senderDid = receiptTo, id = messageId)
        } catch (e: CancellationException) {
            // Same reason as every other handler on the WebSocket scope: a swallowed cancellation
            // outlives the disconnect that caused it.
            throw e
        } catch (e: JSONException) {
            // The same bytes read the same way on every run, so a retry cannot help: settled, and
            // the journal ACKs it. Fixed text only.
            Logger.d(TAG, "Unreadable chat message ignored")
        } catch (e: Exception) {
            // Rethrown: the journal keeps the frame PENDING and sends no ACK, so it is handled again.
            Logger.e(TAG, "Exception during message receive: ${e.javaClass.simpleName}")
            throw e
        }
    }

    /** A message already stored under its sender's id: only its receipt goes out again, and no notification. */
    private suspend fun replayed(stored: Message, receiptTo: String, wireId: String) {
        Logger.d(TAG, "Replayed message already stored - receipt only")
        receipts.enqueue(conversationId = stored.conversationId, senderDid = receiptTo, id = wireId)
    }

    /**
     * Maps a sender DID onto the conversation the message belongs in.
     *
     * A 1:1 message arrives from the pairwise DID recorded on a DIRECT conversation. A group
     * message arrives from a member's group DID, which appears on no conversation's participant
     * list until the roster is known — so the member table is the authority there, through
     * [GroupRepository.findGroupIdByMemberDid], which never resolves our own group DID. Group
     * conversation ids and protocol group ids are the same value, so the group id points straight
     * at the conversation.
     */
    private suspend fun resolveConversation(from: String): Conversation? {
        messageRepository.findConversationByParticipantDid(from)?.let { return it }

        val groupId = groupRepository.findGroupIdByMemberDid(from) ?: return null

        // A member row with no conversation behind it means the group was never created locally;
        // filing the message against a missing conversation would violate the FK and lose it.
        val group = messageRepository.getConversationById(groupId)
        if (group == null) {
            Logger.e(TAG, "Group member has no local conversation")
            return null
        }

        Logger.d(TAG, "Routed message to group conversation via member DID")
        return group
    }
}
