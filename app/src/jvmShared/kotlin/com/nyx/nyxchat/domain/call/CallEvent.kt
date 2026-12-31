package com.nyx.nyxchat.domain.call

import com.nyx.nyxchat.domain.call.model.CallFailure
import com.nyx.nyxchat.domain.call.model.CallId
import com.nyx.nyxchat.domain.call.model.CallLogEntry
import com.nyx.nyxchat.domain.call.model.CallMedia
import com.nyx.nyxchat.domain.call.model.CallPeer
import com.nyx.nyxchat.domain.call.model.CallSignal
import com.nyx.nyxchat.domain.call.model.IceCandidate
import com.nyx.nyxchat.domain.call.model.IceServersGrant

/**
 * Everything that moves the state machine of `docs/protocols/calls.md`, "State machine". [CallManager.handle] answers true
 * when the current state took the event, and false when it does not apply there: the event is
 * then dropped with no state change. Timers run inside [CallManager] and never arrive as events.
 */
sealed interface CallEvent {

    // The user.

    /**
     * The user starts a call. The caller has checked the calls protocol's preconditions: a `DIRECT`, `ACTIVE`
     * conversation we have not blocked, a session listing `call/1` and `ice-servers/1`, and
     * `RECORD_AUDIO` granted.
     */
    data class StartCall(val peer: CallPeer, val media: CallMedia, val warned: Boolean = false) : CallEvent

    /** Hang up or cancel the current call; on a ring, the same as [Decline]. */
    data object HangUp : CallEvent

    /** Answer on a generic ring: the way to the PIN, or to the named screen. */
    data object AnswerTapped : CallEvent

    /** The app PIN (or biometrics) succeeded in `CallActivity`; it sets the `KeyGate`. */
    data object PinVerified : CallEvent

    /** The person confirmed the IP warning that an answered ring shows ([com.nyx.nyxchat.domain.call.model.CallState.asksAddress]). Refusing it is a [Decline]. */
    data object AddressConfirmed : CallEvent

    /**
     * Answer on the call-waiting ring [callId]: on a locked phone it brings up the PIN pad, and the ring is waited for as long as its
     * caller rings.
     */
    data class AnswerWaitingTapped(val callId: CallId) : CallEvent

    /** Back on the PIN pad, or the second caller's card once it has something to ask first: the ring is as it was before the tap. */
    data object AnswerTakenBack : CallEvent

    /** Accept audio or Accept video on the named screen. A [callId] names the ring the person answered: another call that rings by then is not answered. */
    data class Accept(val media: CallMedia, val warned: Boolean = false, val callId: CallId? = null) : CallEvent

    /** Decline the ringing call. */
    data object Decline : CallEvent

    /** Decline the call-waiting ring. Its caller sees an ordinary decline, never that the person is on another call. */
    data object DeclineWaiting : CallEvent

    /**
     * "End & answer": the current call ends and the call-waiting ring [callId] is answered, with audio. [warned]: the person confirmed the
     * IP warning for it. Refused, with the current call left alone, where the answer would not go through.
     */
    data class EndAndAnswerWaiting(val callId: CallId, val warned: Boolean) : CallEvent

    /** Camera on or off. Turning it on in an audio call upgrades the call to video. */
    data class SetVideo(val enabled: Boolean) : CallEvent

    /** Share the screen or window [sourceId], or stop sharing for null. Sharing in an audio call upgrades it to video first, with the camera off. */
    data class SetScreenShare(val sourceId: String?) : CallEvent

    /**
     * The engine started or stopped sending the screen of [callId]. [sharing] is false too when a start failed and when the
     * share ended on its own (the window closed, the capture failed), so the peer is told either way.
     */
    data class ScreenShareChanged(val callId: CallId, val sharing: Boolean) : CallEvent

    /**
     * Telecom's `onAnswer` from a car, a watch or a headset. [CallManager.handle] answers true
     * only when it answered the call (a named ring, accepted with audio). Otherwise the adapter
     * returns false to Telecom within 5 s, and the manager raises the full-screen ring again
     * when the call needs the PIN, the IP warning or the microphone.
     */
    data object SystemAnswer : CallEvent

    // The session and the device.

    /**
     * The system ended the call without the person refusing it: Telecom's disconnect, as when an ordinary phone call is taken. A ring
     * ends as missed and nothing goes to its caller; an engaged call hangs up.
     */
    data object SystemEnded : CallEvent

    /**
     * A decrypted push of kind `call`. [sentTimeMs] is FCM's `sentTime`; [networkNowMs]
     * is `SystemClock.currentNetworkTimeClock()` at receipt, or null when it has no time; [ringId] is the mediator's id of the ring.
     */
    data class RingWake(val sentTimeMs: Long, val networkNowMs: Long?, val ringId: Long, val dismiss: DismissToken? = null) : CallEvent

    /** A decrypted push that says the caller ended the ring [ringId] before it was answered. */
    data class RingCancelled(val ringId: Long) : CallEvent

    /**
     * The mediator says that someone who could open the wake of our ring dismissed it, for the offer of the call [callId]
     * (`docs/protocols/calls.md`, "Ring dismiss"). It is not the callee's word: an unanswered call ends as a ring timeout.
     */
    data class RingDismissed(val callId: CallId) : CallEvent

    /**
     * A frame of the ring [ringId] was read and rings nothing: a group call's that is not for us, does not wake or is a second one of its
     * call, or a call's that was dropped. [missed]: a real caller's, which the person is told of.
     */
    data class RingRead(val ringId: Long, val missed: Boolean = false) : CallEvent

    /**
     * A group call is done with the generic [ring]: the call is [over], or what is left of the ring gives way to the group call's own
     * window, ring or notification. It applies only while the ring still stands as [seen], so never to one that a 1:1 offer took. A call
     * that is over with no [endSeen] was not found, and may still be on. [joins] is the call the answer joins, if it joins one.
     */
    data class GroupRingSettled(val ring: GenericRingPort.Ring, val seen: GenericRing, val over: Boolean, val endSeen: Boolean = true, val joins: String? = null) : CallEvent

    /** Navia and the database were opened by a user-driven session start (login or a PIN). */
    data object SessionOpened : CallEvent

    /** The socket's connection AUTH was acknowledged. */
    data object Authenticated : CallEvent

    /** `onSessionClosed`: the socket and Navia are closing. Deferred while a call is engaged. */
    data object SessionClosed : CallEvent

    /** `onLocked`: the app lock fired; every call surface turns generic until the PIN. */
    data object AppLocked : CallEvent

    /** The keyguard or the app session changed; the presentation is read again. */
    data object LockStateChanged : CallEvent

    /**
     * A `SendSignal`, `ReleaseIceServers`, `LogCall` or `DropCallLog` effect has been carried out, or has failed
     * for good. Until each has, the session close waits, so a hang-up during a deferred close still
     * sends its `end`, releases its credentials and writes its log row. [failedLog] is the entry of a `LogCall`
     * that could not be written; the manager keeps it for the next flush.
     */
    data class EffectFinished(val failedLog: CallLogEntry? = null) : CallEvent

    // Signalling.

    /**
     * A navia-call message from the call lane that passed the calls protocol's checks: authenticated, from the
     * peer of an `ACTIVE` `DIRECT` conversation we have not blocked, to our DID in it.
     * [ageMs] is the frame's `age_ms`, and [ringId] its `ring_id`, the id the wake of an offer names, or null when the frame has none.
     */
    data class SignalReceived(val peer: CallPeer, val signal: CallSignal, val ageMs: Long, val ringId: Long? = null) : CallEvent

    /** The probe pack of the [CallEffect.CheckPack] carrying [token] went through ([packed]) or did not. */
    data class PackChecked(val token: Long, val packed: Boolean) : CallEvent

    /** The `ice-servers` reply to the `RequestIceServers` effect carrying [token], after the client's URL filter. */
    data class IceServersGranted(val token: Long, val grant: IceServersGrant) : CallEvent

    /** The request carrying [token] was refused or failed, after the transport's own single resend. */
    data class IceServersRefused(val token: Long, val failure: CallFailure) : CallEvent

    /** The mediator acknowledged the relay of signal [seq] of [callId] (`replayed` counts as an acknowledgement). */
    data class RelayAcked(val callId: CallId, val seq: Long) : CallEvent

    /**
     * The relay of signal [seq] of [callId] was refused, after the transport's own resend.
     * [mayHaveBeenQueued] is true when an earlier attempt timed out, so the peer may still get it.
     */
    data class RelayFailed(val callId: CallId, val seq: Long, val failure: CallFailure, val mayHaveBeenQueued: Boolean) : CallEvent

    // The media engine.

    /**
     * The engine finished the description operation [op]: gathering completed or its 1.5 s cap
     * passed (half-trickle). [sdp] is filtered and its related addresses are blanked.
     */
    data class LocalDescriptionReady(val callId: CallId, val op: Long, val sdp: String) : CallEvent {
        override fun toString(): String = "LocalDescriptionReady(op=$op, sdp=${sdp.length} chars)"
    }

    /**
     * Local relay candidates gathered after the description went out, for the local description
     * whose ufrag is [ufrag]. The engine may hand over any number; the manager batches them.
     */
    data class LocalCandidates(val callId: CallId, val ufrag: String, val candidates: List<IceCandidate>, val complete: Boolean) : CallEvent {
        override fun toString(): String = "LocalCandidates(candidates=${candidates.size}, complete=$complete)"
    }

    /** ICE connected and DTLS done; reported again each time an ICE restart completes. */
    data class IceConnected(val callId: CallId) : CallEvent

    data class IceDisconnected(val callId: CallId) : CallEvent

    data class IceFailed(val callId: CallId) : CallEvent

    /** The default network changed. */
    data object NetworkChanged : CallEvent

    /** The engine cannot go on: no TURN URL left, a description failed, or the relay-only `getStats` guard failed. */
    data class MediaFailed(val callId: CallId) : CallEvent
}
