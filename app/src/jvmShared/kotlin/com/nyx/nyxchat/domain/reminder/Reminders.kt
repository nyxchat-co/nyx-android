package com.nyx.nyxchat.domain.reminder

import com.nyx.nyxchat.domain.message.schedule.ScheduleClock
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import java.time.ZoneId
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Keeps the alarms of the note reminders in step with the database, and fires them.
 *
 * The database is the truth while the app is unlocked ([sync]); the [ReminderIndex] is what a
 * closed app has, so a reminder fires, repeats and survives a reboot with no PIN. A one-time
 * reminder that fired while the database was shut is cleared at the next [sync]. The repository is
 * only asked for in [sync], which runs with the session open: a wake by an alarm builds no database.
 */
@Singleton
class Reminders internal constructor(
    private val repository: () -> ReminderRepository,
    private val index: ReminderIndex,
    private val alarm: ReminderAlarm,
    private val notifier: ReminderNotifier,
    private val clock: ScheduleClock,
    private val zone: () -> ZoneId,
) : ReminderWipe {
    @Inject
    constructor(
        repository: dagger.Lazy<ReminderRepository>,
        index: ReminderIndex,
        alarm: ReminderAlarm,
        notifier: ReminderNotifier,
        clock: ScheduleClock,
    ) : this(repository::get, index, alarm, notifier, clock, ZoneId::systemDefault)

    private val _fired = MutableSharedFlow<Unit>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    /** Emits after a reminder fired, so the session can clear a one-time one from the database. */
    val fired: SharedFlow<Unit> = _fired.asSharedFlow()

    /**
     * Makes the alarms and the index match [rows], the notes that have a reminder. While the Note to
     * self chat is [hidden] nothing is armed or indexed, so no alarm, and no restored one after a
     * reboot, can show that the chat exists; the next sync after it is shown again sets them up.
     */
    suspend fun sync(rows: List<NoteReminder>, mutedUntil: Long?, hidden: Boolean = false) {
        index.setMutedUntil(mutedUntil ?: 0L)
        val now = clock.now()
        val held = index.entries().associateBy { it.messageId }
        val shown = if (hidden) emptyList() else rows
        shown.forEach { (id, reminder) ->
            val entry = held[id]
            if (entry != null && entry.reminder == reminder) {
                alarm.arm(id, entry.fireAt)
                return@forEach
            }
            val fireAt = ReminderRules.nextAfter(reminder, now, zone())
            if (fireAt == null) {
                repository().clear(id)
                drop(id)
            } else {
                index.put(ReminderEntry(id, reminder, fireAt))
                alarm.arm(id, fireAt)
            }
        }
        val live = shown.mapTo(HashSet()) { it.messageId }
        held.keys.filter { it !in live }.forEach(::drop)
    }

    /** The alarm of [messageId] went off. */
    fun onAlarm(messageId: String) {
        val entry = index.entries().firstOrNull { it.messageId == messageId } ?: return
        val now = clock.now()
        notifier.post(messageId, silent = index.mutedUntil() > now)
        val next = if (entry.reminder.repeat == ReminderRepeat.NONE) null else ReminderRules.nextAfter(entry.reminder, maxOf(now, entry.fireAt), zone())
        if (next == null) {
            index.remove(messageId)
        } else {
            index.put(entry.copy(fireAt = next))
            alarm.arm(messageId, next)
        }
        _fired.tryEmit(Unit)
    }

    /** After a reboot, an update, a clock or zone change, or a new permission: the system's alarms are set again. */
    fun rearm() {
        val now = clock.now()
        index.entries().forEach { entry ->
            val fireAt = if (entry.fireAt <= now) entry.fireAt else ReminderRules.nextAfter(entry.reminder, now, zone()) ?: entry.fireAt
            index.put(entry.copy(fireAt = fireAt))
            alarm.arm(entry.messageId, fireAt)
        }
    }

    override fun cancelAll() {
        index.entries().forEach { alarm.cancel(it.messageId) }
        index.clear()
        notifier.cancelAll()
    }

    private fun drop(messageId: String) {
        alarm.cancel(messageId)
        index.remove(messageId)
    }
}
