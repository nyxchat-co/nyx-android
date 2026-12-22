package com.nyx.nyxchat.ui.inapp

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** A notice on screen; [id] changes with each new message and not when a duplicate extends the time. */
class ShownNotice(val id: Long, val notice: NyxNotice)

/**
 * What the banner shows and for how long. One notice at a time: a different one replaces the
 * current, the latest feedback being the one that matters, and one that reads the same only
 * restarts the clock. It stays while the user touches it and goes after [NOTICE_MS], or
 * [NOTICE_WITH_ACTION_MS] when it carries an action; one with [NyxNotice.onDismiss] has no clock.
 */
class NoticeController(private val scope: CoroutineScope) {
    private val current = MutableStateFlow<ShownNotice?>(null)
    val shown: StateFlow<ShownNotice?> = current.asStateFlow()

    private var timer: Job? = null
    private var touched = false
    private var lastId = 0L

    fun post(notice: NyxNotice) {
        val showing = current.value
        if (showing != null && showing.notice.readsAs(notice)) {
            current.value = ShownNotice(showing.id, notice)
        } else {
            touched = false
            current.value = ShownNotice(++lastId, notice)
        }
        arm()
    }

    fun dismiss() {
        timer?.cancel()
        touched = false
        current.value = null
    }

    fun withdraw(notice: NyxNotice) {
        if (current.value?.notice === notice) dismiss()
    }

    /** A finger is on the banner: the clock stops. */
    fun hold() {
        touched = true
        timer?.cancel()
    }

    /** The finger left: the full time runs again. */
    fun release() {
        touched = false
        arm()
    }

    private fun arm() {
        timer?.cancel()
        val showing = current.value ?: return
        if (touched || showing.notice.onDismiss != null) return
        val time = if (showing.notice.action != null) NOTICE_WITH_ACTION_MS else NOTICE_MS
        timer = scope.launch {
            delay(time)
            current.value = null
        }
    }

    companion object {
        const val NOTICE_MS = 4_000L
        const val NOTICE_WITH_ACTION_MS = 6_000L
    }
}
