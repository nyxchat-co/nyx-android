package com.nyx.nyxchat.domain.websocket.model

/**
 * Outcome of one control request to the mediator (`docs/protocols/whistles.md`, "Transport: one socket over Tor per whistle" and
 * "Replies and NACKs"). The mediator answers each control frame with exactly one direct frame: its
 * ACK, or in place of the ACK a content reply or a NACK.
 *
 * [Acked], [Replied] and [Nacked] say what the mediator did. [TimedOut] and [ConnectionLost] leave it
 * unknown: the frame was written and may or may not have been handled, so a request sent again with
 * a fresh id may be handled twice. [NotSent] means nothing was written.
 */
sealed interface ControlResult {
    /**
     * The mediator ACKed the request. For a request that expects a content reply, a plain ACK comes
     * from a mediator that does not serve its type, and reads as the feature being absent.
     */
    data object Acked : ControlResult

    /**
     * The mediator answered with a content reply of [type] that names the request by its
     * `request_id`.
     *
     * @property body the reply's body as JSON text, `request_id` included. A reply can carry grants,
     *   URLs and tokens, so [toString] leaves it out.
     */
    data class Replied(val type: String, val body: String) : ControlResult {
        override fun toString(): String = "Replied(type=$type)"
    }

    /**
     * The mediator refused the request.
     *
     * @property retryAfterSeconds the wait the NACK named, in whole seconds, or null when it named
     *   none. Only [NackCode.RATE_LIMITED] and [NackCode.UNAVAILABLE] carry one.
     */
    data class Nacked(val code: NackCode, val retryAfterSeconds: Long?) : ControlResult

    /** Nothing was written to the socket, for [reason]. */
    data class NotSent(val reason: Reason) : ControlResult {
        enum class Reason {
            /** No authenticated connection. */
            NOT_CONNECTED,

            /** The connection's AUTH ACK carried no session: a mediator before the mediator 1.2.8, which is sent no control frame. */
            NO_SESSION,

            /** The connection's session does not list every feature the request needs. */
            FEATURE_NOT_LISTED,

            /** The app lock's deadline has passed, and the session is closing ([com.nyx.nyxchat.domain.auth.LockDeadlineCheck]). */
            SESSION_CLOSING,

            /** No socket DID to send from, or it could not be read. */
            NO_SOCKET_DID,

            /** Navia is closed, as behind the app lock; nothing here reopens it. */
            NAVIA_CLOSED,

            /** The frame could not be built or packed. */
            PACK_FAILED,

            /** The connection the frame was built for ended or was replaced before the write. */
            CONNECTION_CHANGED,

            /** A request with the same id is still waiting for its answer. */
            ID_IN_USE,

            /** The packed frame is over the app's frame budget ([FrameTooLargeException]). */
            FRAME_TOO_LARGE,

            /** The socket refused the frame: it is closing, or its buffer is full. */
            SOCKET_REFUSED,
        }
    }

    /** The frame was written and no answer came within the wait. */
    data object TimedOut : ControlResult

    /** The frame was written and its connection ended before an answer came. */
    data object ConnectionLost : ControlResult
}
