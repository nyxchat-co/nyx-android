package com.nyx.nyxchat.data.attachments.transfer

import com.nyx.nyxchat.domain.attachment.model.OutboxReplay
import com.nyx.nyxchat.domain.control.ChatTimer
import com.nyx.nyxchat.domain.model.ConversationType
import org.json.JSONObject

/**
 * What goes on the wire for an attachment message whose items are all uploaded (`docs/protocols/attachments.md`, "On the device"
 * step 4).
 *
 * [toString] says nothing of the descriptor, which carries the keys.
 */
class AttachmentPayload(
    /** The descriptor body, built from the uploaded items. */
    val descriptor: JSONObject,
    /** The basic message a group member gets who cannot take the descriptor: the caption, then the fallback line. */
    val fallbackText: String,
    /** The recipients that take the descriptor; every other one gets [fallbackText]. */
    val descriptorRecipients: Set<String>,
) {
    override fun toString(): String = "AttachmentPayload(descriptorRecipients=${descriptorRecipients.size})"
}

/** What `failStaleSendingMessages` does with a stale `SENDING` row. */
enum class StaleAttachments {
    /** A text, or an attachment message with nothing left in transfer: settled as a stale text is. */
    NONE,

    /** An item is still `PREPARING`, `ENCRYPTED` or `UPLOADING`: the transfer layer owns the row. */
    IN_TRANSFER,

    /** An item is `PREPARING` and its source is gone (its grant, or this device's own copy): the message and its items fail. */
    SOURCE_LOST,
}

/** What a resend of an attachment message does next. */
enum class ResendStep {
    /** Every item is uploaded and fresh: the descriptor goes now, with the outbox. */
    DISPATCH,

    /** An item still has to be prepared or uploaded: a transfer job takes it. */
    TRANSFER,

    /** An uploaded blob is past `uploaded_at + R − 1 day`: the message is `FAILED` again, its items expired before sending. */
    EXPIRED,
}

/**
 * The attachment side of the chat send path in `MessageRepositoryImpl`: what it needs to know about
 * a message's items to resend it, to sweep it, to send its descriptor and to delete it with its
 * files.
 */
interface OutgoingAttachments {
    /** Whether [messageId] has attachment items, so its send path is the transfer layer's. */
    suspend fun hasItems(messageId: String): Boolean

    /**
     * What a replay of [messageId], a `FAILED` message, needs: one past its replay window
     * is [OutboxReplay.EXPIRED], and its items are marked expired before sending.
     */
    suspend fun replayOf(messageId: String): OutboxReplay

    /**
     * Whether the descriptor of [messageId], an attachment message already sent, can go again as it
     * is: every item uploaded and inside its replay window. It changes nothing, which
     * [replayOf] does for a blob past the window: this is asked of messages that stay as they are.
     */
    suspend fun descriptorReplayable(messageId: String): Boolean

    /** For a message a resend just claimed from `FAILED`: takes its items back to their first incomplete step. */
    suspend fun resumeClaimed(messageId: String): ResendStep

    /**
     * For [messageId], a `FAILED` message past its replay window: puts a new message in its place,
     * with new items to encrypt again under fresh keys and upload, and hands it to the transfer
     * layer. The old one goes, so a second call finds nothing.
     *
     * @return the new message's id, or null when none was created; the old message is then as it
     *   was, `FAILED`, or gone
     */
    suspend fun resendAsNew(messageId: String): String?

    /**
     * Cancels [messageId] before its descriptor left: its uploaded blobs are
     * deleted on the mediator, then its rows and files.
     *
     * @return false when there is nothing to cancel: the message is gone, or no longer `SENDING`
     *   or `FAILED`
     */
    suspend fun cancel(messageId: String): Boolean

    /**
     * Deletes [messageId]'s items and their previews, inside the caller's transaction, and keeps
     * the message.
     *
     * @return the file names they referenced, for [deleteLocalFiles] after the commit
     */
    suspend fun deleteItemsOf(messageId: String): List<String>

    /**
     * The payload of [messageId] for [recipientDids], or null when an item is not uploaded or the
     * descriptor cannot be built. In a [ConversationType.GROUP] each member that qualifies (the attachments protocol,
     * "What a sender may attach") takes the descriptor and the others get the fallback; in a direct
     * conversation or a whistle thread the one recipient takes it. In a whistle thread a file whose
     * picked name was not kept goes as `document.<ext>`.
     *
     * [timer] is the chat's setting, which the descriptor carries as a message does; [viewOnce]
     * marks a one-image or one-video message as view-once, and its descriptor has no thumbnail.
     */
    suspend fun payloadOf(
        messageId: String,
        caption: String,
        recipientDids: List<String>,
        conversationType: ConversationType,
        timer: ChatTimer? = null,
        viewOnce: Boolean = false,
    ): AttachmentPayload?

    /** What the stale sweep does with [messageId]. */
    suspend fun staleState(messageId: String): StaleAttachments

    /** Fails [messageId] and its items in transfer, for [StaleAttachments.SOURCE_LOST]; whether the message moved. */
    suspend fun failForLostSource(messageId: String): Boolean

    /** The file names the items of [conversationId] reference; read inside the delete's transaction. */
    suspend fun localFilesOf(conversationId: String): List<String>

    /** Deletes [localFiles] once the rows that named them are committed gone. */
    suspend fun deleteLocalFiles(localFiles: List<String>)

    /** The picked sources the items of [conversationId] are still to be encrypted from; read inside the delete's transaction. */
    suspend fun pickedSourcesOf(conversationId: String): List<String>

    /**
     * Lets go of [sourceUris] once the rows that named them are committed gone, as encryption
     * would have: a camera recording's raw file is deleted, a camera frame dropped from
     * memory, a kept grant given back.
     */
    fun releaseSources(sourceUris: List<String>)
}
