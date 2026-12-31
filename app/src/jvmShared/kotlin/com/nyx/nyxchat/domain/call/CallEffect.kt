package com.nyx.nyxchat.domain.call

import com.nyx.nyxchat.domain.call.model.CallId
import com.nyx.nyxchat.domain.call.model.CallLogEntry
import com.nyx.nyxchat.domain.call.model.CallMedia
import com.nyx.nyxchat.domain.call.model.CallPeer
import com.nyx.nyxchat.domain.call.model.CallSignal
import com.nyx.nyxchat.domain.call.model.IceCandidate
import com.nyx.nyxchat.domain.call.model.IceServersGrant
import com.nyx.nyxchat.domain.call.model.RenegotiationReason

/**
 * A command [CallManager] hands to the layers that can carry it out: the signal sender, the TURN
 * grant client, the media engine, the call log and the notifier. Effects arrive in the order the
 * state machine produced them, and the media effects of one call must run in that order (an
 * `AddRemoteCandidates` after the description it belongs to). Results come back as `CallEvent`s.
 *
 * Each [SendSignal], [ReleaseIceServers], [LogCall] and [DropCallLog] owes a [CallEvent.EffectFinished]
 * when it is carried out or has failed for good; until then the session close waits.
 *
 * What follows from the state alone (the Telecom call, the FGS and its types, the ringtone,
 * `CallActivity`) is derived from `CallState` instead.
 */
sealed interface CallEffect {

    /**
     * Relay [signal] to [peer]: packed with `packNoForward` from `peer.ourDid` to
     * `peer.peerDid`, with the `ttl_s` of `CallConstants.relayTtlSeconds` and, on an offer only,
     * `wake: {"kind": "ring"}`. The result comes back as `RelayAcked` or `RelayFailed`. Only
     * produced while the keys are open.
     * [answersRing] marks the answer to a ring: no `end` of that call goes unless the relay took it, or the call [connected],
     * which only a peer that has the answer can do.
     */
    data class SendSignal(val peer: CallPeer, val signal: CallSignal, val answersRing: Boolean = false, val connected: Boolean = false) : CallEffect

    /**
     * Check, by reading only, that a signal from `peer.ourDid` can be packed and sent on its mailbox link, for a call on a mailbox: the answer comes back as
     * `PackChecked` with [token], and only a successful pack lets the `ice-servers-request` go out, so no TURN credential is minted for a call
     * whose signals cannot be packed.
     */
    data class CheckPack(val token: Long, val peer: CallPeer) : CallEffect

    /** Send an `ice-servers-request` with a fresh id; reply as `IceServersGranted` or `IceServersRefused` with [token]. */
    data class RequestIceServers(val token: Long, val ourDid: String?) : CallEffect

    /** Send an `ice-servers-release` for [username]; best effort, no reply is awaited. */
    data class ReleaseIceServers(val username: String, val ourDid: String?) : CallEffect {
        override fun toString(): String = "ReleaseIceServers(…)"
    }

    /**
     * Create the PeerConnection with [grant], add the tracks for [media], `createOffer`,
     * `setLocalDescription` and gather; answer with `LocalDescriptionReady(op)`. The camera turns
     * on only when [media] is video and [cameraEnabled]; otherwise a video track starts disabled.
     */
    data class CreateOffer(val callId: CallId, val op: Long, val media: CallMedia, val cameraEnabled: Boolean, val grant: IceServersGrant) : CallEffect

    /**
     * Create the PeerConnection with [grant], `setRemoteDescription(offerSdp)` after the
     * receiver's candidate filter, `createAnswer` sending [media] (video `recvonly` or inactive
     * when [media] is audio), `setLocalDescription` and gather; answer with `LocalDescriptionReady(op)`.
     * The camera turns on only when [media] is video and [cameraEnabled]; otherwise a video track
     * starts disabled.
     */
    data class CreateAnswer(
        val callId: CallId,
        val op: Long,
        val offerSdp: String,
        val media: CallMedia,
        val cameraEnabled: Boolean,
        val grant: IceServersGrant,
    ) : CallEffect {
        override fun toString(): String = "CreateAnswer(op=$op, media=$media, cameraEnabled=$cameraEnabled)"
    }

    /** `setRemoteDescription` with the peer's answer, after the receiver's candidate filter. */
    data class ApplyAnswer(val callId: CallId, val sdp: String) : CallEffect {
        override fun toString(): String = "ApplyAnswer(sdp=${sdp.length} chars)"
    }

    /** Add the peer's trickled candidates for its description whose ufrag is [ufrag], after the receiver's candidate filter. */
    data class AddRemoteCandidates(val callId: CallId, val ufrag: String, val candidates: List<IceCandidate>, val complete: Boolean) : CallEffect {
        override fun toString(): String = "AddRemoteCandidates(candidates=${candidates.size}, complete=$complete)"
    }

    /**
     * `createOffer` for a renegotiation: with `iceRestart` for [RenegotiationReason.ICE_RESTART],
     * and the video transceiver set for [media] either way; then `setLocalDescription` and
     * gather; answer with `LocalDescriptionReady(op)`.
     */
    data class CreateRenegotiation(val callId: CallId, val op: Long, val reason: RenegotiationReason, val media: CallMedia) : CallEffect

    /**
     * Apply the peer's renegotiation and answer it sending [media]. With [rollback], first roll
     * back our own unanswered local description: the polite side of a collision.
     */
    data class AnswerRenegotiation(val callId: CallId, val op: Long, val remoteSdp: String, val media: CallMedia, val rollback: Boolean) : CallEffect {
        override fun toString(): String = "AnswerRenegotiation(op=$op, media=$media, rollback=$rollback)"
    }

    /** `setConfiguration` with refreshed credentials, before the ICE restart that moves the call onto them. */
    data class UpdateIceServers(val callId: CallId, val grant: IceServersGrant) : CallEffect

    /**
     * `track.setEnabled` on the camera track; no renegotiation. Also sent once the answer to an
     * audio-to-video renegotiation is applied, so the camera turns on only with the video section negotiated.
     */
    data class SetCameraEnabled(val callId: CallId, val enabled: Boolean) : CallEffect

    /** Replaces the camera picture with [sourceId], or puts the camera back for null; no renegotiation. The result comes back as `ScreenShareChanged`. */
    data class SetScreenShare(val callId: CallId, val sourceId: String?) : CallEffect

    /** Run the relay-only `getStats` guard; a failure comes back as `MediaFailed`. */
    data class VerifyRelayOnly(val callId: CallId) : CallEffect

    /** Release the PeerConnection, the microphone and the camera. */
    data class CloseMedia(val callId: CallId) : CallEffect

    /** No call holds media any more: whatever the engine still holds is released, and the microphone must be off. */
    data object ReleaseMedia : CallEffect

    /** Insert or update the call-log row; only produced with keys open. */
    data class LogCall(val entry: CallLogEntry) : CallEffect

    /** Delete the call-log row of a call that lost a glare: it continues as the peer's call. Only produced with keys open. */
    data class DropCallLog(val callId: CallId) : CallEffect

    /** The Answer of a ring that had to wait for the PIN or its offer was taken: a group call that still rings beside it ends as missed. */
    data object MissGroupRings : CallEffect

    /** Post the generic "Missed call" notification on `calls_missed`; no name, no Room. [callId] is null while the call it is for was never read. */
    data class NotifyMissedCall(val callId: CallId? = null) : CallEffect

    /** Another device of ours handled [callId]: the missed-call notification goes, where it stands for no other call. */
    data class WithdrawMissedCall(val callId: CallId) : CallEffect

    /** Tell the person's other devices that they declined [callId] of [peer], which began [ageMs] ago. Its end is reported with [CallEvent.EffectFinished]. */
    data class TellDeclined(val peer: CallPeer, val callId: CallId, val ageMs: Long) : CallEffect

    /** Take that notification back: the ring it stands for was a group call's, which says so itself or was joined after all. */
    data object ClearMissedCall : CallEffect

    /**
     * Dial with IfOpen operations if the socket is down, and drain the call lane: `FETCHING`
     * from the visible `CallActivity`, or the foreground 5 s redial. The only dials a ring leads
     * to, and both happen in the foreground.
     */
    data object FetchCallLane : CallEffect

    /** Raise the full-screen ring again, after a refused system answer. */
    data object RaiseFullScreenRing : CallEffect
}
