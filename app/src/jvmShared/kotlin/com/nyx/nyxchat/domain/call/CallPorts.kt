package com.nyx.nyxchat.domain.call

import com.nyx.nyxchat.domain.call.model.CallId

/**
 * The monotonic clock every call timer runs on: `SystemClock.elapsedRealtime()` in the app
 * (`docs/protocols/calls.md`, "State machine"). It counts through deep sleep and cannot be set, so no timer and no
 * freshness rule depends on the wall clock.
 */
fun interface CallClock {
    fun elapsedRealtimeMs(): Long
}

/**
 * The key and lock state [CallManager] reads at the moment it decides. Each answer
 * is read fresh; nothing is cached.
 */
interface CallEnvironment {
    /**
     * Navia and the database are open: until `onSessionClosed`, which an engaged call defers
     *. Signals are sent, and `call_seen` and the call log are read and written, only
     * while this holds.
     */
    fun keysOpen(): Boolean

    /**
     * `sessionUsable` (docs/protocols/push.md, "What a woken app does"): Navia open, authenticated, and
     * `AppLockPolicy.shouldLock(...)` false. Its negation is "no keys" in the calls protocol.
     */
    fun sessionUsable(): Boolean

    /** `KeyguardManager.isKeyguardLocked()`, the one keyguard predicate for calls. */
    fun keyguardLocked(): Boolean

    /** The app is in the foreground: the only case in which a ring wake may lead to a dial by itself. */
    fun inForeground(): Boolean

    /** The device uses Tor for the main account, so a call's media leaves it. */
    fun usesTor(): Boolean

    /**
     * The app may use the microphone. Without it no call is answered: the ring stays, and answering on the named screen asks for it.
     * True where that screen is the only way to answer.
     */
    fun microphoneGranted(): Boolean = true

    /** A group call holds the device: a 1:1 offer is answered busy, and a 1:1 call cannot start. */
    fun otherCallEngaged(): Boolean = false
}

/**
 * Where the layers that carry out [CallEffect]s report back: [CallManager.handle] in the app, so
 * the wiring binds it with one line. True when the current state took the event.
 */
fun interface CallEventSink {
    suspend fun handle(event: CallEvent): Boolean
}

/**
 * A layer that carries out some of [CallManager]'s effects: the media engine, the signal sender,
 * the TURN grant client. [CallManager.effects] allows one collector; that collector offers each
 * effect to the handlers in order.
 */
interface CallEffectHandler {
    /**
     * Takes [effect] onto the handler's own ordered queue and returns at once: true when the
     * handler carries out effects of this kind, false when it leaves [effect] to another handler.
     * Effects a handler takes run in the order they were offered.
     */
    fun accept(effect: CallEffect): Boolean
}

/** Whether `call_seen` holds a call, and how. */
enum class CallSeenMark {
    /** The device rang or answered the call and has not recorded its end. */
    SEEN,

    /** An end, a glare loss or a local terminal state is recorded. */
    ENDED,
}

/**
 * The dedupe set `call_seen`: `sha256(call_id)` for every call the device has
 * rung, filed, ended or lost a glare on, for 30 days. It is separate from the visible log, so
 * clearing the log or a conversation leaves it alone. Only touched while keys are open.
 *
 * Either function may throw when the database fails; [CallManager] then drops the signal it was
 * deciding on rather than ring a call it cannot dedupe.
 */
interface CallSeenStore {
    /** The mark for [callId], or null when the set does not hold it. */
    suspend fun lookup(callId: CallId): CallSeenMark?

    /** Adds [callId], or marks it [CallSeenMark.ENDED] when [ended]. An ended mark is never cleared. */
    suspend fun record(callId: CallId, ended: Boolean)
}
