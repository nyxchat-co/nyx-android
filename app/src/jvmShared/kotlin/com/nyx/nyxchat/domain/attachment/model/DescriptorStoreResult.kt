package com.nyx.nyxchat.domain.attachment.model

/** What storing a received descriptor came to (`docs/protocols/attachments.md`, "Descriptor: `navia-media/1.0/attachment`"). */
enum class DescriptorStoreResult {
    /** The message, its items and their previews are stored. */
    STORED,

    /**
     * The body failed the attachments protocol: nothing was stored. The frame is dropped like every invalid frame,
     * ACKed and with no receipt.
     */
    INVALID,

    /** A message with this id is already stored: nothing was written. */
    DUPLICATE,

    /**
     * This device deleted or let expire a message with this id from this sender, and its tombstone
     * still gates: nothing was written, and the frame gets no receipt and starts no download.
     */
    TOMBSTONED,
}
