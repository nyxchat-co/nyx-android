package com.nyx.nyxchat.domain.attachment.model

import com.nyx.nyxchat.domain.model.LinkPreview
import com.nyx.nyxchat.domain.model.MessageStatus

/**
 * One item the media screen of a conversation lists (the Media and Files tabs), with what of its
 * message the screen needs.
 *
 * @property attachment the item, as a bubble would read it.
 * @property messageId the message that holds it, a local id.
 * @property senderId the DID the message is attributed to, to tell our own items from received ones.
 * @property messageStatus the message's status: a send can be cancelled only while it is `SENDING` or `FAILED`.
 * @property timestamp when the message was sent or received, epoch millis.
 * @property expiresAt when the message goes, epoch millis, or null while it has no time.
 */
data class ConversationMediaItem(
    val attachment: Attachment,
    val messageId: String,
    val senderId: String,
    val messageStatus: MessageStatus,
    val timestamp: Long,
    val expiresAt: Long? = null,
) {
    // Fixed text only: the item's name and the sender are what this app keeps out of logs
    override fun toString(): String = "ConversationMediaItem(kind=${attachment.kind}, state=${attachment.transferState})"
}

/**
 * A message of a conversation whose text may hold links: what the Links tab reads them out of.
 *
 * @property content the message's text.
 * @property timestamp when the message was sent or received, epoch millis.
 * @property expiresAt when the message goes, epoch millis, or null while it has no time.
 * @property preview the link preview the message arrived or was sent with, as stored: the text,
 *   the title and the description, and whether it has a picture. Nothing is fetched for it here.
 */
data class LinkMessage(
    val messageId: String,
    val content: String,
    val timestamp: Long,
    val expiresAt: Long? = null,
    val preview: LinkPreview? = null,
) {
    // Fixed text only: the message's words and its links are what this app keeps out of logs
    override fun toString(): String = "LinkMessage(hasPreview=${preview != null})"
}

/**
 * The newest rows of a tab, as far as its window reaches.
 *
 * @property hasMore true while the conversation holds older rows than the last one here.
 */
data class ConversationMediaPage<T>(
    val items: List<T>,
    val hasMore: Boolean,
)
