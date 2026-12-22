package com.nyx.nyxchat.desktop.shell

import com.nyx.nyxchat.desktop.security.DesktopPinMacKey
import com.nyx.nyxchat.desktop.security.NoDeviceSecretStore
import com.nyx.nyxchat.desktop.storage.DesktopReminderIndex
import com.nyx.nyxchat.desktop.storage.sealedPreferences
import com.nyx.nyxchat.domain.message.schedule.ScheduleClock
import com.nyx.nyxchat.domain.reminder.NoteReminder
import com.nyx.nyxchat.domain.reminder.Reminder
import com.nyx.nyxchat.domain.reminder.ReminderEntry
import com.nyx.nyxchat.domain.reminder.ReminderNotifier
import com.nyx.nyxchat.domain.reminder.ReminderRepeat
import com.nyx.nyxchat.domain.reminder.ReminderRepository
import com.nyx.nyxchat.domain.reminder.Reminders
import java.io.File
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest

private const val START = 1_800_000_000_000L
private const val HOUR = 3_600_000L

@OptIn(ExperimentalCoroutinesApi::class)
class ChatTimersTest {
    private val directory = Files.createTempDirectory("nyx-timers").toFile()
    private val posted = mutableListOf<Pair<String, Boolean>>()
    private val notifier = object : ReminderNotifier {
        override fun post(messageId: String, silent: Boolean) {
            posted += messageId to silent
        }

        override fun cancelAll() = Unit
    }
    private val repository = object : ReminderRepository {
        val cleared = mutableListOf<String>()

        override fun observeReminders(): Flow<List<NoteReminder>> = emptyFlow()

        override fun observeMutedUntil(): Flow<Long?> = emptyFlow()

        override fun observeHidden(): Flow<Boolean> = emptyFlow()

        override suspend fun set(messageId: String, reminder: Reminder) = true

        override suspend fun clear(messageId: String) {
            cleared += messageId
        }
    }

    @AfterTest
    fun tearDown() {
        directory.deleteRecursively()
    }

    private fun index(): DesktopReminderIndex = DesktopReminderIndex(sealedPreferences(File(directory, "reminder_index.enc"), DesktopPinMacKey(NoDeviceSecretStore)))

    /** One run of the app: its own index over the file, its own jobs, its clock at [START] plus the test's virtual time. */
    private fun TestScope.start(index: DesktopReminderIndex = index()): Reminders {
        val clock = ScheduleClock { START + testScheduler.currentTime }
        val work = InProcessBackgroundWork(backgroundScope)
        lateinit var reminders: Reminders
        val alarm = DesktopReminderAlarm(work, clock::now) { reminders.onAlarm(it) }
        reminders = Reminders(dagger.Lazy<ReminderRepository> { repository }, index, alarm, notifier, clock)
        return reminders
    }

    @Test
    fun `a reminder fires at its time while the app runs`() = runTest {
        val reminders = start()
        reminders.sync(listOf(NoteReminder("note-1", Reminder(START + HOUR, ReminderRepeat.NONE))), mutedUntil = null)

        advanceTimeBy(HOUR - 1)
        runCurrent()
        assertTrue(posted.isEmpty())
        advanceTimeBy(2)
        runCurrent()

        assertEquals(listOf("note-1" to false), posted)
        assertTrue(index().entries().isEmpty())
    }

    @Test
    fun `a reminder of a muted chat fires silent`() = runTest {
        val reminders = start()
        reminders.sync(listOf(NoteReminder("note-1", Reminder(START + HOUR, ReminderRepeat.NONE))), mutedUntil = START + 2 * HOUR)

        advanceTimeBy(HOUR + 1)
        runCurrent()

        assertEquals(listOf("note-1" to true), posted)
    }

    @Test
    fun `a reminder that came due while the app was closed fires at the next start`() = runTest {
        index().put(ReminderEntry("note-1", Reminder(START - 3 * HOUR, ReminderRepeat.NONE), START - 3 * HOUR))

        val reminders = start()
        reminders.rearm()
        runCurrent()

        assertEquals(listOf("note-1" to false), posted)
        assertTrue(index().entries().isEmpty())
    }

    @Test
    fun `a repeating reminder missed while closed fires once and is set for its next time`() = runTest {
        val missed = START - 50 * HOUR
        index().put(ReminderEntry("note-1", Reminder(missed - HOUR, ReminderRepeat.DAILY), missed))

        val reminders = start()
        reminders.rearm()
        runCurrent()

        assertEquals(listOf("note-1" to false), posted)
        val next = index().entries().single().fireAt
        assertTrue(next > START && next <= START + 24 * HOUR)
        advanceTimeBy(next - START + 1)
        runCurrent()
        assertEquals(2, posted.size)
    }

    @Test
    fun `a reminder not yet due at the start waits for its time`() = runTest {
        index().put(ReminderEntry("note-1", Reminder(START + HOUR, ReminderRepeat.NONE), START + HOUR))

        start().rearm()
        runCurrent()
        assertTrue(posted.isEmpty())
        advanceTimeBy(HOUR + 1)
        runCurrent()

        assertEquals(1, posted.size)
    }

    @Test
    fun `a removed note's reminder does not fire`() = runTest {
        val reminders = start()
        reminders.sync(listOf(NoteReminder("note-1", Reminder(START + HOUR, ReminderRepeat.NONE))), mutedUntil = null)
        reminders.sync(emptyList(), mutedUntil = null)

        advanceTimeBy(2 * HOUR)
        runCurrent()

        assertTrue(posted.isEmpty())
    }
}
