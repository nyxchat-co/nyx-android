package com.nyx.nyxchat.util

import kotlinx.coroutines.CoroutineDispatcher
import kotlin.coroutines.CoroutineContext

/**
 * Runs every block on [delegate] and flags, on the running thread, the stretch while one of
 * those blocks runs.
 */
internal class RecordingDispatcher(private val delegate: CoroutineDispatcher) : CoroutineDispatcher() {
    private val running = ThreadLocal.withInitial { false }

    val isRunningHere: Boolean get() = running.get()

    override fun dispatch(context: CoroutineContext, block: Runnable) {
        delegate.dispatch(context) {
            val outer = running.get()
            running.set(true)
            try {
                block.run()
            } finally {
                running.set(outer)
            }
        }
    }
}
