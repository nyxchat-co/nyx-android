package com.nyx.nyxchat.domain.attachment.model

/**
 * What an organisation's accept says it handles (`docs/protocols/attachments.md`): the capability names it
 * lists and, when it lists [ATTACHMENTS_1], the kinds it sends and receives. [attachments] is set exactly when [features] lists
 * [ATTACHMENTS_1].
 */
data class PeerFeatures(
    val features: Set<String>,
    val attachments: AttachmentCapabilities? = null,
) {
    init {
        require((ATTACHMENTS_1 in features) == (attachments != null)) {
            "attachments is set exactly when $ATTACHMENTS_1 is listed"
        }
    }

    /** Whether this party handles the attachments protocol and `nyx-blob-1`. */
    val supportsAttachments: Boolean
        get() = ATTACHMENTS_1 in features

    companion object {
        /** The capability name for attachments v1. */
        const val ATTACHMENTS_1 = "attachments/1"
    }
}

/** The `attachments` member of a features body (`docs/protocols/attachments.md`). */
data class AttachmentCapabilities(
    /** The kinds this party sends. */
    val send: Set<AttachmentKind>,

    /** The kinds this party accepts as a receiver. */
    val receive: Set<AttachmentKind>,

    /** The largest `padded_size` this party accepts as a receiver. */
    val maxBytes: Long,
)
