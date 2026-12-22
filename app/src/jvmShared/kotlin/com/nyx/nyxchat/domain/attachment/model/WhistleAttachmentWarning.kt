package com.nyx.nyxchat.domain.attachment.model

/**
 * A warning the source app shows before an attachment goes into a whistle thread
 * (`docs/protocols/attachments.md`). Re-encoding removes a photo's metadata and a voice note's clock, not
 * what the picture, the voice or a document's content still give away.
 */
enum class WhistleAttachmentWarning {
    /** Before the first photo in a thread: a photo can identify the phone and where it was taken, a screenshot the screen size. */
    PHOTO,

    /** On the sheet before each document: what survives inside the file. */
    DOCUMENT,

    /** With every voice note: a voice can identify its speaker. */
    VOICE,
    ;

    companion object {
        /**
         * The warning before an item of [kind] goes into a whistle thread, where the source
         * [hasSentImage] there already or not; null when there is none to show.
         */
        fun of(kind: AttachmentKind, hasSentImage: Boolean): WhistleAttachmentWarning? = when (kind) {
            AttachmentKind.IMAGE -> PHOTO.takeUnless { hasSentImage }
            AttachmentKind.FILE -> DOCUMENT
            AttachmentKind.VOICE -> VOICE
            // Whistles do not offer video
            AttachmentKind.VIDEO -> null
        }
    }
}
