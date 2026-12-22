package com.nyx.nyxchat.domain.reminder

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The one "open this note" request a tap on a reminder's notification leaves, in memory only, like
 * `PendingBackupRequestStore`. The reminder's trampoline activity [offer]s it and starts the app
 * plainly; the main screen, which exists only past the PIN, [claim]s it once. A request older than
 * [TTL_NANOS] is forgotten, and a process death forgets it too (the tap's trampoline parks it
 * again in the new process).
 */
@Singleton
class PendingNoteRequestStore internal constructor(
    private val nanoTime: () -> Long,
) {
    @Inject
    constructor() : this(System::nanoTime)

    private class Request(val messageId: String, val at: Long)

    private val request = MutableStateFlow<Request?>(null)

    /** Whether a request waits. */
    val awaiting: Flow<Boolean> = request.map { it != null }

    fun offer(messageId: String) {
        request.value = Request(messageId, nanoTime())
    }

    /** The note of a request that waits and is fresh, once; empties the store. */
    fun claim(): String? {
        val taken = request.value ?: return null
        if (!request.compareAndSet(taken, null)) return null
        return taken.messageId.takeIf { nanoTime() - taken.at <= TTL_NANOS }
    }

    companion object {
        /** One hour. */
        const val TTL_NANOS = 3_600_000_000_000L
    }
}
