package com.nyx.nyxchat.ui.calls

/** The calls picked in the Calls tab. Selection mode is on exactly while one is picked. */
data class CallSelection(val ids: Set<String> = emptySet()) {
    val isSelecting: Boolean get() = ids.isNotEmpty()

    fun toggle(callId: String) = CallSelection(if (callId in ids) ids - callId else ids + callId)

    /** Drops the picked calls that are no longer in the log. */
    fun keeping(callIds: Set<String>) = CallSelection(ids intersect callIds)
}
