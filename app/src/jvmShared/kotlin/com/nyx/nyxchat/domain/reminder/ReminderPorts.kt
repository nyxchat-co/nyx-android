package com.nyx.nyxchat.domain.reminder

import kotlinx.coroutines.flow.Flow

/** The reminders of the notes, as the encrypted database holds them. */
interface ReminderRepository {
    fun observeReminders(): Flow<List<NoteReminder>>

    /** When the mute of the Note to self chat ends, epoch millis; null while it is not muted. */
    fun observeMutedUntil(): Flow<Long?>

    /** Whether the Note to self chat is hidden; it then has no alarm at all. */
    fun observeHidden(): Flow<Boolean>

    /** @return false when [messageId] is not a note of the Note to self chat */
    suspend fun set(messageId: String, reminder: Reminder): Boolean

    suspend fun clear(messageId: String)
}

/**
 * What the alarm needs to fire without the PIN: the next time of each reminder and the chat's mute.
 * It holds ids and times only, never a note's text.
 */
data class ReminderEntry(val messageId: String, val reminder: Reminder, val fireAt: Long)

/** The pre-PIN copy of the reminders, kept outside the database and outside backups. */
interface ReminderIndex {
    fun entries(): List<ReminderEntry>

    fun put(entry: ReminderEntry)

    fun remove(messageId: String)

    fun mutedUntil(): Long

    fun setMutedUntil(until: Long)

    /** Whether the explainer for exact reminders has been shown once. */
    var exactExplained: Boolean

    fun clear()
}

interface ReminderAlarm {
    /** Whether the system lets the app set an exact alarm now. */
    fun canScheduleExact(): Boolean

    fun arm(messageId: String, at: Long)

    fun cancel(messageId: String)
}

/** Posts the notification of a reminder that came due. It carries no note text. */
interface ReminderNotifier {
    fun post(messageId: String, silent: Boolean)

    /** Takes every posted reminder out of the shade. */
    fun cancelAll()
}

/** Wipe and duress: no alarm outlives the account. */
fun interface ReminderWipe {
    fun cancelAll()
}
