package com.nyx.nyxchat.ui.chat

import androidx.compose.runtime.Immutable
import com.nyx.nyxchat.domain.attachment.model.AttachmentKind
import com.nyx.nyxchat.domain.attachment.model.OutgoingAttachment

/**
 * Where a pending attachment came from: it decides the chip's label, and whether a camera frame is
 * kept in memory or a camera recording on disk for it.
 */
enum class AttachmentOrigin {
    /**
     * The in-app camera: a photo, kept in memory, or a video ([AttachmentKind.VIDEO]), recorded
     * raw into `tmp/`; either until it is sent or removed.
     */
    CAMERA,

    /** A pick from the Photo Picker. */
    PHOTO_PICKER,

    /** A pick from the document picker. */
    DOCUMENT,

    /** An image pasted or inserted by the keyboard: read out of the sender's grant at once and kept in memory until it is sent or removed. */
    PASTED,
}

/**
 * One item the composer holds to send, before any row exists for it (`docs/protocols/attachments.md`, "On the device" step 1):
 * the attach sheet decided its [kind] when it was picked, and "Send as file" on its chip may
 * still turn a picked photo into a file when the message leaves ([sendAsFile]).
 *
 * @property sourceUri the picker's `content://` URI, or the kept camera frame's or recording's, as
 *   text
 * @property displayName the provider's name for a pick, shown on its chip; null for what the
 *   camera made, and for a provider that names nothing
 * @property size the item's length in bytes, when known
 * @property sendAsFile the user's "send as file" for this photo: it leaves as a file, as
 *   picked, instead of being re-encoded. Only a Photo Picker photo offers it ([offersSendAsFile]).
 * @property keepOriginalName in a whistle thread, the user kept this document's picked name on its
 *   warning sheet rather than `document.<ext>`. Only a file carries it out.
 * @property animated an animated GIF, WebP or PNG that leaves as an animated `image`, whose bytes
 *   are sanitized rather than re-encoded
 */
@Immutable
data class PendingAttachment(
    val sourceUri: String,
    val kind: AttachmentKind,
    val origin: AttachmentOrigin,
    val displayName: String? = null,
    val size: Long? = null,
    val sendAsFile: Boolean = false,
    val keepOriginalName: Boolean = false,
    val animated: Boolean = false,
) {
    /** The item is held in memory or in `tmp/` by the app itself, and goes when it is sent or removed. */
    val holdsMemory: Boolean
        get() = origin == AttachmentOrigin.CAMERA || origin == AttachmentOrigin.PASTED

    /**
     * Whether the chip offers "send as file": a still photo from the Photo Picker. A camera frame
     * is already the metadata-free picture the camera produced, with no original to keep, and an
     * animated picture or a document is a file already.
     */
    val offersSendAsFile: Boolean
        get() = origin == AttachmentOrigin.PHOTO_PICKER && kind == AttachmentKind.IMAGE

    /**
     * Whether the media editor can open it (`docs/protocols/attachments.md`): a photo that is sent as a
     * photo. A photo sent as a file goes with its bytes untouched, and an animated picture keeps
     * its frames, which the editor would flatten.
     */
    val editable: Boolean
        get() = kind == AttachmentKind.IMAGE && !sendAsFile && !animated

    /**
     * The item as the send use case takes it. A photo the user sends as a file, and an animated
     * picture the sheet made a file of, carry [OutgoingAttachment.sentAsFile], which a whistle
     * thread refuses; a document is a file without it, and carries the name choice of its
     * whistle warning sheet ([keepOriginalName]).
     */
    fun toOutgoing(): OutgoingAttachment {
        val asFile = sendAsFile || (kind == AttachmentKind.FILE && (origin == AttachmentOrigin.PHOTO_PICKER || origin == AttachmentOrigin.PASTED))
        return OutgoingAttachment(
            sourceUri = sourceUri,
            kind = if (asFile) AttachmentKind.FILE else kind,
            sentAsFile = asFile,
            keepOriginalName = keepOriginalName && kind == AttachmentKind.FILE && !asFile,
        )
    }

    /** The URI and the name stay out, so an item never leaks its source into a log. */
    override fun toString(): String = "PendingAttachment(kind=$kind, origin=$origin, size=$size, sendAsFile=$sendAsFile, keepOriginalName=$keepOriginalName)"
}
