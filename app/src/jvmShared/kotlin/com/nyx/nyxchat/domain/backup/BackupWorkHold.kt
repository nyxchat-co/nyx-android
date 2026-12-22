package com.nyx.nyxchat.domain.backup

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.CopyOnWriteArrayList
import javax.inject.Inject
import javax.inject.Singleton

/**
 * True while a backup is being written or a transfer is running on a phone that has a session. The
 * work runs in the application scope, so the screens the lock clears do not end it. The lock itself
 * is immediate; what waits for the last holder to release ([isActive] turns false) is the close of
 * the session ([com.nyx.nyxchat.domain.auth.AuthenticationStateManager]), since the work needs the
 * keys and the mediator socket.
 */
@Singleton
class BackupWorkHold @Inject constructor() {
    private val lock = Any()
    private var holders = 0
    private val _isActive = MutableStateFlow(false)
    val isActive: StateFlow<Boolean> = _isActive.asStateFlow()

    private val stoppers = CopyOnWriteArrayList<suspend () -> Unit>()

    /** Registers what ends a piece of this work for good, and waits until it has stopped; see [stopAll]. */
    fun onStop(stopper: suspend () -> Unit) {
        stoppers += stopper
    }

    /**
     * Cancels the running backup write and device transfer and waits for them to stop. A logout and
     * every erase of the device call it first, since the work reads the data the erase removes. A
     * transfer that is itself erasing this phone is left to finish.
     */
    suspend fun stopAll() {
        stoppers.forEach { it() }
    }

    fun acquire() {
        synchronized(lock) {
            holders++
            _isActive.value = true
        }
    }

    fun release() {
        synchronized(lock) {
            if (holders > 0) holders--
            _isActive.value = holders > 0
        }
    }
}
