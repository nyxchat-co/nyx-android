package com.nyx.nyxchat.domain.attachment.repository

import com.nyx.nyxchat.domain.attachment.model.OutgoingAttachment
import com.nyx.nyxchat.domain.attachment.model.OutgoingNames
import com.nyx.nyxchat.domain.attachment.model.VoiceNoteDraft
import com.nyx.nyxchat.domain.model.AppError
import com.nyx.nyxchat.domain.model.Message

/**
 * Writes an attachment message the user is sending (`docs/protocols/attachments.md`, "On the device" step 1).
 */
interface OutgoingAttachmentRepository {
    /**
     * Stores [message] as `SENDING`, or as it is when it is `SCHEDULED` (its time, no lifetime,
     * and the conversation's time stays), its caption in `content`, and one `PREPARING` item per entry of
     * [items], in their order, each with its source URI, in one transaction, so the bubble appears
     * at once and a process death leaves either all of it or nothing. The conversation's timestamp
     * moves to the message's, as for a text.
     *
     * Before the transaction it keeps a lasting read grant on each source where the source offers
     * one, and reads each source's display name, type and size; what a source does not say is
     * found when the item is prepared. A file's display name is stored as [names] says: always
     * for [OutgoingNames.PICKED], only for an item that keeps it for [OutgoingNames.GENERIC].
     *
     * @return the message as stored
     */
    suspend fun createMessage(message: Message, items: List<OutgoingAttachment>, names: OutgoingNames): Message

    /**
     * [createMessage] for each of [messages], each with its own rows for the same [items], all in one transaction:
     * every message is stored, or none is. A share sent to several chats goes in this way, so that the first
     * preparation of a source finds every chat's row.
     *
     * @return the messages as stored, in the order given
     */
    suspend fun createMessages(messages: List<Message>, items: List<OutgoingAttachment>, names: OutgoingNames): List<Message>

    /**
     * The `padded_size` [item]'s blob will have, from the size its provider names, or null when that
     * is not known before it is prepared: a provider that names no size, or a photo, whose size is
     * its re-encoded output's.
     */
    suspend fun paddedSizeOf(item: OutgoingAttachment): Long?

    /**
     * Stores [message] as `SENDING`, or as it is when it is `SCHEDULED`, its caption in `content`, with one voice item for [draft], in
     * one transaction. The draft is encrypted already, so the item is `ENCRYPTED`
     * from the start, with the draft's file, size, padded size, digest, key and duration, and its
     * waveform in the item's preview. From then on the item owns the file, and the draft keeps no
     * key. The conversation's timestamp moves to the message's, as for a text.
     *
     * @return the message as stored
     * @throws AppError.ValidationError when [draft] is not one this device recorded, or is gone:
     *   sent, discarded by the composer or the app lock, or its file deleted. Nothing is stored then.
     */
    suspend fun createVoiceMessage(message: Message, draft: VoiceNoteDraft): Message
}
