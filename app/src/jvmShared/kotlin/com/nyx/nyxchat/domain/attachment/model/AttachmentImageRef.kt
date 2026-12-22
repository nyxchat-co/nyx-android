package com.nyx.nyxchat.domain.attachment.model

/**
 * The Coil model of an attachment image (`docs/protocols/attachments.md`, "On the device"): one item, or its preview, named
 * by the item's local id. It carries no path, no blob id and no key: the data layer's attachment
 * fetcher looks the item up when a request runs, so a model the UI holds opens nothing by itself.
 *
 * A bubble hands it to `AsyncImage` as it is. The app's ImageLoader serves it with the attachment
 * fetcher and the isolated decoder, and with Coil's disk cache off (`AttachmentImageComponents`).
 */
data class AttachmentImageRef(
    /** The item's local id, `attachments.id`; never the blob id. */
    val attachmentId: String,
    val part: Part,
) {
    /** Which image of the item. */
    enum class Part {
        /** The item itself: a received image once it is `AVAILABLE`, or one this device sent. */
        ITEM,

        /** The descriptor's thumbnail, `attachment_previews.thumb`, shown until the item is here. */
        PREVIEW,

        /** An animated item, played and looping. */
        ANIMATED,

        /** An animated item's first frame, for a person who has turned animations off. */
        FIRST_FRAME,
    }

    companion object {
        fun item(attachmentId: String) = AttachmentImageRef(attachmentId, Part.ITEM)

        fun preview(attachmentId: String) = AttachmentImageRef(attachmentId, Part.PREVIEW)

        fun animated(attachmentId: String, playing: Boolean) = AttachmentImageRef(attachmentId, if (playing) Part.ANIMATED else Part.FIRST_FRAME)
    }
}
