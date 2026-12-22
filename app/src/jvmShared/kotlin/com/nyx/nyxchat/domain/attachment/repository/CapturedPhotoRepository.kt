package com.nyx.nyxchat.domain.attachment.repository

/**
 * Photos the in-app camera takes, held in memory until they are sent (`docs/protocols/attachments.md`, "On the device",
 * "Camera photos": the frame stays in memory and is re-encoded straight into the cipher; no file
 * is written).
 *
 * A kept photo is addressed like a picked source, by a source URI string, so the composer and the
 * send path treat it as any other item; the preparer reads it from memory and drops it once the
 * item is encrypted. The app lock drops every kept photo, and so does a process death: an item
 * whose photo is gone fails as "Source no longer available".
 */
interface CapturedPhotoRepository {
    /**
     * Keeps [jpeg], a frame as the camera delivered it, turned by [rotationDegrees] clockwise so it
     * is upright, and returns the source URI it is kept under; null when the frame cannot be read.
     * The array is zeroed either way: it belongs to this repository from the call on.
     */
    suspend fun keep(jpeg: ByteArray, rotationDegrees: Int): String?

    /**
     * Keeps [bytes], an image pasted or inserted by the keyboard and already read out of the
     * sender's grant, exactly as it came, and returns the source URI it is kept under. The array
     * belongs to this repository from the call on. [mediaType] is the provider's, when it said one.
     */
    fun stage(bytes: ByteArray, mediaType: String?): String

    /** Drops the photo kept under [sourceUri], if any, zeroing its bytes. */
    fun discard(sourceUri: String)
}
