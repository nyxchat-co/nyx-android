package com.nyx.nyxchat.ui.inapp

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.launch

/** A notice on screen; [id] changes with each new message and not when a duplicate extends the time. */
class ShownNotice(val id: Long, val notice: NyxNotice)

/**
 * What the banner shows and for how long. One notice at a time: a different one replaces the
 * current, the latest feedback being the one that matters, and one that reads the same only
 * restarts the clock. It stays while the user touches it and goes after [NOTICE_MS], or
 * [NOTICE_WITH_ACTION_MS] when it carries an action; one with [NyxNotice.onDismiss] has no clock.
 * One that [NyxNotice.returns] is back when the notice over it has gone.
 *
 * A lock takes down what belongs to the session it closed: all but a notice that waits for the
 * person and may show over the login screen.
 */
class NoticeController(private val scope: CoroutineScope, val isLocked: StateFlow<Boolean> = MutableStateFlow(false)) {
    private val current = MutableStateFlow<ShownNotice?>(null)
    val shown: StateFlow<ShownNotice?> = current.asStateFlow()

    private val beneath = ArrayDeque<ShownNotice>()
    private var timer: Job? = null
    private var touched = false
    private var lastId = 0L

    init {
        scope.launch { isLocked.drop(1).filter { it }.collect { dropSessionNotices() } }
    }

    fun post(notice: NyxNotice) {
        if (notice.isPastPinOnly && isLocked.value) return
        val under = beneath.indexOfFirst { it.notice.readsAs(notice) }
        if (under >= 0) {
            beneath[under] = ShownNotice(beneath[under].id, notice)
            return
        }
        val showing = current.value
        if (showing != null && showing.notice.readsAs(notice)) {
            current.value = ShownNotice(showing.id, notice)
        } else {
            if (showing != null && showing.notice.returns) beneath.addLast(showing)
            touched = false
            current.value = ShownNotice(++lastId, notice)
        }
        arm()
    }

    fun dismiss() {
        timer?.cancel()
        touched = false
        current.value = beneath.removeLastOrNull()
        arm()
    }

    fun withdraw(notice: NyxNotice) {
        beneath.removeAll { it.notice === notice }
        if (current.value?.notice === notice) dismiss()
    }

    private fun dropSessionNotices() {
        val outlivesLock = { shown: ShownNotice -> shown.notice.onDismiss != null && !shown.notice.isPastPinOnly }
        beneath.retainAll(outlivesLock)
        if (current.value?.let(outlivesLock) == false) dismiss()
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
            dismiss()
        }
    }

    companion object {
        const val NOTICE_MS = 4_000L
        const val NOTICE_WITH_ACTION_MS = 6_000L
    }
}
