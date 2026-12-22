package com.nyx.nyxchat.domain.share.model

/**
 * What another app handed to "Share to Nyx", after validation (`docs/protocols/attachments.md`, "On the device").
 *
 * The sender's claimed MIME types decided only which picker path an item takes, never what it is:
 * the attach pipeline reads the bytes. Held in memory until the user picks a conversation.
 *
 * @property media `content://` URIs the sender calls images or videos; they enter the composer as
 *   a Photo Picker pick does
 * @property documents every other `content://` URI; they enter as a document-picker pick does
 * @property text the shared text, as the first draft of the message, or null when there was none
 */
data class SharedContent(
    val media: List<String> = emptyList(),
    val documents: List<String> = emptyList(),
    val text: String? = null,
) {
    val isEmpty: Boolean
        get() = media.isEmpty() && documents.isEmpty() && text.isNullOrEmpty()

    /** Counts only: neither the URIs nor the text may reach a log. */
    override fun toString(): String = "SharedContent(media=${media.size}, documents=${documents.size}, hasText=${text != null})"
}
