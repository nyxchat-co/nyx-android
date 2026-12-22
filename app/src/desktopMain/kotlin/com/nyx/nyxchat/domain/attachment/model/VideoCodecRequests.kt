package com.nyx.nyxchat.domain.attachment.model

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * The notice that says what a computer lacks to play or send videos ([VideoSupport]). It is raised once per run by the first video
 * picked that cannot go as a video; the window that hosts it takes it down.
 */
object VideoCodecRequests {
    private val shown = MutableStateFlow(false)
    private var raisedForPick = false
    private val asking = MutableStateFlow(false)
    private val turn = Mutex()

    @Volatile private var answer: CompletableDeferred<Boolean>? = null

    /** Whether a pick that could not be prepared waits for the user to say whether it goes as a file. */
    val choosing: StateFlow<Boolean> get() = asking

    /** Asks whether a video that cannot be prepared goes as a file, with its metadata; waits for [choose]. */
    suspend fun askSendAsFile(): Boolean = turn.withLock {
        val pending = CompletableDeferred<Boolean>()
        answer = pending
        asking.value = true
        try {
            pending.await()
        } finally {
            asking.value = false
            answer = null
        }
    }

    fun choose(sendAsFile: Boolean) {
        answer?.complete(sendAsFile)
    }

    val pending: StateFlow<Boolean> get() = shown

    /** For a pick: raised the first time only. */
    @Synchronized
    fun raiseForPick() {
        if (raisedForPick) return
        raisedForPick = true
        shown.value = true
    }

    fun taken() {
        shown.value = false
    }
}
