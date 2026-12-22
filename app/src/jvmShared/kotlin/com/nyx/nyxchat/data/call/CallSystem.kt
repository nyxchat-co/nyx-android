package com.nyx.nyxchat.data.call

import com.nyx.nyxchat.domain.call.CallEvent
import com.nyx.nyxchat.domain.call.CallRoute
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow

/** The routes the platform offers a call's audio, and the one in use. */
data class CallAudio(val routes: Set<CallRoute> = emptySet(), val current: CallRoute? = null)

/** What a group call hears from the platform: the person hung up from outside the app, or the system held the call or took it off hold. */
class GroupCallHooks(val hangUp: () -> Unit, val held: (Boolean) -> Unit)

/**
 * What the platform's own call layer gives a call: where the audio can go, the system's own mute, and a system call that a group
 * call registers under. Telecom on the phone; the desktop has none of it and the person picks devices on the call screen.
 */
interface CallSystem {
    val audio: Flow<CallAudio>

    /** The system's mute (a headset button, the car), which moves the microphone as the in-app button does. */
    val systemMuted: Flow<Boolean>

    fun requestRoute(route: CallRoute)

    /** Registers a group call with the platform once; it ends with [endGroup]. */
    fun followGroup(callId: String?, video: Boolean, hooks: GroupCallHooks)

    fun endGroup()
}

/**
 * What the device tells the call state machine on its own: the screen and the keyguard changing, so a ring or a call turns generic
 * the moment the device locks, and the default network changing, which starts an ICE restart. Started once, with the runtime.
 */
interface CallDeviceSignals {
    fun start(scope: CoroutineScope, send: suspend (CallEvent) -> Unit)
}
