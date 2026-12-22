package com.nyx.nyxchat.domain.attachment.model

/**
 * What an outbox replay of a `FAILED` message needs (`docs/protocols/attachments.md`, "Lifetimes").
 */
enum class OutboxReplay {
    /**
     * A text, or an attachment message whose items are all uploaded within their replay window:
     * its descriptor goes with the outbox, the way a text does, and no transfer job is needed.
     */
    SEND,

    /**
     * An item still has to be prepared or uploaded: a transfer job takes it, and such a job can be
     * scheduled only while the app is visible.
     */
    TRANSFER,

    /**
     * An uploaded blob is past `uploaded_at + R − 1 day` by the local clock: the message stays
     * `FAILED`, its items [TransferState.EXPIRED_BEFORE_SENDING], and only the user's Resend sends
     * it again, as a new message.
     */
    EXPIRED,
}
