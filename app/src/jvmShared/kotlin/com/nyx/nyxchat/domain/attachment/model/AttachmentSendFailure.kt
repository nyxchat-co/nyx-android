package com.nyx.nyxchat.domain.attachment.model

/**
 * Why one of this device's attachment messages failed for good, as its bubble tells the user
 * beside Retry (`docs/protocols/attachments.md`, "On the device"). Only the reasons the attachments protocol gives a line for are
 * here: a refusal the user cannot act on, or retries that ran out, leave the row at "Not sent".
 *
 * The transfer layer keeps the reason in memory while the process lives; the `attachments` table
 * has no column for it.
 */
enum class AttachmentSendFailure {
    /** The source's grant is gone, or so is the source: "Source no longer available". */
    SOURCE_GONE,

    /** Over the padded size cap: "This file is too large (max 100 MB)". */
    TOO_LARGE,

    /** A video over 15 minutes, refused before it was transcoded: "This video is too long (max 15 min)". */
    TOO_LONG,

    /** Reading, re-encoding or encrypting the source failed for good: "Couldn't prepare this item". */
    PREPARE_FAILED,

    /** `blob/1` was missing on two connections in a row: "Attachments aren't available on this server yet." */
    SERVER_UNAVAILABLE,

    /** A `rate_limited` above 60 s, a daily limit: "Daily attachment limit reached". */
    DAILY_LIMIT,

    /**
     * A whistle thread's organisation does not take the item, by the thread's record once the item
     * was prepared: "The organisation doesn't accept this file".
     */
    NOT_ACCEPTED,
}
