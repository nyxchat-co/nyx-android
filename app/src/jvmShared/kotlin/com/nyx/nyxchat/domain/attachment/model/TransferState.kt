package com.nyx.nyxchat.domain.attachment.model

/**
 * Where an attachment item is in its pipeline (`docs/protocols/attachments.md`, "On the device").
 *
 * The sender's item moves `PREPARING → ENCRYPTED → UPLOADING → UPLOADED`, or ends in [FAILED];
 * the items of a `FAILED` message whose blob outlived its replay window end in
 * [EXPIRED_BEFORE_SENDING]. The receiver's item moves `REMOTE → DOWNLOADING → AVAILABLE`,
 * or ends in [EXPIRED], [CORRUPT] or [REFUSED].
 */
enum class TransferState {
    /** Being re-encoded, transcoded or encrypted from its source. */
    PREPARING,

    /** Encrypted into its local file, waiting for an upload grant. */
    ENCRYPTED,

    /** Uploading; the session is kept so the upload resumes. */
    UPLOADING,

    /** Uploaded; the descriptor can go out once every item of the message is here. */
    UPLOADED,

    /** The send failed for good (a permanent refusal, a lost source, a failed preparation). */
    FAILED,

    /**
     * An item of a `FAILED` message that can no longer go under that message: a blob of it is
     * past `uploaded_at + R − 1 day` by the local clock. Shown as "Expired before
     * sending"; a Resend sends the message again as a new one.
     */
    EXPIRED_BEFORE_SENDING,

    /** Known from a descriptor, not downloaded yet. */
    REMOTE,

    /** Downloading; each chunk is verified as it lands. */
    DOWNLOADING,

    /** Downloaded, and the digest and the padding checked: ready to show or export. */
    AVAILABLE,

    /** The blob is gone from the server: its lifetime ran out before the download. */
    EXPIRED,

    /** The download failed verification; the file was deleted. */
    CORRUPT,

    /** Not accepted: a kind or size this device does not take from this sender. */
    REFUSED,
}
