package com.nyx.nyxchat.data.attachments.control

import com.nyx.nyxchat.data.attachments.transfer.BlobTarget
import com.nyx.nyxchat.domain.websocket.model.ControlResult
import com.nyx.nyxchat.domain.websocket.model.NackCode

/**
 * A grant to upload one object, from `blob-upload-grant` (`docs/protocols/attachments.md`, "Mediator control frames and transport").
 *
 * @property blobId the id the mediator minted for the object
 * @property target the relay handle and token
 * @property validForSeconds how long the token lasts, counted on this device's clock
 *   from the moment the grant arrived
 * @property retentionDays how long the mediator keeps the object after the upload, R
 *
 * [toString] names the transport and the times only: the blob id, the handle and the token stay out.
 */
class BlobUploadGrant(
    val blobId: String,
    val target: BlobTarget,
    val validForSeconds: Long,
    val retentionDays: Int,
) {
    override fun toString(): String = "BlobUploadGrant(transport=${target.transport.wire}, validForSeconds=$validForSeconds, retentionDays=$retentionDays)"
}

/**
 * A grant to download one object, from `blob-download-grant` (`docs/protocols/attachments.md`, "Mediator control frames and transport").
 *
 * @property blobId the blob it grants, the one asked for
 * @property target the relay handle and token
 * @property ciphertextSize the object's length, the same as the descriptor's `ct_size`
 * @property validForSeconds how long a relay token lasts
 * @property expiresInSeconds how long the blob has left, in whole days
 *
 * [toString] names the transport and the times only.
 */
class BlobDownloadGrant(
    val blobId: String,
    val target: BlobTarget,
    val ciphertextSize: Long,
    val validForSeconds: Long,
    val expiresInSeconds: Long,
) {
    override fun toString(): String = "BlobDownloadGrant(transport=${target.transport.wire}, ciphertextSize=$ciphertextSize, validForSeconds=$validForSeconds, expiresInSeconds=$expiresInSeconds)"
}

/** What one `blob-*` request came to. */
sealed interface BlobControlResult<out T> {
    /** The mediator granted it: a grant, or [Unit] for a delete. */
    data class Success<out T>(val value: T) : BlobControlResult<T>

    data class Failed(val failure: BlobControlFailure) : BlobControlResult<Nothing>
}

/** What a caller does after a failed `blob-*` request (`docs/protocols/attachments.md`, "Mediator control frames and transport"). */
enum class BlobRetry {
    /** Ask again with a fresh id, after a back-off, or after the `retry_after_s` the NACK named. */
    LATER,

    /** Ask again once a connection newer than this one has authenticated, with its session and a fresh id. */
    NEXT_CONNECTION,

    /** Ask no more: the item fails, or for `gone` expires. */
    NEVER,
}

/** Why a `blob-*` request failed. None of them names a blob id, a URL or a token. */
sealed interface BlobControlFailure {
    /** What the caller does next. */
    val retry: BlobRetry

    /**
     * `blob/1` is not served on this connection: its AUTH ACK carried no session, its session
     * does not list `blob/1`, or the mediator ACKed the request as a type it does not know
     *. Nothing was granted.
     *
     * @property permanent true once this connection and the one before it both lacked `blob/1`,
     *   the two-connection rule: the item then fails with "Attachments aren't available on this
     *   server yet."
     */
    data class FeatureMissing(val permanent: Boolean) : BlobControlFailure {
        override val retry: BlobRetry get() = if (permanent) BlobRetry.NEVER else BlobRetry.NEXT_CONNECTION
    }

    /** Nothing was written, for [reason] ([ControlResult.NotSent]). */
    data class NotSent(val reason: ControlResult.NotSent.Reason) : BlobControlFailure {
        override val retry: BlobRetry get() = when (reason) {
            ControlResult.NotSent.Reason.NOT_CONNECTED,
            ControlResult.NotSent.Reason.NO_SESSION,
            ControlResult.NotSent.Reason.FEATURE_NOT_LISTED,
            ControlResult.NotSent.Reason.SESSION_CLOSING,
            ControlResult.NotSent.Reason.NO_SOCKET_DID,
            ControlResult.NotSent.Reason.NAVIA_CLOSED,
            ControlResult.NotSent.Reason.CONNECTION_CHANGED,
            -> BlobRetry.NEXT_CONNECTION

            ControlResult.NotSent.Reason.PACK_FAILED,
            ControlResult.NotSent.Reason.ID_IN_USE,
            ControlResult.NotSent.Reason.SOCKET_REFUSED,
            -> BlobRetry.LATER

            // A blob-* frame is a few hundred bytes; one over the frame budget stays over it
            ControlResult.NotSent.Reason.FRAME_TOO_LARGE -> BlobRetry.NEVER
        }
    }

    /**
     * The request was written and no answer came: it timed out, or [connectionLost] ended its
     * connection first. The mediator may have handled it, so asking again may be charged twice.
     */
    data class Unanswered(val connectionLost: Boolean) : BlobControlFailure {
        override val retry: BlobRetry get() = if (connectionLost) BlobRetry.NEXT_CONNECTION else BlobRetry.LATER
    }

    /**
     * The mediator refused with [code]. `not_callable`, which the mediator never
     * sends for `blob-*`, arrives as [NackCode.UNAVAILABLE], the way a code the type does not
     * define is read.
     *
     * @property retryAfterSeconds the NACK's `retry_after_s`; only `rate_limited` and
     *   `unavailable` carry one
     */
    data class Refused(val code: NackCode, val retryAfterSeconds: Long?) : BlobControlFailure {
        override val retry: BlobRetry get() = when (code) {
            NackCode.INVALID, NackCode.FORBIDDEN, NackCode.TOO_LARGE, NackCode.GONE -> BlobRetry.NEVER
            NackCode.STALE_SESSION -> BlobRetry.NEXT_CONNECTION
            // A build the mediator no longer takes is held until the app is updated, never failed
            NackCode.REPLAYED, NackCode.UNAVAILABLE, NackCode.NOT_CALLABLE, NackCode.UPDATE_REQUIRED, NackCode.PAYMENT_REQUIRED -> BlobRetry.LATER
            // Over a minute is a daily limit: the item fails, and the wait is kept for its Retry hint
            NackCode.RATE_LIMITED -> if ((retryAfterSeconds ?: 0) > DAILY_LIMIT_SECONDS) BlobRetry.NEVER else BlobRetry.LATER
        }

        private companion object {
            const val DAILY_LIMIT_SECONDS = 60L
        }
    }

    /** The answer broke the attachments protocol, for [problem]; nothing of it is used. */
    data class BadReply(val problem: Problem) : BlobControlFailure {
        override val retry: BlobRetry get() = BlobRetry.LATER

        /** The part of the reply that broke the attachments protocol. It names a member, never its value. */
        enum class Problem {
            /** The reply's type is not the one the request expects. */
            TYPE,

            /** The body is not a JSON object. */
            BODY,

            /** `blob` is missing, not a blob id, or not the blob asked about. */
            BLOB,

            /** `transport` is missing, unknown, or not one the request listed. */
            TRANSPORT,

            /** `url` is missing, or not a URL the app follows for that transport. */
            URL,

            /** A relay grant's `token` is missing or not base64url of 32 bytes. */
            TOKEN,

            /** `ct_size` is missing, out of range, or not the descriptor's. */
            CIPHERTEXT_SIZE,

            /** `valid_for`, `expires_in` or `retention_days` is missing or out of range. */
            VALIDITY,
        }
    }

    /** The request breaks the attachments protocol and was not sent: `ct_size` out of range, no or repeated transports, a blob id that is not one. */
    data object InvalidRequest : BlobControlFailure {
        override val retry: BlobRetry get() = BlobRetry.NEVER
    }
}
