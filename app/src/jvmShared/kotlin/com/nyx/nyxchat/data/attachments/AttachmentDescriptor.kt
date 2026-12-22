package com.nyx.nyxchat.data.attachments

import com.nyx.nyxchat.data.attachments.crypto.NyxBlob
import com.nyx.nyxchat.domain.attachment.model.AttachmentKind
import com.nyx.nyxchat.domain.control.ChatTimer
import com.nyx.nyxchat.domain.control.ChatTimerCodec

/**
 * The body of a `navia-media/1.0/attachment` message (`docs/protocols/attachments.md`, "Descriptor: `navia-media/1.0/attachment`"), validated: a
 * caption and one to ten items. `v` is always 1 here; a later version is a different shape.
 *
 * This lives in the data layer on purpose. It carries the blob ids, keys and digests, which stay
 * out of the domain model and the UI state.
 */
class AttachmentDescriptor(
    /** The caption, or null when there is none. Stored in `messages.content`. */
    val text: String?,
    val items: List<AttachmentDescriptorItem>,
    /**
     * The message's `timer`: its own lifetime and the sender's view of the chat's setting, read as a
     * chat message's is ([ChatTimerCodec.ofMessage]). Null when absent or unreadable, and always null
     * in a whistle thread, where a timer is device-local.
     */
    val timer: ChatTimer? = null,
    /**
     * Whether the message is view-once: exactly one image or video, no caption, no thumbnail kept.
     * Never true for a whistle thread.
     */
    val viewOnce: Boolean = false,
) {
    override fun toString(): String = "AttachmentDescriptor(caption=${text != null}, viewOnce=$viewOnce, items=$items)"
}

/**
 * One item of a descriptor. Members that do not apply to [kind] are null: `width` and `height`
 * for images and video, `durationMs` for voice and video, `thumbnail` for images and video,
 * `waveform` for voice, `filename` for files.
 *
 * [toString] leaves out the blob id, the key, the digest and the filename, so an item can never
 * leak them into a log.
 */
class AttachmentDescriptorItem(
    val kind: AttachmentKind,
    /** The claimed type; receivers sniff the decrypted bytes before trusting it. */
    val mediaType: String,
    /** The mediator-minted blob id: base64url of 16 bytes, 22 characters. */
    val blobId: String,
    /** `K`, the 32-byte `nyx-blob-1` key. */
    val key: ByteArray,
    /** SHA-256 of the whole uploaded object. */
    val digest: ByteArray,
    /** The true plaintext length. */
    val size: Long,
    val paddedSize: Long,
    val width: Int? = null,
    val height: Int? = null,
    val durationMs: Long? = null,
    /** A baseline JPEG of at most 2 048 bytes and 128 px, shown blurred as a placeholder. */
    val thumbnail: ByteArray? = null,
    /** 1 to 100 amplitude bytes. */
    val waveform: ByteArray? = null,
    /** Sanitised per the attachments protocol. A display string only, never a path. */
    val filename: String? = null,
) {
    /** The exact object length: `72 + padded_size + 16 · max(1, ⌈padded_size / 65 536⌉)`. */
    val ciphertextSize: Long get() = NyxBlob.ciphertextSize(paddedSize)

    override fun toString(): String = "AttachmentDescriptorItem(kind=$kind, mediaType=$mediaType, size=$size, paddedSize=$paddedSize)"
}
