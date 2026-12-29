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

    /** The first raise of a call that has just begun to ring here: while it sounds it may open the call screen from the foreground or over the lock screen. */
    fun raiseFirstRing(aloud: Boolean) = raiseRing(aloud)

    /** The generic "Missed call" notification. */
    fun postMissedCall()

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

    /** The service could not go foreground for a ring: the ring is posted as the notification alone, with no service to take it back. */
    fun postRingWithoutService(aloud: Boolean) = raiseRing(aloud)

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
 * the ring is taken back once the call is answered or over. [firstRaise] is the first raise of a new ring ([NewRings]).
 */
fun CallSurface.follow(state: CallState, firstRaise: Boolean = false) {
    when {
        state.ringsHere -> if (firstRaise) raiseFirstRing(state.ringsWithSound) else raiseRing(state.ringsWithSound)
        state.phase == CallPhase.IDLE || state.phase == CallPhase.ENDED -> clearRing()
        else -> {
            clearRing()
            hostCall()
        }
    }
}

/**
 * Tells the first raise of each ring apart from the raises that follow it. A push ring and the offer that it turns into are one ring;
 * a ring of another call is a new one.
 */
class NewRings {
    private var raised: Any? = null

    /** Whether [state] rings a ring not raised before; call it for every state the ring follows. */
    fun isFirstRaise(state: CallState): Boolean {
        val ring: Any? = if (state.ringsHere) state.call?.callId ?: PushRing else null
        val last = raised
        raised = ring
        return ring != null && (last == null || (ring is CallId && last is CallId && ring != last))
    }

    private object PushRing
}
