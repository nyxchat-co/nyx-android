package com.nyx.nyxchat.domain.reminder

import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.temporal.ChronoUnit

/** When a note reminder may be set for, and when it fires next. */
object ReminderRules {

    /** The hour a reminder defaults to when the next full hour of today has passed. */
    const val MORNING_HOUR = 9

    fun isAcceptable(at: Long, now: Long): Boolean = at > now

    /** A reminder that repeats may keep an anchor that has passed: [nextAfter] still finds its next time. */
    fun isAcceptable(reminder: Reminder, now: Long): Boolean = reminder.repeat != ReminderRepeat.NONE || isAcceptable(reminder.at, now)

    /** The next full hour today, or [MORNING_HOUR]:00 tomorrow when that is no longer today. */
    fun defaultTime(now: Long, zone: ZoneId): Long {
        val start = Instant.ofEpochMilli(now).atZone(zone)
        val nextHour = start.truncatedTo(ChronoUnit.HOURS).plusHours(1)
        if (nextHour.toLocalDate() == start.toLocalDate()) return nextHour.toInstant().toEpochMilli()
        return start.toLocalDate().plusDays(1).atTime(MORNING_HOUR, 0).atZone(zone).toInstant().toEpochMilli()
    }

    /**
     * The first time of [reminder] after [now]: its own time while that is ahead, then the anchor
     * plus whole days, weeks or months. A month is added to the anchor each time, never to the
     * previous result, so a day that a short month lacks falls back to the month's last day without
     * moving the later months. Null for a one-time reminder that has passed.
     */
    fun nextAfter(reminder: Reminder, now: Long, zone: ZoneId): Long? {
        if (reminder.at > now) return reminder.at
        if (reminder.repeat == ReminderRepeat.NONE) return null
        val anchor = Instant.ofEpochMilli(reminder.at).atZone(zone)
        val unit = when (reminder.repeat) {
            ReminderRepeat.DAILY -> ChronoUnit.DAYS
            ReminderRepeat.WEEKLY -> ChronoUnit.WEEKS
            else -> ChronoUnit.MONTHS
        }
        var steps = unit.between(anchor, Instant.ofEpochMilli(now).atZone(zone)).coerceAtLeast(0)
        var candidate: ZonedDateTime = anchor.plus(steps, unit)
        while (candidate.toInstant().toEpochMilli() <= now) {
            steps++
            candidate = anchor.plus(steps, unit)
        }
        return candidate.toInstant().toEpochMilli()
    }
}
