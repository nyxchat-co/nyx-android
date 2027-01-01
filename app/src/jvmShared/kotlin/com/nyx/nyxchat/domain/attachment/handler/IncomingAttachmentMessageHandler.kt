package com.nyx.nyxchat.domain.attachment.handler

import com.nyx.nyxchat.domain.attachment.model.DescriptorStoreResult
import com.nyx.nyxchat.domain.attachment.repository.AttachmentTransferRepository
import com.nyx.nyxchat.domain.attachment.repository.IncomingAttachmentRepository
import com.nyx.nyxchat.domain.control.InboundSync
import com.nyx.nyxchat.domain.group.PendingGroupFrameBuffer
import com.nyx.nyxchat.domain.message.DeliveredReceiptQueue
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.model.DidCommTypes
import com.nyx.nyxchat.domain.model.InboundBodySize
import com.nyx.nyxchat.domain.model.InboundReceivedAt
import com.nyx.nyxchat.domain.model.Message
import com.nyx.nyxchat.domain.model.MessageId
import com.nyx.nyxchat.domain.notification.IncomingNotifier
import com.nyx.nyxchat.domain.notification.notifyStored
import com.nyx.nyxchat.domain.repository.GroupRepository
import com.nyx.nyxchat.domain.repository.MessageRepository
import com.nyx.nyxchat.utils.logging.Logger
import kotlinx.coroutines.CancellationException
import org.json.JSONException
import org.json.JSONObject
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Stores a received `navia-media/1.0/attachment` descriptor (`docs/protocols/attachments.md`, "Descriptor: `navia-media/1.0/attachment`"), following
 * `IncomingChatMessageHandler`, in this order:
 *
 * 1. the type, matched exactly: every handler sees every frame, so anything else is the normal case;
 * 2. the id, which has to meet `docs/protocols/whistles.md`, "Transport: one socket over Tor per whistle", since it becomes the row's wire id;
 * 3. the duplicate check: a redelivered descriptor, by sender and id, is stored already, and only its
 *    receipt and download record go out again;
 * 4. the conversation `from` resolves to, the pairwise DID first and then a group member's group
 *    DID, the way a text's does; `from` must be the peer there, never our own DID;
 * 5. the attachments protocol's validation, step 2 on the size the body had on the wire, which only the inbound
 *    pipeline writes ([InboundBodySize]): a document without it is a raw frame and is dropped;
 * 6. one transaction for the message row, the item rows and their previews
 *    ([IncomingAttachmentRepository.storeDescriptor]), the caption in `content`, the thumbnails
 *    stored as they arrived and never decoded here;
 * 7. the `delivered` receipt, after the rows and never before, queued for [DeliveredReceiptQueue]'s next frame;
 * 8. then the hand-over to the downloads ([AttachmentTransferRepository.onDescriptorStored]), which
 *    only enqueues.
 *
 * The handler touches no network for a blob: the dispatch stage awaits every handler before it
 * ACKs, so a download here would stall all inbound traffic. It sends no frame itself: the receipt is
 * queued, and the queue sends it.
 *
 * A stored descriptor is notified like a text of its conversation (`docs/protocols/push.md`, "What a woken app does"):
 * a whistle thread's as a whistle message, a contact's or a group's as a chat message, and a muted
 * conversation's not at all. Nothing in the notification says the message carries media.
 *
 * A descriptor that fails validation is dropped whole: the dispatch stage ACKs it like every frame,
 * nothing is stored and no receipt goes out. It is logged with a fixed
 * line and counted ([invalidDescriptorsDropped]); nothing of the frame reaches the log.
 */
@Singleton
class IncomingAttachmentMessageHandler internal constructor(
    private val messageRepository: MessageRepository,
    private val groupRepository: GroupRepository,
    private val incomingAttachments: IncomingAttachmentRepository,
    private val transfers: AttachmentTransferRepository,
    private val incomingNotifier: IncomingNotifier,
    private val receipts: DeliveredReceiptQueue,
    private val pendingFrames: PendingGroupFrameBuffer,
    private val clock: () -> Long,
) {
    @Inject
    constructor(
        messageRepository: MessageRepository,
        groupRepository: GroupRepository,
        incomingAttachments: IncomingAttachmentRepository,
        transfers: AttachmentTransferRepository,
        incomingNotifier: IncomingNotifier,
        receipts: DeliveredReceiptQueue,
        pendingFrames: PendingGroupFrameBuffer,
    ) : this(messageRepository, groupRepository, incomingAttachments, transfers, incomingNotifier, receipts, pendingFrames, System::currentTimeMillis)

    private val invalid = AtomicInteger()

    /** How many descriptors this process dropped as invalid. */
    val invalidDescriptorsDropped: Int get() = invalid.get()

    suspend fun handleMessage(message: String) {
        try {
            val json = JSONObject(message)
            if (json.optString(FIELD_TYPE, "") != DidCommTypes.ATTACHMENT) return

            val messageId = json.optString(FIELD_ID, "")
            // Set only on a message our own other device sent, which the sync applier hands over as ours
            val ownConversationId = InboundSync.conversationOf(json)
            val from = json.optString(FIELD_FROM, "")
            // A frame of a linked device of the sender: its receipt goes to that device, the one that sent it
            val replyTo = json.optString(FIELD_VIA, "").ifBlank { from }
            if (!MessageId.isValid(messageId) || from.isBlank()) {
                Logger.d(TAG, "Descriptor with a missing or malformed id or sender ignored")
                return
            }

            // A message is identified by its sender and the id the sender gave it, so a descriptor
            // from one sender never meets another sender's row, and both are stored. A descriptor
            // already stored under the pair is this one, replayed after a first run that died part
            // way: its receipt and its download record, which come after the rows, go out again
            // and both are idempotent.
            val existing = messageRepository.findMessage(from, messageId)
            if (existing != null) {
                if (ownConversationId == null) replayed(existing, replyTo, messageId) else transfers.onDescriptorStored(existing.id)
                return
            }

            val conversation = if (ownConversationId != null) messageRepository.getConversationById(ownConversationId) else resolveConversation(from)
            if (conversation == null) {
                // A group member whose roster has not arrived yet: kept, and handled again once it does
                pendingFrames.hold(json, from, messageId)
                return
            }
            val ourDid = ourDidIn(conversation)
            if (ourDid == null || (ownConversationId == null && ourDid == from) || (ownConversationId != null && ourDid != from)) {
                Logger.d(TAG, "Descriptor with no usable sender relationship ignored")
                return
            }

            val body = json.opt(FIELD_BODY) as? JSONObject
            val bodyBytes = InboundBodySize.of(json)
            if (body == null || bodyBytes == null) {
                dropInvalid()
                return
            }

            // The row's local id is ours; the frame's id is its wire id
            val localId = UUID.randomUUID().toString()
            val receivedAt = InboundReceivedAt.timestampOf(json, clock())
            val stored = if (ownConversationId != null) {
                incomingAttachments.storeSentDescriptor(conversation, localId, messageId, from, body, bodyBytes, receivedAt, InboundSync.sentAtOf(json))
            } else {
                incomingAttachments.storeDescriptor(conversation, localId, messageId, from, body, bodyBytes, receivedAt)
            }
            when (stored) {
                DescriptorStoreResult.INVALID -> {
                    dropInvalid()
                    return
                }
                DescriptorStoreResult.DUPLICATE -> {
                    // Stored by a run that raced the lookup above: the same replay
                    messageRepository.findMessage(from, messageId)?.let { replayed(it, replyTo, messageId) }
                    return
                }
                DescriptorStoreResult.TOMBSTONED -> {
                    Logger.d(TAG, "Descriptor with a tombstone dropped")
                    return
                }
                DescriptorStoreResult.STORED -> Unit
            }

            if (ownConversationId != null) {
                // Ours: no notification, no receipt; the files still come down for this device
                transfers.onDescriptorStored(localId)
                return
            }

            // Stored, so the user may hear of it, before the receipt, whose failure must not cost the
            // notification; the notifier itself never throws
            if (!conversation.isMuted && !InboundSync.isLate(json)) incomingNotifier.notifyStored(conversation)

            // After the rows and never before: the sender stops chasing a message once it is
            // confirmed. Queued, and sent with the other ids owed to this sender a few seconds later.
            receipts.enqueue(conversationId = conversation.id, senderDid = replyTo, id = messageId)

            // Last of all, and only an enqueue: the downloads run outside the dispatch stage
            transfers.onDescriptorStored(localId)
        } catch (e: CancellationException) {
            // The handler runs on the WebSocket scope; swallowing a cancellation here would keep
            // the coroutine alive past the disconnect that caused it.
            throw e
        } catch (e: JSONException) {
            // The same bytes read the same way on every run, so a retry cannot help: settled, and
            // the journal ACKs it. Fixed text only.
            Logger.d(TAG, "Unreadable descriptor ignored")
        } catch (e: Exception) {
            // The type only: a throwable passed to Logger skips its sanitiser. Rethrown: the
            // journal keeps the frame PENDING and sends no ACK, so it is handled again.
            Logger.e(TAG, "Exception while handling a descriptor: ${e.javaClass.simpleName}")
            throw e
        }
    }

    /** A descriptor already stored under its sender's id: its receipt and its download record go out again, and no notification. */
    private suspend fun replayed(stored: Message, replyTo: String, wireId: String) {
        Logger.d(TAG, "Replayed descriptor already stored - receipt and download record only")
        receipts.enqueue(conversationId = stored.conversationId, senderDid = replyTo, id = wireId)
        transfers.onDescriptorStored(stored.id)
    }

    private fun dropInvalid() {
        invalid.incrementAndGet()
        Logger.d(TAG, "Invalid attachment descriptor dropped")
    }

    /**
     * Maps `from` onto the conversation it belongs to, as for a text: the pairwise lookup first (a
     * direct peer, or an organisation's thread DID once the accept has bound it), then the group
     * member table, which never resolves our own group DID.
     */
    private suspend fun resolveConversation(from: String): Conversation? {
        messageRepository.findConversationByParticipantDid(from)?.let { return it }
        val groupId = groupRepository.findGroupIdByMemberDid(from) ?: return null
        return messageRepository.getConversationById(groupId)
    }

    /** The DID this device speaks as inside [conversation]; in a group, the member table says. */
    private suspend fun ourDidIn(conversation: Conversation): String? = when (conversation.type) {
        ConversationType.GROUP -> groupRepository.getOurGroupDid(conversation.id)
        else -> conversation.participants.firstOrNull { it.isCurrentUser }?.userId
    }

    private companion object {
        const val TAG = "AttachmentDescriptor"

        const val FIELD_TYPE = "type"
        const val FIELD_ID = "id"
        const val FIELD_FROM = "from"
        const val FIELD_VIA = "via"
        const val FIELD_BODY = "body"
    }
}
