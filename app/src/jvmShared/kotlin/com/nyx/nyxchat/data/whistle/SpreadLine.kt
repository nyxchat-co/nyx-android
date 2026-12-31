package com.nyx.nyxchat.data.whistle

import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import javax.inject.Inject
import javax.inject.Singleton

/**
 * One line for the links that waited for Tor together, the whistle and the mailbox ones: the gap of each begins when the one
 * before it has ended, so no two are drawn to the same moment. A link that stops waiting leaves the line.
 */
@Singleton
class SpreadLine @Inject constructor() {
    private val line = Mutex()

    /** Returns once every wait asked for before has ended and [gapMs] have passed after that. */
    suspend fun wait(gapMs: Long) = line.withLock { delay(gapMs) }
}
