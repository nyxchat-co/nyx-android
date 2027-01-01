package com.nyx.nyxchat.data.call

import com.nyx.nyxchat.domain.call.model.CallId
import com.nyx.nyxchat.domain.call.model.CallPhase
import com.nyx.nyxchat.domain.call.model.CallState

/**
 * What a call does outside the process: the ring, the missed-call notice and the foreground dial
 * (`docs/protocols/calls.md`, "State machine"). The app binds it to the notification and `CallActivity` layer.
 */
interface CallSurface {
    /** The generic full-screen ring (`RaiseFullScreenRing`). */
    fun raiseRing(aloud: Boolean)

    /** The full-screen ring raised again after a refused answer: it may open the call screen from the foreground or over the lock screen. */
    fun raiseNewRing(aloud: Boolean) = raiseRing(aloud)

    /**
     * The ring as the state has it, with [callId] null while the ring of a push has no call yet. A surface that tells a new ring by it may open
     * the call screen at its first raise, from the foreground or over the lock screen, while it sounds.
     */
    fun followRing(callId: CallId?, aloud: Boolean) = raiseRing(aloud)

    /** The generic "Missed call" notification, for the call [callId], null while it was never read. */
    fun postMissedCall(callId: CallId? = null)

    /** Another device of ours handled [callId]: the notification goes where it is for no other call ([MissedCallCover]). */
    fun withdrawMissedCall(callId: CallId) = Unit

    /** Takes back what [postMissedCall] posted. */
    fun clearMissedCall() = Unit

    /** The same for the last one alone: a notification that stood before it stays. */
    fun takeBackMissedCall() = Unit

    /** Starts the call service for a call that is engaged. */
    fun hostCall()

    /** Starts the call service for a group call that is engaged. */
    fun hostGroupCall() = hostCall()

    /** A screen of a call is visible, which lifts the background restriction: a host start the platform refused is tried again. */
    fun retryHost() = Unit

    /** Takes back the incoming ring [raiseRing] posted without the call service; the service removes its own. */
    fun clearRing()

    /** The call screen is on screen or gone: the ring moves between the notification and the screen at the next [raiseRing]. */
    fun setScreenVisible(visible: Boolean)

    /** The ring of a push is up, or over ([com.nyx.nyxchat.domain.notification.PushRingNotices]). */
    fun pushRingStarted() = Unit

    fun pushRingOver(opened: Boolean) = Unit

    /** Dial the mediator from the foreground and drain the call lane (`FETCHING`). */
    fun fetchCallLane()
}

/**
 * Shows a new [state] on the OS. A call that [CallState.ringsHere] raises the ring, aloud until
 * Answer: outside the foreground the service may not start unless a HIGH-priority wake brought the
 * ring, as for an offer over a socket the app kept open in the background, and the ring then shows
 * as the incoming notification instead of not at all. An engaged call is hosted by the service, and
 * the ring is taken back once the call is answered or over.
 */
fun CallSurface.follow(state: CallState) {
    when {
        state.ringsHere -> followRing(state.call?.callId, state.ringsWithSound)
        state.phase == CallPhase.IDLE || state.phase == CallPhase.ENDED -> clearRing()
        else -> {
            clearRing()
            hostCall()
        }
    }
}
