package com.nyx.nyxchat.data.attachments.media

/** What a thumbnail may be (`docs/protocols/attachments.md`, "Descriptor: `navia-media/1.0/attachment`"), whichever platform makes it. */
internal object ThumbnailSpec {
    /** The long edge of a thumbnail, at most. */
    const val MAX_SIDE = 128

    /** A thumbnail's bytes, at most. */
    const val MAX_BYTES = 2_048

    /**
     * The JPEG qualities tried, best first: a thumbnail is shown blurred, as a placeholder. At
     * the last step a smooth 128 x 96 picture comes to about 600 bytes and pure noise to about
     * 2.5 KiB, so only an image of almost no structure goes without a thumbnail.
     */
    val QUALITIES = intArrayOf(75, 60, 45, 30, 20)

    /** The long edge of a link preview's thumbnail, at most (`docs/protocols/whistles.md`, "Messages, receipts and the ratchet"). */
    const val LINK_PREVIEW_MAX_SIDE = 256

    /** A link preview thumbnail's bytes, at most. */
    const val LINK_PREVIEW_MAX_BYTES = 32_768
}
