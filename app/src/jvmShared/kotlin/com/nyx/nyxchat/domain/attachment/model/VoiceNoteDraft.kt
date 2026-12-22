package com.nyx.nyxchat.domain.attachment.model

/**
 * A recorded voice note the user has not sent yet (`docs/protocols/attachments.md`, "On the device"), as the composer
 * holds it.
 *
 * It is already encrypted into this device's attachment store, under a fresh key that the data
 * layer keeps in memory inside this object and that nothing here exposes. Sending it
 * (`SendAttachmentsParams.voiceNote`) hands the file and the key to the message; [discard] deletes
 * the file and zeroes the key, and the app lock does the same to every draft not sent. A draft
 * lives no longer than the process and the session: nothing on disk names its file, so after a
 * process death the attachment sweep at the first PIN of the next process deletes it.
 */
interface VoiceNoteDraft {
    /** How long it is: 1 to 1 800 000 ms. */
    val durationMs: Long

    /**
     * The id the playback layer opens this draft's player by, in the place of an item's id: it
     * is random, naming the draft and nothing of its file or key, and stops resolving once the draft is sent
     * or discarded.
     */
    val playbackId: String

    /** 1 to 100 amplitude bytes, for the composer's preview; a copy. */
    val waveform: ByteArray

    /** The `padded_size` its blob has: what a receiver's `max_bytes` is held against. */
    val paddedSize: Long

    /** Deletes the file and zeroes the key. Does nothing once the draft was sent or discarded. */
    fun discard()
}
