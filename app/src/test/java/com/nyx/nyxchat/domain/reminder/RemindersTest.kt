package com.nyx.nyxchat.domain.reminder

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneOffset

class RemindersTest {

    private val hour = 3_600_000L
    private val day = 24 * hour
    private var now = utc(2026, 12, 7, 12)

    private val repository = FakeRepository()
    private val index = FakeIndex()
    private val alarm = FakeAlarm()
    private val notifier = FakeNotifier()
    private val reminders = Reminders({ repository }, index, alarm, notifier, { now }, { ZoneOffset.UTC })

    private fun utc(year: Int, month: Int, dayOfMonth: Int, hour: Int): Long = LocalDateTime.of(year, month, dayOfMonth, hour, 0).toInstant(ZoneOffset.UTC).toEpochMilli()

    @Test
    fun `should arm an alarm and index a reminder that is ahead`() = runTest {
        val reminder = Reminder(now + hour, ReminderRepeat.NONE)

        reminders.sync(listOf(NoteReminder("a", reminder)), mutedUntil = null)

        assertEquals(mapOf("a" to now + hour), alarm.armed)
        assertEquals(listOf(ReminderEntry("a", reminder, now + hour)), index.entries())
    }

    @Test
    fun `should cancel the alarm of a note that is gone`() = runTest {
        reminders.sync(listOf(NoteReminder("a", Reminder(now + hour, ReminderRepeat.NONE))), null)

        reminders.sync(emptyList(), null)

        assertTrue(alarm.armed.isEmpty())
        assertTrue(index.entries().isEmpty())
    }

    @Test
    fun `should clear a one-time reminder that is already past and arm nothing`() = runTest {
        reminders.sync(listOf(NoteReminder("a", Reminder(now - hour, ReminderRepeat.NONE))), null)

        assertEquals(listOf("a"), repository.cleared)
        assertTrue(alarm.armed.isEmpty())
    }

    @Test
    fun `should replace the alarm when the reminder is edited`() = runTest {
        reminders.sync(listOf(NoteReminder("a", Reminder(now + hour, ReminderRepeat.NONE))), null)

        reminders.sync(listOf(NoteReminder("a", Reminder(now + 2 * hour, ReminderRepeat.DAILY))), null)

        assertEquals(mapOf("a" to now + 2 * hour), alarm.armed)
        assertEquals(ReminderRepeat.DAILY, index.entries().single().reminder.repeat)
    }

    @Test
    fun `should post the notification of a one-time reminder once and forget it`() = runTest {
        reminders.sync(listOf(NoteReminder("a", Reminder(now + hour, ReminderRepeat.NONE))), null)
        now += hour

        reminders.onAlarm("a")
        reminders.onAlarm("a")

        assertEquals(listOf("a" to false), notifier.posted)
        assertTrue(index.entries().isEmpty())
    }

    @Test
    fun `should schedule the next occurrence after a repeating reminder fires`() = runTest {
        reminders.sync(listOf(NoteReminder("a", Reminder(now + hour, ReminderRepeat.DAILY))), null)
        now += hour

        reminders.onAlarm("a")

        assertEquals(now + day, index.entries().single().fireAt)
        assertEquals(now + day, alarm.armed["a"])
    }

    @Test
    fun `should post silently while the chat is muted and aloud once the mute ends`() = runTest {
        reminders.sync(listOf(NoteReminder("a", Reminder(now + hour, ReminderRepeat.DAILY))), mutedUntil = now + 2 * hour)

        now += hour
        reminders.onAlarm("a")
        now += day
        reminders.onAlarm("a")

        assertEquals(listOf("a" to true, "a" to false), notifier.posted)
    }

    @Test
    fun `should post silently for a mute with no end`() = runTest {
        reminders.sync(listOf(NoteReminder("a", Reminder(now + hour, ReminderRepeat.NONE))), mutedUntil = Long.MAX_VALUE)
        now += hour

        reminders.onAlarm("a")

        assertEquals(listOf("a" to true), notifier.posted)
    }

    @Test
    fun `should hold no alarm while the Note to self chat is hidden, and set it up again when shown`() = runTest {
        val rows = listOf(NoteReminder("a", Reminder(now + hour, ReminderRepeat.DAILY)))
        reminders.sync(rows, null)

        reminders.sync(rows, null, hidden = true)

        assertTrue(alarm.armed.isEmpty())
        assertTrue(index.entries().isEmpty())

        reminders.sync(rows, null)

        assertEquals(setOf("a"), alarm.armed.keys)
    }

    @Test
    fun `should do nothing for a note that is no longer indexed`() {
        reminders.onAlarm("gone")

        assertTrue(notifier.posted.isEmpty())
    }

    @Test
    fun `should arm every alarm again after a boot, a late one at once`() = runTest {
        reminders.sync(listOf(NoteReminder("later", Reminder(now + day, ReminderRepeat.NONE)), NoteReminder("due", Reminder(now + hour, ReminderRepeat.NONE))), null)
        alarm.armed.clear()
        now += 2 * hour

        reminders.rearm()

        assertEquals(mapOf("later" to now - 2 * hour + day, "due" to now - hour), alarm.armed)
    }

    @Test
    fun `should cancel every alarm and empty the index on a wipe`() = runTest {
        reminders.sync(listOf(NoteReminder("a", Reminder(now + hour, ReminderRepeat.NONE)), NoteReminder("b", Reminder(now + day, ReminderRepeat.WEEKLY))), null)

        reminders.cancelAll()

        assertTrue(alarm.armed.isEmpty())
        assertTrue(index.entries().isEmpty())
        assertEquals(1, notifier.clearedAll)
    }

    @Test
    fun `should post silently for a mute set after the reminder was scheduled`() = runTest {
        val rows = listOf(NoteReminder("a", Reminder(now + hour, ReminderRepeat.NONE)))
        reminders.sync(rows, null)
        reminders.sync(rows, Long.MAX_VALUE)
        now += hour

        reminders.onAlarm("a")

        assertEquals(listOf("a" to true), notifier.posted)
    }

    private class FakeRepository : ReminderRepository {
        val cleared = mutableListOf<String>()

        override fun observeReminders(): Flow<List<NoteReminder>> = emptyFlow()

        override fun observeMutedUntil(): Flow<Long?> = emptyFlow()

        override fun observeHidden(): Flow<Boolean> = emptyFlow()

        override suspend fun set(messageId: String, reminder: Reminder) = true

        override suspend fun clear(messageId: String) {
            cleared += messageId
        }
    }

    private class FakeIndex : ReminderIndex {
        private val held = LinkedHashMap<String, ReminderEntry>()
        private var muted = 0L

        override fun entries() = held.values.toList()

        override fun put(entry: ReminderEntry) {
            held[entry.messageId] = entry
        }

        override fun remove(messageId: String) {
            held.remove(messageId)
        }

        override fun mutedUntil() = muted

        override fun setMutedUntil(until: Long) {
            muted = until
        }

        override var exactExplained = false

        override fun clear() = held.clear()
    }

    private class FakeAlarm : ReminderAlarm {
        val armed = LinkedHashMap<String, Long>()

        override fun canScheduleExact() = true

        override fun arm(messageId: String, at: Long) {
            armed[messageId] = at
        }

        override fun cancel(messageId: String) {
            armed.remove(messageId)
        }
    }

    private class FakeNotifier : ReminderNotifier {
        val posted = mutableListOf<Pair<String, Boolean>>()
        var clearedAll = 0

        override fun post(messageId: String, silent: Boolean) {
            posted += messageId to silent
        }

        override fun cancelAll() {
            clearedAll++
        }
    }
}
