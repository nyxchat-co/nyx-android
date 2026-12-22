package com.nyx.nyxchat.data.attachments.view

import com.nyx.nyxchat.data.attachments.decode.DecodeFailure
import java.io.IOException

/**
 * Why an attachment could not be shown or played (`docs/protocols/attachments.md`, "On the device"). The UI shows
 * each one as "Couldn't be opened", except [Reason.TYPE_MISMATCH], for which the item shows as a
 * file with "Content doesn't match its type".
 *
 * The message is the reason (and the decoder's answer) only: no id, path, key or byte of the item.
 */
class AttachmentViewException(
    val reason: Reason,
    /** What the isolated decoder answered, for [Reason.UNDECODABLE]. */
    val decodeFailure: DecodeFailure? = null,
    cause: Throwable? = null,
) : IOException(decodeFailure?.let { "${reason.name}: ${it.name}" } ?: reason.name, cause) {

    enum class Reason {
        /** The session is locked or closed: nothing is read until the next PIN. */
        SESSION_CLOSED,

        /** No such item, or no file where its row says. */
        MISSING,

        /** The item's object is not on this device: not downloaded, or expired, corrupt or refused. */
        NOT_AVAILABLE,

        /** The item is not of a kind this view shows, or its bytes do not fit its kind and claimed type. */
        TYPE_MISMATCH,

        /** A chunk, or the header, did not open under the item's key. */
        CORRUPT,

        /** A download stopped growing before the bytes a read asked for landed. */
        STALLED,

        /** The isolated decoder returned no pixels; [decodeFailure] says why. */
        UNDECODABLE,
    }
}
