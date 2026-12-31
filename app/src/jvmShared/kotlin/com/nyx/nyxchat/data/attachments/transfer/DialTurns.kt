package com.nyx.nyxchat.data.attachments.transfer

import com.nyx.nyxchat.domain.whistle.ChatSpacing
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The one queue for work that dials an account of its own without the person asking for that one chat: the transfer turns
 * ([WhistleTransfers]), the deletes of fetched blobs ([WhistleBlobDeletes]) and the automatic downloads of a mailbox chat
 * ([AutoDownloads]). One runs at a time, and each begins no sooner than a gap of 2 to 30 s ([ChatSpacing.drawGapMs])
 * after the one before it ended. The time that has passed since counts, so a turn that comes later does not wait again.
 */
@Singleton
class DialTurns internal constructor(
    private val spacing: ChatSpacing,
    private val clock: () -> Long,
) {
    @Inject
    constructor(spacing: ChatSpacing) : this(spacing, { System.nanoTime() / 1_000_000 })

    private val lock = Mutex()

    /** When the last turn that used the network ended, or when the main account was connected; null before either. */
    @Volatile private var since: Long? = null

    /** What the last turn was for, when the next one of the same may follow it with no gap. */
    private var last: String? = null

    /** Something else has just used the network, as a PIN or a foregrounding connects the main account: the next turn waits a gap from now. */
    fun owe() {
        since = clock()
        last = null
    }

    /** Runs [block] once no other turn runs, a gap after the last one. [block] says whether it used the network. */
    suspend fun take(mailbox: String? = null, block: suspend () -> Boolean) = lock.withLock {
        since?.takeUnless { mailbox != null && mailbox == last }?.let { delay(spacing.drawGapMs() - (clock() - it)) }
        var used = true
        try {
            used = block()
        } finally {
            if (used) {
                since = clock()
                last = mailbox
            }
        }
    }
}
