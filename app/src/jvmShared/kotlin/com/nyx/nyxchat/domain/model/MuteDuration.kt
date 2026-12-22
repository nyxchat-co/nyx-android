package com.nyx.nyxchat.domain.model

import java.util.concurrent.TimeUnit

/** How long a mute lasts, as the mute sheet offers it. */
enum class MuteDuration(private val millis: Long?) {
    HOUR(TimeUnit.HOURS.toMillis(1)),
    EIGHT_HOURS(TimeUnit.HOURS.toMillis(8)),
    DAY(TimeUnit.DAYS.toMillis(1)),
    WEEK(TimeUnit.DAYS.toMillis(7)),
    ALWAYS(null),
    ;

    /** The [Conversation.mutedUntil] of a mute that starts at [now]. */
    fun until(now: Long): Long = millis?.let { now + it } ?: Conversation.MUTED_ALWAYS
}
