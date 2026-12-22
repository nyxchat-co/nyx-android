package com.nyx.nyxchat.domain.attachment.model

/**
 * One item of an attachment message, as the domain and the UI see it (`docs/protocols/attachments.md`, "On the device").
 *
 * It carries what a bubble draws and nothing that opens the blob: the key, the digest, the blob
 * id, the upload session and the local file name stay in the data layer, in the item's
 * `attachments` row. A thumbnail is read separately, so a message list never loads one; the
 * waveform of a voice note is at most 100 bytes and comes with the item, since its bubble draws it
 * at rest.
 *
 * @property id The local id of the item, unique on this device; never the blob id.
 * @property index The item's position in its message, from 0.
 * @property kind What the item is, which decides how it is shown.
 * @property mediaType The media type the descriptor claims.
 * @property sniffedType The media type the bytes were recognised as, once they were; null before.
 * @property filename A display string for a file, already sanitised; never a path.
 * @property size The plaintext length in bytes.
 * @property width Width in pixels, for images and video.
 * @property height Height in pixels, for images and video.
 * @property durationMs Duration in milliseconds, for voice and video.
 * @property transferState Where the item is in its send or receive pipeline.
 * @property transferredBytes How much of the upload or download is done.
 * @property peerFetchState What the gateway reported about its download, in whistle threads only;
 *   null everywhere else.
 * @property waveform The voice note's amplitude levels, 0 (silence) to 255 (full scale), sampled
 *   evenly over its length; null for every other kind, and for a voice note whose
 *   sender sent none.
 * @property matchesClaim Whether the bytes are what [mediaType] says, by the data layer's sniffer
 *  : null before the bytes were sniffed, and when the sniffer recognised nothing in
 *   them, so there is nothing to hold the claim against.
 */
data class Attachment(
    val id: String,
    val index: Int,
    val kind: AttachmentKind,
    val mediaType: String,
    val sniffedType: String?,
    val filename: String?,
    val size: Long,
    val width: Int?,
    val height: Int?,
    val durationMs: Long?,
    val transferState: TransferState,
    val transferredBytes: Long,
    val peerFetchState: PeerFetchState?,
    val waveform: List<Int>? = null,
    val matchesClaim: Boolean? = null,
)
