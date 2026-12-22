package com.nyx.nyxchat.domain.attachment.model

import com.nyx.nyxchat.domain.model.MessageType

/**
 * What an attachment is: the `kind` of a descriptor item (`docs/protocols/attachments.md`, "Descriptor: `navia-media/1.0/attachment`").
 *
 * The kind decides how an item is prepared, which media types it may claim and how it is shown.
 * An item whose bytes do not fit its kind is shown as a file instead.
 */
enum class AttachmentKind {
    /** A JPEG or PNG picture. */
    IMAGE,

    /** An MP4 video. */
    VIDEO,

    /** A voice note: AAC in MP4. */
    VOICE,

    /** Any other file, sent as picked. */
    FILE,
}

/** `messages.type` is the kind of the first item. */
val AttachmentKind.messageType: MessageType
    get() = when (this) {
        AttachmentKind.IMAGE -> MessageType.IMAGE
        AttachmentKind.VIDEO -> MessageType.VIDEO
        AttachmentKind.VOICE -> MessageType.AUDIO
        AttachmentKind.FILE -> MessageType.FILE
    }
