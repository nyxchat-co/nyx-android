package com.nyx.nyxchat.domain.attachment.repository

import com.nyx.nyxchat.domain.attachment.model.PickedSource

/**
 * Reads what a picked source is before an item is created for it (`docs/protocols/attachments.md`, "On the device"): the
 * attach sheet's decision between an `image` and a `file`.
 */
interface PickedSourceRepository {
    /**
     * What the source at [uri] holds, by its bytes, and how long the provider says it is. A source
     * that cannot be opened is [com.nyx.nyxchat.domain.attachment.model.PickedSourceKind.OTHER]
     * with no size: the item then fails when it is prepared, as any picked file would.
     */
    suspend fun inspect(uri: String): PickedSource

    /**
     * Whether the video at [uri] is longer than
     * [com.nyx.nyxchat.domain.attachment.MediaLimits.MAX_VIDEO_DURATION_MS], as the transcoder's
     * probe reads it without decoding a frame. False when the probe reads no length:
     * the preparer then refuses the item itself.
     */
    suspend fun isTooLongVideo(uri: String): Boolean
}
