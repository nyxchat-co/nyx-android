package com.nyx.nyxchat.domain.attachment.model

/**
 * One item the user picked to send, as the composer hands it over (`docs/protocols/attachments.md`, "On the device" step 1).
 *
 * Nothing about the item has been read yet: its name, type and size are read from the source when
 * the rows are written, and its bytes when it is prepared.
 *
 * @property sourceUri the picker's `content://` URI, as text. It is kept in the item's row until the
 *   item is encrypted.
 * @property kind what the item is sent as
 * @property sentAsFile a photo or video from the photo picker or the camera that goes as a [kind]
 *   [AttachmentKind.FILE] instead of being re-encoded: the user's "send as file", or an animated
 *   picture. A whistle thread refuses it; a document picked as a document is not one.
 * @property keepOriginalName in a whistle thread, the user chose to send a file under its picked
 *   name rather than `document.<ext>`. Direct and group conversations always keep it.
 */
data class OutgoingAttachment(
    val sourceUri: String,
    val kind: AttachmentKind,
    val sentAsFile: Boolean = false,
    val keepOriginalName: Boolean = false,
) {
    /** The URI stays out, so an item never leaks its source into a log. */
    override fun toString(): String = "OutgoingAttachment(kind=$kind, sentAsFile=$sentAsFile, keepOriginalName=$keepOriginalName)"
}

/** Which names the items of an outgoing message carry in its descriptor (`docs/protocols/attachments.md`, "Descriptor: `navia-media/1.0/attachment`"). */
enum class OutgoingNames {
    /** Direct and group conversations: a file carries its picked name, sanitised. */
    PICKED,

    /**
     * Whistle threads: a file carries `document.<ext>`, the extension from its sniffed type, unless
     * the user kept its picked name ([OutgoingAttachment.keepOriginalName]). The picked name of any
     * other item is never stored.
     */
    GENERIC,
}
