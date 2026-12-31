package com.nyx.nyxchat.desktop.shell

import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest

/**
 * Shortens the time that text of messages no longer on screen stays in the process. A String cannot be wiped: what was read or
 * typed lies in the heap until a collection, which an idle app may not see for hours. Once the window has been without focus for
 * [AFTER_MS], one full collection compacts the heap and hands the freed pages back to the system, as the launcher's heap ratios ask.
 *
 * The collection stops every thread for a moment, so it waits for the end of a call or a recording ([holdsSession]). The chat that
 * is still open keeps its text; a lock ends the process and everything in it.
 */
class HeapTrim(
    private val focused: Flow<Boolean>,
    private val holdsSession: () -> Boolean,
    private val collect: () -> Unit = System::gc,
) {
    suspend fun run() = focused.collectLatest { hasFocus ->
        if (hasFocus) return@collectLatest
        do delay(AFTER_MS) while (holdsSession())
        collect()
    }

    companion object {
        const val AFTER_MS = 30_000L
    }
}
