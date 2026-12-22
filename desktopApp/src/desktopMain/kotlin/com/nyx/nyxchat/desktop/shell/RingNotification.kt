package com.nyx.nyxchat.desktop.shell

import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

/** How a ring reaches the person: not at all, with Nyx's own tone, or through the system's notification, which the system silences under Focus. */
enum class RingPath { NONE, IN_APP, SYSTEM }

/** Do Not Disturb is absolute: a known Focus is silent, a known absence rings in the app, and an unknown state leaves the decision to the system. */
fun ringPath(focus: FocusState): RingPath = when (focus) {
    FocusState.ON -> RingPath.NONE
    FocusState.OFF -> RingPath.IN_APP
    FocusState.UNKNOWN -> RingPath.SYSTEM
}

/** The system notification of a ring: posted at once, posted again while the ring goes on, and withdrawn where the system allows. */
class RingNotification(private val sink: NotificationSink, private val systemFocus: SystemFocus) {
    private val repeating = HashMap<Int, ScheduledFuture<*>>()

    fun path(): RingPath = ringPath(systemFocus.state())

    /** Posts [text] under [id] and posts it again every few seconds, for [forMs] when given, until [end]. */
    @Synchronized
    fun begin(id: Int, text: String, repeat: Boolean = false, forMs: Long? = null) {
        repeating.remove(id)?.cancel(false)
        sink.show(id, text)
        if (!repeat) return
        repeating[id] = scheduler.scheduleWithFixedDelay({ again(id, text) }, REPEAT_MS, REPEAT_MS, TimeUnit.MILLISECONDS)
        if (forMs != null) scheduler.schedule({ end(id) }, forMs, TimeUnit.MILLISECONDS)
    }

    @Synchronized
    fun end(id: Int) {
        repeating.remove(id)?.cancel(false)
        sink.cancel(id)
    }

    @Synchronized
    private fun again(id: Int, text: String) {
        if (repeating.containsKey(id) && ringPath(systemFocus.state()) == RingPath.SYSTEM) sink.show(id, text)
    }

    private companion object {
        const val REPEAT_MS = 4_000L
        val scheduler = Executors.newSingleThreadScheduledExecutor { task -> Thread(task, "nyx-ring").apply { isDaemon = true } }
    }
}
