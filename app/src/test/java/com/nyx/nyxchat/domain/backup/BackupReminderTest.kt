package com.nyx.nyxchat.domain.backup

import com.nyx.nyxchat.domain.storage.AutoDeleteJob
import com.nyx.nyxchat.domain.storage.CountingScheduler
import com.nyx.nyxchat.domain.storage.FakeSessionOpening
import com.nyx.nyxchat.domain.storage.FixedClock
import com.nyx.nyxchat.domain.storage.InMemoryStorageSettings
import com.nyx.nyxchat.domain.storage.RecordingReminderNotifier
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.concurrent.TimeUnit

class BackupReminderTest {
    private val day = TimeUnit.DAYS.toMillis(1)
    private val start = 100 * day

    private fun decide(
        now: Long,
        interval: BackupReminderInterval = BackupReminderInterval.MONTHLY,
        lastBackupAt: Long? = null,
        startedAt: Long? = start,
        lastRemindedAt: Long? = null,
    ) = BackupReminderPolicy.decide(now, interval, lastBackupAt, startedAt, lastRemindedAt)

    @Test
    fun `off never reminds`() {
        assertEquals(ReminderDecision.Nothing, decide(now = start + 500 * day, interval = BackupReminderInterval.OFF))
    }

    @Test
    fun `a monthly reminder waits 30 days from the start for a user who never backed up`() {
        assertEquals(ReminderDecision.Nothing, decide(now = start + 30 * day - 1))
        assertEquals(ReminderDecision.NeverBackedUp, decide(now = start + 30 * day))
    }

    @Test
    fun `a weekly reminder waits 7 days`() {
        assertEquals(ReminderDecision.Nothing, decide(now = start + 6 * day, interval = BackupReminderInterval.WEEKLY))
        assertEquals(ReminderDecision.NeverBackedUp, decide(now = start + 7 * day, interval = BackupReminderInterval.WEEKLY))
    }

    @Test
    fun `after a backup the interval counts from the backup and the message says how many days`() {
        val backup = start + 10 * day
        assertEquals(ReminderDecision.Nothing, decide(now = backup + 29 * day, lastBackupAt = backup))
        assertEquals(ReminderDecision.DaysSinceBackup(33), decide(now = backup + 33 * day, lastBackupAt = backup))
    }

    @Test
    fun `nothing is due before the count has started`() {
        assertEquals(ReminderDecision.Nothing, decide(now = start + 900 * day, startedAt = null))
    }

    @Test
    fun `a reminder is not repeated within one interval`() {
        val now = start + 40 * day
        assertEquals(ReminderDecision.Nothing, decide(now = now, lastRemindedAt = now - 2 * day))
        assertEquals(ReminderDecision.NeverBackedUp, decide(now = start + 70 * day, lastRemindedAt = now))
    }

    @Test
    fun `the check posts once, records it, and stays quiet when nothing is due`() {
        val settings = InMemoryStorageSettings().apply { started = start }
        val clock = FixedClock(start + 31 * day)
        val notifier = RecordingReminderNotifier()
        val run = RunBackupReminderUseCase(settings, clock, notifier)

        assertTrue(run())
        assertEquals(listOf<ReminderDecision>(ReminderDecision.NeverBackedUp), notifier.shown)
        assertEquals(clock.now, settings.lastReminded)

        assertFalse(run())
        assertEquals(1, notifier.shown.size)
    }

    @Test
    fun `a reminder that could not be posted is not counted as reminded`() {
        val settings = InMemoryStorageSettings().apply { started = start }
        val notifier = RecordingReminderNotifier().apply { posts = false }

        assertFalse(RunBackupReminderUseCase(settings, FixedClock(start + 40 * day), notifier)())
        assertEquals(null, settings.lastReminded)
    }

    @Test
    fun `the check posts nothing with the reminder off`() {
        val settings = InMemoryStorageSettings().apply {
            started = start
            reminderInterval = BackupReminderInterval.OFF
        }
        val notifier = RecordingReminderNotifier()

        assertFalse(RunBackupReminderUseCase(settings, FixedClock(start + 400 * day), notifier)())
        assertTrue(notifier.shown.isEmpty())
    }

    @Test
    fun `the default is monthly, and the count starts once`() = runTest {
        val settings = InMemoryStorageSettings()
        val clock = FixedClock(5_000)
        val scheduler = CountingScheduler()
        assertEquals(BackupReminderInterval.MONTHLY, GetBackupReminderIntervalUseCase(settings)())

        StartStorageWorkUseCase(settings, settings, clock, scheduler, FakeSessionOpening(), AutoDeleteJob({ false }) { error("never built") })()
        clock.now = 9_000
        StartStorageWorkUseCase(settings, settings, clock, scheduler, FakeSessionOpening(), AutoDeleteJob({ false }) { error("never built") })()
        StartBackupReminderUseCase(settings, clock)()

        assertEquals(5_000L, settings.started)
        assertEquals(2, scheduler.refreshes)
    }

    @Test
    fun `choosing an interval saves it and reschedules`() {
        val settings = InMemoryStorageSettings()
        val scheduler = CountingScheduler()

        SetBackupReminderIntervalUseCase(settings, FixedClock(7), scheduler)(BackupReminderInterval.WEEKLY)

        assertEquals(BackupReminderInterval.WEEKLY, settings.reminderInterval)
        assertEquals(1, scheduler.refreshes)
    }

    @Test
    fun `last_backup_at is set when the backup succeeds`() = runTest {
        val settings = InMemoryStorageSettings()
        val archive = com.nyx.nyxchat.ui.backup.TestBackupArchive()
        val create = CreateBackupUseCase(archive, settings, FixedClock(123_456))

        val result = create(ByteArrayOutputStream(), "correct horse battery".toCharArray(), includeMedia = true)

        assertTrue(result is BackupResult.Success)
        assertEquals(123_456L, settings.lastBackup)
    }

    @Test
    fun `a chat that moved after the backup brings the reminder a day after the last move, once per backup`() = runTest {
        val backup = start + 10 * day
        val settings = InMemoryStorageSettings().apply { started = start }
        val clock = FixedClock(start + 5 * day)
        val notifier = RecordingReminderNotifier()
        val run = RunBackupReminderUseCase(settings, clock, notifier)
        val outdated = MarkBackupOutdatedUseCase(settings, clock)

        outdated.mark()
        assertNull("there is no backup to redo", settings.outdated)

        settings.lastBackup = backup
        clock.now = backup + day
        outdated.mark()
        clock.now = backup + 2 * day - 1
        outdated.mark()
        clock.now = backup + 3 * day - 2
        assertFalse(run())
        clock.now = backup + 3 * day
        assertTrue(run())
        outdated.mark()
        clock.now += 5 * day
        assertFalse(run())
        assertEquals(listOf<ReminderDecision>(ReminderDecision.DaysSinceBackup(3)), notifier.shown)

        settings.reminderInterval = BackupReminderInterval.OFF
        settings.lastReminded = null
        assertFalse(run())
    }

    @Test
    fun `a new backup settles the moves before it, and not one made while it was written`() = runTest {
        val settings = InMemoryStorageSettings().apply { outdated = 99L }
        val clock = FixedClock(100L)
        val create = CreateBackupUseCase(com.nyx.nyxchat.ui.backup.TestBackupArchive(), settings, clock)

        create(ByteArrayOutputStream(), "correct horse battery".toCharArray(), includeMedia = true)
        assertNull(settings.outdated)

        settings.outdated = 100L
        create(ByteArrayOutputStream(), "correct horse battery".toCharArray(), includeMedia = true)
        assertEquals(100L, settings.outdated)
    }

    @Test
    fun `last_backup_at is left alone when the backup fails`() = runTest {
        val settings = InMemoryStorageSettings()
        val archive = com.nyx.nyxchat.ui.backup.TestBackupArchive(result = BackupResult.Failed(BackupFailure.Io()))
        val create = CreateBackupUseCase(archive, settings, FixedClock(123_456))

        val result = create(ByteArrayOutputStream(), "correct horse battery".toCharArray(), includeMedia = true)

        assertTrue(result is BackupResult.Failed)
        assertNull(settings.lastBackup)
    }
}
