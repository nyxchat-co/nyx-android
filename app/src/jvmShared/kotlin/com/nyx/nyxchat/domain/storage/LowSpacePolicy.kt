package com.nyx.nyxchat.domain.storage

import java.util.concurrent.TimeUnit

/** When the phone counts as almost full, and how long a dismissed banner stays away. */
object LowSpacePolicy {
    private const val ONE_GIB = 1L shl 30
    private const val PERCENT = 10L

    /** The banner stays dismissed for this long. */
    val DISMISS_FOR_MILLIS: Long = TimeUnit.DAYS.toMillis(7)

    /** Free space under 10% of the total or under 1 GiB, whichever is smaller. */
    fun isLow(freeBytes: Long, totalBytes: Long): Boolean {
        if (totalBytes <= 0) return false
        val threshold = minOf(totalBytes * PERCENT / 100, ONE_GIB)
        return freeBytes < threshold
    }

    fun isDismissed(dismissedAt: Long?, now: Long): Boolean = dismissedAt != null && now - dismissedAt in 0 until DISMISS_FOR_MILLIS
}
