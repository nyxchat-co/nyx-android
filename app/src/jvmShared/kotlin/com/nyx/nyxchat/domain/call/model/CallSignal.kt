package com.nyx.nyxchat.domain.call.model

/**
 * One `https://didcomm.org/navia-call/1.0` message body (`docs/protocols/calls.md`, "The call protocol `navia-call/1.0`"), validated.
 *
 * Every body names its call and carries [seq]: an integer from 1, increasing per sender per
 * call. It identifies a message within a call so a redelivery can be dropped; it is not an
 * ordering rule. No body carries a time, an expiry, a device identifier or a name.
 *
 * Every [toString] leaves out the call id, the SDP and the candidates, so a signal can never
 * leak them into a log.
 */
sealed interface CallSignal {
    val callId: CallId
    val seq: Long

    /**
     * Caller to callee. Its `rev` is 1 on the wire, always: the offer is the caller's first
     * description, so the model does not carry it.
     */
    data class Offer(
        override val callId: CallId,
        override val seq: Long,
        /** What the caller asks for. */
        val media: CallMedia,
        /** The local description with the relay candidates gathered so far (half-trickle). */
        val sdp: String,
    ) : CallSignal {
        override fun toString(): String = "Offer(seq=$seq, media=$media, sdp=${sdp.length} chars)"
    }

    /** The answer to the offer (`rev` 1) or to a [Renegotiate]: [rev] is the revision it answers. */
    data class Answer(
        override val callId: CallId,
        override val seq: Long,
        val rev: Long,
        /** What the answering side will send. */
        val media: CallMedia,
        val sdp: String,
    ) : CallSignal {
        override fun toString(): String = "Answer(seq=$seq, rev=$rev, media=$media, sdp=${sdp.length} chars)"
    }

    /** A batch of trickled candidates for the sender's description whose `a=ice-ufrag` is [ufrag]. */
    data class Ice(
        override val callId: CallId,
        override val seq: Long,
        val ufrag: String,
        val candidates: List<IceCandidate>,
        /** End of candidates for [ufrag]; [candidates] may then be empty. */
        val complete: Boolean,
    ) : CallSignal {
        override fun toString(): String = "Ice(seq=$seq, candidates=${candidates.size}, complete=$complete)"
    }

    /**
     * A new description during a call. [rev] is the sender's description counter: the offer and
     * its answer were description 1 for both sides, and each renegotiation adds 1.
     */
    data class Renegotiate(
        override val callId: CallId,
        override val seq: Long,
        val rev: Long,
        val reason: RenegotiationReason,
        /** What the sender will send once this is answered. */
        val media: CallMedia,
        val sdp: String,
    ) : CallSignal {
        override fun toString(): String = "Renegotiate(seq=$seq, rev=$rev, reason=$reason, media=$media, sdp=${sdp.length} chars)"
    }

    /** The call is over for the sender. */
    data class End(
        override val callId: CallId,
        override val seq: Long,
        val reason: CallEndReason,
    ) : CallSignal {
        override fun toString(): String = "End(seq=$seq, reason=$reason)"
    }

    /**
     * The sender started or stopped sharing its screen over the call's video sender. It carries no description: the video
     * section stays as negotiated, so the receiver only changes how it draws the remote picture.
     */
    data class ScreenShare(
        override val callId: CallId,
        override val seq: Long,
        val sharing: Boolean,
    ) : CallSignal {
        override fun toString(): String = "ScreenShare(seq=$seq, sharing=$sharing)"
    }

    /** Reserved: v1 never sends it; a caller may show "Ringing" when it arrives. */
    data class Ringing(
        override val callId: CallId,
        override val seq: Long,
    ) : CallSignal {
        override fun toString(): String = "Ringing(seq=$seq)"
    }
}

/** One trickled candidate of an [CallSignal.Ice] batch. [toString] leaves the candidate out. */
data class IceCandidate(
    /** The `candidate:` line; a relay candidate with `raddr 0.0.0.0 rport 0`. */
    val candidate: String,
    /** The media section's `a=mid`; null when the peer left it out, as iOS does when its candidate has none. */
    val sdpMid: String?,
    val sdpMLineIndex: Int,
) {
    override fun toString(): String = "IceCandidate(sdpMid=$sdpMid, sdpMLineIndex=$sdpMLineIndex)"
}

/** The `reason` of an `end`. An unknown reason reads as [FAILED]. */
enum class CallEndReason {
    /** Either side, after the call connected. */
    HANGUP,

    /** The caller gave up before an answer. */
    CANCELLED,

    /** The caller's 60 s ring timeout ran out without an answer. */
    TIMEOUT,

    /** The callee's user declined; only sent while Navia is open. */
    DECLINED,

    /** The callee's user declined with "Busy" while in another call; never automatic. */
    BUSY,

    /** Media could not be established, re-established or kept relay-only. */
    FAILED,

    /** Sent by the loser of simultaneous offers for its own call. */
    GLARE,

    /** The caller's other ringing devices of the callee: another device of the callee's account answered or declined. */
    ELSEWHERE,
}

/** Why a [CallSignal.Renegotiate] was sent. */
enum class RenegotiationReason {
    /** New ufrag and password, possibly new TURN credentials. */
    ICE_RESTART,

    /** Video added, removed or its direction changed. */
    MEDIA,
}
