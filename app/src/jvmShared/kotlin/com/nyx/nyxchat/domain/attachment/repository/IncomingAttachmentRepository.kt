package com.nyx.nyxchat.domain.attachment.repository

import com.nyx.nyxchat.domain.attachment.model.DescriptorStoreResult
import com.nyx.nyxchat.domain.attachment.model.PeerFetchState
import com.nyx.nyxchat.domain.model.Conversation
import org.json.JSONObject

/**
 * Writes what peers send about attachments (`docs/protocols/attachments.md`, "Descriptor: `navia-media/1.0/attachment`"): a received descriptor,
 * and what a whistle thread's gateway reports about the items this device sent there.
 *
 * The descriptor's keys, digests and blob ids are read and stored behind this port, in the data
 * layer; the domain never holds them.
 */
interface IncomingAttachmentRepository {

    /**
     * Validates [body], a `navia-media/1.0/attachment` body whose wire text was [bodyBytes] bytes,
     * as the attachments protocol steps 2 to 4 say for [conversation], and stores it as the message [senderDid] sent
     * under the DIDComm id [wireId], with the local id [messageId], received at [receivedAt]: the message row (the caption in `content`, the kind of
     * the first item as its type), one row per item (`REMOTE`, or `REFUSED` for an item this device
     * does not take), and the items' thumbnails and waveforms, as they arrived, in one transaction.
     * The conversation's timestamp and unread count move as for a text, in the same transaction.
     *
     * @return [DescriptorStoreResult.INVALID] with nothing written for a body that fails the attachments protocol,
     *   [DescriptorStoreResult.DUPLICATE] with nothing written when [senderDid]'s message with that
     *   wire id is already stored, and
     *   [DescriptorStoreResult.STORED] otherwise
     */
    suspend fun storeDescriptor(
        conversation: Conversation,
        messageId: String,
        wireId: String,
        senderDid: String,
        body: JSONObject,
        bodyBytes: Int,
        receivedAt: Long,
    ): DescriptorStoreResult

    /**
     * [storeDescriptor] for a descriptor our own other device sent (`sync`, protocol 7.7): the row is `SENT` and the unread count stays as
     * it is. A disappearing timer runs from [sentAt], when it left that device, and from now where that is not known.
     */
    suspend fun storeSentDescriptor(
        conversation: Conversation,
        messageId: String,
        wireId: String,
        senderDid: String,
        body: JSONObject,
        bodyBytes: Int,
        receivedAt: Long,
        sentAt: Long?,
    ): DescriptorStoreResult

    /**
     * Records what a whistle thread's gateway reported for the items of the message with the local id
     * [messageId], by item index
     *. Each item moves once: one that already has a report keeps it, and an index the
     * message has no item at is ignored. An item that moves to [PeerFetchState.FETCHED] has its
     * blob marked for deletion in the same write, and the deletion is sent outside the caller
     *; its local copy and its row stay.
     *
     * @return how many items moved
     */
    suspend fun applyFetchStatus(messageId: String, items: Map<Int, PeerFetchState>): Int
}
