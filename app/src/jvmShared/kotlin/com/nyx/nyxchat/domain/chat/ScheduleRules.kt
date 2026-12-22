package com.nyx.nyxchat.domain.chat

import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.ConversationType
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId
import java.time.temporal.ChronoUnit

/**
 * What a scheduled send may be, and when. One definition for the composer's sheet, which
 * offers the presets, the use cases, which refuse a time in the past, and the tests.
 *
 * Only a direct chat or a group takes a scheduled message: a whistle thread has the organisation's
 * record to keep, and the note to self sends nothing. The chat must be active, as for any message
 * that leaves.
 */
object ScheduleRules {

    /** "Later today" is this far ahead, rounded up to the next full hour. */
    const val LATER_TODAY_AHEAD_HOURS = 3L

    /** "Tomorrow morning" is this hour of tomorrow, in the device's zone. */
    const val TOMORROW_MORNING_HOUR = 8

    /** Whether [conversation] takes a scheduled message: an active direct chat or group. */
    fun takes(conversation: Conversation?): Boolean {
        if (conversation == null || conversation.status != ConversationStatus.ACTIVE) return false
        return conversation.type == ConversationType.DIRECT || conversation.type == ConversationType.GROUP
    }

    /** Whether [at] is a time a message can be scheduled for at [now]: strictly in the future. */
    fun isAcceptable(at: Long, now: Long): Boolean = at > now

    /**
     * "Later today": [LATER_TODAY_AHEAD_HOURS] after [now], rounded up to the next full hour, in
     * [zone]; null when that is no longer today, so the preset is not offered late in the evening
     * where it would be tomorrow's.
     */
    fun laterToday(now: Long, zone: ZoneId): Long? {
        val start = Instant.ofEpochMilli(now).atZone(zone)
        val target = start.plusHours(LATER_TODAY_AHEAD_HOURS).truncatedTo(ChronoUnit.HOURS).let {
            // Rounded up: a time past the hour moves to the next one
            if (it.isBefore(start.plusHours(LATER_TODAY_AHEAD_HOURS))) it.plusHours(1) else it
        }
        return target.takeIf { it.toLocalDate() == start.toLocalDate() }?.toInstant()?.toEpochMilli()
    }

    /** "Tomorrow morning": [TOMORROW_MORNING_HOUR]:00 of the day after [now]'s, in [zone]. */
    fun tomorrowMorning(now: Long, zone: ZoneId): Long = Instant.ofEpochMilli(now).atZone(zone)
        .toLocalDate().plusDays(1).atTime(LocalTime.of(TOMORROW_MORNING_HOUR, 0)).atZone(zone).toInstant().toEpochMilli()
}
