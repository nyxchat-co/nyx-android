package com.nyx.nyxchat.domain.attachment.model

/**
 * What a picked source is, read from its own bytes before any item exists for it
 * (`docs/protocols/attachments.md`, "On the device": an animated image over the cap, and "send as file", go as `file`, and the attach
 * sheet decides that before the row is created).
 */
enum class PickedSourceKind {
    /** A still JPEG, PNG, GIF, WebP, HEIF or AVIF: it is re-encoded and sent as an `image`. */
    STILL_IMAGE,

    /** An animated GIF, WebP or PNG: sent as an animated `image` when it is within the cap, else as a `file`, as picked. */
    ANIMATED_IMAGE,

    /**
     * A video: an MP4 or QuickTime file by its bytes, or one the provider types `video/…`. A Photo
     * Picker pick of this kind is a `video` item, which the preparer transcodes; a document
     * is a `file` whatever its bytes say.
     */
    VIDEO,

    /**
     * Not a still-image or a video format, or a source that could not be read. A Photo Picker pick of this
     * kind still goes as an `image`, so the preparer re-encodes it or refuses it ("Couldn't prepare
     * this item"): what the bytes are is never a reason to send them as picked. A document is a
     * `file` whatever its bytes say.
     */
    OTHER,

    /** A video this computer could not read to prepare for sending, which the user chose to send as the file it is, with its metadata. */
    VIDEO_AS_FILE,

    /** A video this computer could not read to prepare for sending, which the user chose not to send. */
    DECLINED,
}

/**
 * A picked source as the attach sheet sees it: its [kind], its [size] in bytes when the provider
 * says, so an item that could never be sent is refused before its row exists, and the provider's
 * [displayName] for it, which only the composer's chip shows.
 *
 * [toString] leaves the name out, so a source never leaks it into a log.
 */
data class PickedSource(
    val kind: PickedSourceKind,
    val size: Long?,
    val displayName: String? = null,
) {
    override fun toString(): String = "PickedSource(kind=$kind, size=$size)"
}
