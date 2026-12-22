package com.nyx.nyxchat.domain.backup

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The one "open Create backup" request a tap on the backup reminder leaves, in memory only, like
 * `PendingInviteStore`. The reminder's trampoline activity [offer]s it and starts the app plainly;
 * the main screen, which exists only past setup and the PIN, [claim]s it once. A request older than
 * [TTL_NANOS] is forgotten, and a process death forgets it too (the tap's trampoline parks it
 * again in the new process).
 */
@Singleton
class PendingBackupRequestStore internal constructor(
    private val nanoTime: () -> Long,
) {
    @Inject
    constructor() : this(System::nanoTime)

    private val offeredAt = MutableStateFlow<Long?>(null)

    /** Whether a request waits. */
    val awaiting: Flow<Boolean> = offeredAt.map { at -> at != null && nanoTime() - at <= TTL_NANOS }.distinctUntilChanged()

    fun offer() {
        offeredAt.value = nanoTime()
    }

    /** True once for a request that waits and is fresh; empties the store. */
    fun claim(): Boolean {
        val at = offeredAt.value ?: return false
        if (!offeredAt.compareAndSet(at, null)) return false
        return nanoTime() - at <= TTL_NANOS
    }

    companion object {
        /** One hour. */
        const val TTL_NANOS = 3_600_000_000_000L
    }
}
