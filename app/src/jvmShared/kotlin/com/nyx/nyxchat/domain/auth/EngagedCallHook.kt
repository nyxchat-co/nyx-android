package com.nyx.nyxchat.domain.auth

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import javax.inject.Inject

/**
 * Tells the app lock whether a call holds the session open (`docs/protocols/calls.md`, "On the device").
 *
 * A call is engaged in `PREPARING`, `OFFERED`, `ACCEPTING`, `CONNECTING`, `ACTIVE` and
 * `RECONNECTING`. `RINGING`, `PENDING_UNLOCK`, `UNLOCKING` and `FETCHING` are not engaged: a call
 * that only rings never keeps the keys open past the lock.
 *
 * At the lock deadline [AuthenticationStateManager.onLocked] runs whatever this says. Only the
 * session close that follows it waits while [holdsSession] is true, and it runs the moment the
 * value turns false (`docs/protocols/push.md`, "What a woken app does").
 */
interface EngagedCallHook {
    /** True while a call is in one of the engaged states. */
    val isCallEngaged: StateFlow<Boolean>

    /** True while a call is engaged, and after it while its end is written down and sent. */
    val holdsSession: StateFlow<Boolean> get() = isCallEngaged
}

/**
 * The binding while the app has no calls: no call exists, so none is ever engaged and the session
 * closes at the lock deadline.
 */
class NoEngagedCallHook
@Inject
constructor() : EngagedCallHook {
    override val isCallEngaged: StateFlow<Boolean> = MutableStateFlow(false).asStateFlow()
}
