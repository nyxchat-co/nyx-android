package com.nyx.nyxchat.domain.attachment.repository

import com.nyx.nyxchat.domain.model.Message

/**
 * Writes the attachment message a forward makes (`docs/protocols/attachments.md`, "Lifetimes"): a new
 * message of ours whose items are this device's own copies of another message's items, encrypted
 * again under fresh keys and uploaded as new blobs.
 */
interface ForwardAttachmentRepository {

    /**
     * Whether the items of [messageId] can all be copied: each is a finished item with its file on
     * this device, a received one that was downloaded or one we sent. True for a message with no
     * item, which forwards as a text.
     */
    suspend fun isForwardable(messageId: String): Boolean

    /**
     * Stores [message] as `SENDING`, with the conversation's lifetime, and one `PREPARING` item for
     * each item of [sourceMessageId], in their order, in one transaction. A new item holds a copy
     * of the source item's file and its key until it is encrypted under a new one, so no key or
     * blob of the source is ever reused, and nothing links the new message to it. The conversation's
     * timestamp moves to the message's, as for a text.
     *
     * @return the message as stored, or null when [sourceMessageId] has no item or one of them
     *   cannot be copied; nothing is stored and no copy is left then
     */
    suspend fun createForward(message: Message, sourceMessageId: String): Message?
}
