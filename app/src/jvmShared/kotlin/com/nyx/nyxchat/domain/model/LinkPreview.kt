package com.nyx.nyxchat.domain.model

/**
 * The preview of a link in a message: what the sender's phone read from the page, sent in the
 * body next to the text (`docs/protocols/whistles.md`, "Messages, receipts and the ratchet"). Receivers never fetch the page.
 *
 * @property url The page, an https URL that occurs verbatim in the message text.
 * @property title The page's title, at most [LinkPreviewCodec.MAX_TITLE_CODE_POINTS] code points; never blank.
 * @property description The page's description, at most [LinkPreviewCodec.MAX_DESCRIPTION_CODE_POINTS] code points.
 * @property thumb A baseline JPEG of at most [LinkPreviewCodec.MAX_THUMB_BYTES] bytes and 256 px, or null.
 * The bytes come from a peer or from a page, so they are decoded only in the isolated decoder.
 * A preview read back from the database has no bytes here, the picture being in its own table.
 * @property hasThumb Whether the preview has a thumbnail, held or kept in the database; true whenever [thumb] is set.
 */
class LinkPreview(
    val url: String,
    val title: String,
    val description: String? = null,
    val thumb: ByteArray? = null,
    val hasThumb: Boolean = thumb != null,
) {
    fun copy(
        url: String = this.url,
        title: String = this.title,
        description: String? = this.description,
        thumb: ByteArray? = this.thumb,
    ) = LinkPreview(url, title, description, thumb, hasThumb = if (thumb === this.thumb) hasThumb else thumb != null)

    override fun equals(other: Any?): Boolean = other is LinkPreview &&
        url == other.url &&
        title == other.title &&
        description == other.description &&
        hasThumb == other.hasThumb &&
        thumb.contentEqualsOrBothNull(other.thumb)

    override fun hashCode(): Int = 31 * (31 * (31 * url.hashCode() + title.hashCode()) + (description?.hashCode() ?: 0)) + (thumb?.contentHashCode() ?: 0)

    // Fixed text only: the address and the page's words are what this app keeps out of logs
    override fun toString(): String = "LinkPreview(hasDescription=${description != null}, hasThumb=$hasThumb)"

    private fun ByteArray?.contentEqualsOrBothNull(other: ByteArray?): Boolean = if (this == null || other == null) this == other else contentEquals(other)
}
