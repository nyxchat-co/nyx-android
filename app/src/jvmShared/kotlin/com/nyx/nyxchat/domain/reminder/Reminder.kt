package com.nyx.nyxchat.domain.reminder

/** How a reminder comes back after it fires. [wire] is the value a backup carries. */
enum class ReminderRepeat(val wire: String) {
    NONE("none"),
    DAILY("daily"),
    WEEKLY("weekly"),
    MONTHLY("monthly"),
    ;

    companion object {
        fun fromWire(value: String?): ReminderRepeat = entries.firstOrNull { it.wire == value } ?: NONE
    }
}

/**
 * A reminder on a note: [at] is the first time it fires (epoch millis, UTC), and for a repeating one
 * the anchor every later time is counted from, so a monthly reminder set on the 31st is back on the
 * 31st after a short month.
 */
data class Reminder(val at: Long, val repeat: ReminderRepeat)

/** A note that has a reminder, as the sync reads it. */
data class NoteReminder(val messageId: String, val reminder: Reminder)
