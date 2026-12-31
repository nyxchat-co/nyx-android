package com.nyx.nyxchat.domain.call

import com.nyx.nyxchat.domain.call.model.CallDirection
import com.nyx.nyxchat.domain.call.model.CallId
import com.nyx.nyxchat.domain.call.model.CallMedia
import com.nyx.nyxchat.domain.call.model.CallPeer
import com.nyx.nyxchat.domain.call.model.CallSignal
import com.nyx.nyxchat.domain.call.model.IceServersGrant
import com.nyx.nyxchat.domain.call.model.RenegotiationReason

/**
 * One call as [CallManager] holds it: everything the state machine needs beyond the phase.
 * Mutable, and touched only under the manager's lock. [toString] names no id, DID or SDP.
 */
internal class CallRecord(
    val callId: CallId,
    val direction: CallDirection,
    val peer: CallPeer,
    /** What the call was placed for: our own choice when outgoing, the offer's media when incoming. */
    val requestedMedia: CallMedia,
) {
    /** Incoming: the offer's description, applied at accept. */
    var offerSdp: String? = null

    /** Incoming: when the ring stops on the monotonic clock, `receipt + (50 000 − age_ms)`. */
    var ringDeadlineMs: Long = Long.MAX_VALUE

    /** What we send, once chosen: the caller's choice, or what the callee accepted with. */
    var localMedia: CallMedia? = null

    /** What the user wants to send; a renegotiation moves [localMedia] to it. */
    var desiredMedia: CallMedia? = null
    var remoteMedia: CallMedia? = null
    var cameraEnabled: Boolean = false
    var remoteRinging: Boolean = false

    /** The engine sends our screen over the video sender. */
    var screenSharing: Boolean = false

    /** A screen was asked for, at the engine or after the upgrade to video, and has not been answered yet. */
    var screenStarting: Boolean = false

    /** The peer said it shares its screen. */
    var remoteScreenSharing: Boolean = false

    /** The seq of the newest screen message from the peer: the mediator may deliver them out of order. */
    var remoteScreenSeq: Long = -1

    /** A screen asked for in an audio call: it starts once the renegotiation to video is answered. */
    var screenSourceAfterUpgrade: String? = null

    var consent = Consent()

    /**
     * The call was placed or answered with the person's own word on the IP warning, not merely covered by another call's. Unlike [consent]
     * a lock does not take it back: the media already goes out.
     */
    var addressAccepted = false

    /** Answer was tapped on its card as a second caller, so it may ring here for as long as its caller does. */
    var waitedFor = false

    /** The call reached `ACTIVE` at least once. */
    var connected: Boolean = false

    /** The monotonic time of the first `ACTIVE`, for the call screen's timer. */
    var connectedAtMs: Long? = null

    /** A call-log row exists, or is queued until the keys open. */
    var logged: Boolean = false

    /** Inbound seqs seen, for the redelivery rule of the calls protocol. */
    val inboundSeqs = SeqWindow()
    private var lastOutboundSeq = 0L

    /** Caller: the offer was handed to the relay, so the peer may get it whatever the reply. */
    var offerMayBeQueued: Boolean = false

    /** The seq of the offer, ours or the caller's. */
    var offerSeq: Long? = null

    /** Callee, until the answer goes out: every candidate the caller sent. */
    val callerIce = ArrayList<CallSignal.Ice>()

    /** Callee: the answer was handed to the relay. */
    var answerSeq: Long? = null

    // TURN.
    var grant: IceServersGrant? = null
    var grantToken: Long? = null
    var refreshToken: Long? = null

    /** A refresh failed and waits for the socket to authenticate again. */
    var refreshDue: Boolean = false

    /** Every username this call minted and has not released yet; all of them are released at the end. */
    val mintedUsernames = LinkedHashSet<String>()

    /** Usernames replaced by a refresh, released once the ICE restart onto the new ones completes. */
    val retiredUsernames = LinkedHashSet<String>()

    // The media engine.
    /** The engine holds media for this call (a PeerConnection, the microphone, maybe the camera). */
    var mediaStarted: Boolean = false
    var descriptionOp: Long? = null
    var descriptionKind: DescriptionKind? = null

    /** The ufrag of the last local description that went out; local candidate batches must match it. */
    var localUfrag: String? = null

    /** Local batches that arrived while a description was still in flight; sent once it goes out, if they match it. */
    val localCandidateBuffer = ArrayDeque<CallEvent.LocalCandidates>()

    /** A remote description is applied, so remote candidates for [remoteUfrag] can be added. */
    var remoteDescriptionSet: Boolean = false
    var remoteUfrag: String? = null
    val remoteIceBuffer = ArrayDeque<CallSignal.Ice>()

    /** The call is over: its offer and every candidate leave memory. A declined call that may still be answered has a copy filed. */
    fun forgetOffer() {
        offerSdp = null
        callerIce.clear()
        remoteIceBuffer.clear()
        localCandidateBuffer.clear()
    }

    // Renegotiation.
    /** Our own description counter: the offer and its answer were description 1. */
    var localRev: Long = 1L

    /** The highest `rev` of the peer's renegotiations applied so far. */
    var lastRemoteRev: Long = 0L

    /** The `rev` of the peer's renegotiation the description in flight answers. */
    var answeringRemoteRev: Long? = null
    var pendingRenegotiation: PendingRenegotiation? = null

    /** An ICE restart is due once no other description is in flight. */
    var needsIceRestart: Boolean = false

    /** An ICE restart was negotiated; the next `IceConnected` completes it. */
    var awaitingRestartConnected: Boolean = false

    /** When each connectivity restart of this call started, for the "3 restarts within 60 s" rule. */
    val restartTimes = ArrayDeque<Long>()

    fun nextSeq(): Long = ++lastOutboundSeq

    override fun toString(): String = "CallRecord(direction=$direction)"
}

/** What the description operation in flight will become once the engine finishes it. */
internal enum class DescriptionKind { OFFER, ANSWER, RENEGOTIATION, RENEGOTIATION_ANSWER }

/**
 * Our own renegotiation. [rev] and [sent] are set when it goes out; a polite rollback
 * clears them, and it goes out again with a new `rev` once the peer's renegotiation is answered.
 */
internal class PendingRenegotiation(val reason: RenegotiationReason, val media: CallMedia) {
    var rev: Long? = null
    var sent: Boolean = false
}
