package com.nyx.nyxchat.domain.attachment.model

import com.nyx.nyxchat.domain.attachment.FeaturesLimits

/**
 * What a whistle thread's organisation record says about sending it an attachment
 * (`docs/protocols/attachments.md`, "What a sender may attach").
 */
sealed interface PeerAttachmentSupport {

    /** Nothing usable is stored: the record has not arrived. */
    data object Unknown : PeerAttachmentSupport

    /** The record does not list [PeerFeatures.ATTACHMENTS_1]. */
    data object Unsupported : PeerAttachmentSupport

    /** The organisation handles attachments and receives the kinds in [receive], up to [maxBytes]. */
    data class Supported(
        val receive: Set<AttachmentKind>,
        val maxBytes: Long,
    ) : PeerAttachmentSupport {

        /**
         * Whether an item of [kind] whose `padded_size` is [paddedSize] may be sent to this peer:
         * the kind is in its `receive` and the size is at most its `max_bytes`. A `max_bytes` above
         * [FeaturesLimits.MAX_PADDED_SIZE] counts as that limit, the largest `padded_size` there is.
         */
        fun accepts(kind: AttachmentKind, paddedSize: Long): Boolean = kind in receive && paddedSize in 0..minOf(maxBytes, FeaturesLimits.MAX_PADDED_SIZE)
    }
}
