package com.nyx.nyxchat.data.gcall

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch

/**
 * Runs the screen switches of a group call one at a time, so a stop never overtakes a start that still waits on the system's
 * dialog. A start that returns after the person stopped takes itself down at once, and nothing stays published.
 *
 * @param publish publishes the source as the room's screen track, or stops publishing for null; false when it did not start
 * @param wanted whether the person wants to share right now
 * @param failed called when a start did not publish
 */
internal class GroupScreenShares(
    scope: CoroutineScope,
    private val publish: suspend (String?) -> Boolean,
    private val wanted: () -> Boolean,
    private val failed: () -> Unit,
) {
    private val requests = Channel<String?>(Channel.UNLIMITED)

    @Volatile
    private var published = false

    init {
        scope.launch { for (sourceId in requests) switch(sourceId) }
    }

    fun request(sourceId: String?) {
        requests.trySend(sourceId)
    }

    /** The room closed: nothing is published any more. */
    fun reset() {
        published = false
    }

    private suspend fun switch(sourceId: String?) {
        if (sourceId == null) {
            if (published) publish(null)
            published = false
            return
        }
        if (!publish(sourceId)) {
            failed()
            return
        }
        published = true
        if (!wanted()) {
            published = false
            publish(null)
        }
    }
}
