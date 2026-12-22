package com.nyx.nyxchat.ui.chat

internal const val RUN_MAX_GAP_MS = 3 * 60 * 1000L

/** One entry of the list in time order, oldest first; a null [senderId] is a system message, which never joins a run. */
internal data class RunInput(val senderId: String?, val timestamp: Long)

internal data class RunPosition(val joinsPrevious: Boolean, val joinsNext: Boolean)

internal fun runPositions(items: List<RunInput>): List<RunPosition> {
    val joinsNext = items.indices.map { index -> items.getOrNull(index + 1)?.let { joinsRun(items[index], it) } == true }
    return items.indices.map { index -> RunPosition(joinsPrevious = index > 0 && joinsNext[index - 1], joinsNext = joinsNext[index]) }
}

private fun joinsRun(earlier: RunInput, later: RunInput): Boolean = earlier.senderId != null &&
    earlier.senderId == later.senderId &&
    later.timestamp - earlier.timestamp in 0..RUN_MAX_GAP_MS &&
    dayOf(earlier.timestamp) == dayOf(later.timestamp)
