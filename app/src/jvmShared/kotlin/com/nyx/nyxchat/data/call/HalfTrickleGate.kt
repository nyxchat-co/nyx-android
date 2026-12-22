package com.nyx.nyxchat.data.call

import com.nyx.nyxchat.domain.call.CallConstants
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Half-trickle (`docs/protocols/calls.md`, "Media"): a description goes out when gathering completes or
 * [CallConstants.HALF_TRICKLE_WAIT_MS] after `setLocalDescription`, whichever comes first. It
 * opens once; after [cancel] it never opens.
 *
 * Under `GATHER_CONTINUALLY` libwebrtc may never report gathering complete, so the wait is the
 * usual way it opens. [onOpen] runs on [scope]'s dispatcher or on the caller's thread; the engine
 * runs both on its own serial dispatcher and only queues a command from it.
 */
internal class HalfTrickleGate(private val scope: CoroutineScope, private val onOpen: () -> Unit) {
    private enum class State { IDLE, WAITING, OPEN, CANCELLED }

    private var state = State.IDLE
    private var timer: Job? = null

    /** Starts the wait, right after `setLocalDescription`. Only the first call counts. */
    fun start() {
        if (state != State.IDLE) return
        state = State.WAITING
        timer = scope.launch {
            delay(CallConstants.HALF_TRICKLE_WAIT_MS)
            timer = null
            open()
        }
    }

    /** Native gathering completed: opens now when still waiting. */
    fun gatheringComplete() {
        if (state != State.WAITING) return
        timer?.cancel()
        timer = null
        open()
    }

    /** The description was rolled back or the call closed: the gate never opens. */
    fun cancel() {
        if (state == State.IDLE || state == State.WAITING) state = State.CANCELLED
        timer?.cancel()
        timer = null
    }

    private fun open() {
        if (state != State.WAITING) return
        state = State.OPEN
        onOpen()
    }
}
