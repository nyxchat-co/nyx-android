package com.nyx.nyxchat.domain.storage

import com.nyx.nyxchat.domain.auth.KeyGate
import com.nyx.nyxchat.domain.auth.KeyGateClosedException
import com.nyx.nyxchat.domain.auth.SessionUsableCheck
import com.nyx.nyxchat.domain.backup.StartStorageWorkUseCase
import com.nyx.nyxchat.domain.storage.usecase.RunAutoDeleteUseCase
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.util.concurrent.TimeUnit

/** The daily auto-delete, with the session gate the transfer jobs use. */
class AutoDeleteJobTest {
    private class RecordingRepository(private val fail: Boolean = false, private val failure: Exception? = null) : StorageRepository {
        val cutoffs = mutableListOf<Long>()

        override suspend fun totals() = StorageTotals(0, 0, 0)

        override suspend fun chatUsages() = emptyList<ChatStorageUsage>()

        override suspend fun chatUsage(conversationId: String): ChatStorageUsage? = null

        override suspend fun removeMedia(olderThan: Long, conversationId: String?) = MediaRemoval(0, 0)

        override suspend fun clearChat(conversationId: String) = ClearChatResult(0, 0)

        override suspend fun autoDelete(olderThan: Long): AutoDeleteResult {
            failure?.let { throw it }
            if (fail) throw IllegalStateException("database closed")
            cutoffs += olderThan
            return AutoDeleteResult(MediaRemoval(0, 0), 0)
        }
    }

    private val now = TimeUnit.DAYS.toMillis(500)
    private val settings = InMemoryStorageSettings().apply { autoDelete = AutoDeletePeriod.DAYS_90 }

    private fun job(session: SessionUsableCheck, repository: StorageRepository, onBuilt: () -> Unit = {}, settings: InMemoryStorageSettings = this.settings, clock: FixedClock = FixedClock(now)) = AutoDeleteJob(session) {
        onBuilt()
        RunAutoDeleteUseCase(settings, repository, clock)
    }

    @Test
    fun `the job skips while the app is locked and builds nothing that reaches the database`() = runTest {
        val repository = RecordingRepository()
        var built = false

        val outcome = job({ false }, repository, onBuilt = { built = true }).run()

        assertEquals(AutoDeleteOutcome.NO_SESSION, outcome)
        assertEquals(false, built)
        assertEquals(emptyList<Long>(), repository.cutoffs)
    }

    @Test
    fun `a closed key gate in the session check is no session`() = runTest {
        val repository = RecordingRepository()

        val outcome = job({ throw KeyGateClosedException(KeyGate.Site.DATABASE_PASSPHRASE) }, repository).run()

        assertEquals(AutoDeleteOutcome.NO_SESSION, outcome)
        assertEquals(emptyList<Long>(), repository.cutoffs)
    }

    @Test
    fun `a pass that meets the closed key gate part-way is retried, with nothing counted as done`() = runTest {
        val repository = RecordingRepository(failure = KeyGateClosedException(KeyGate.Site.DATABASE_PASSPHRASE))

        assertEquals(AutoDeleteOutcome.RETRY, job({ true }, repository).run())
    }

    @Test
    fun `the job deletes older than the chosen period while the session is open`() = runTest {
        val repository = RecordingRepository()

        val outcome = job({ true }, repository).run()

        assertEquals(AutoDeleteOutcome.DONE, outcome)
        assertEquals(listOf(now - TimeUnit.DAYS.toMillis(90)), repository.cutoffs)
    }

    @Test
    fun `the job does nothing when auto-delete is off`() = runTest {
        settings.autoDelete = AutoDeletePeriod.OFF
        val repository = RecordingRepository()

        assertEquals(AutoDeleteOutcome.OFF, job({ true }, repository).run())
        assertNull(repository.cutoffs.firstOrNull())
    }

    @Test
    fun `a failing pass asks WorkManager to retry and does not count as a run`() = runTest {
        assertEquals(AutoDeleteOutcome.RETRY, job({ true }, RecordingRepository(fail = true)).run())
        assertNull(settings.lastAutoDelete)
    }

    @Test
    fun `a pass that ran to the end records when`() = runTest {
        job({ true }, RecordingRepository()).run()

        assertEquals(now, settings.lastAutoDelete)
    }

    @Test
    fun `any exception from the session check, a locked database say, is no session and deletes nothing`() = runTest {
        val repository = RecordingRepository()
        var built = false

        val outcome = job({ throw IllegalStateException("key gate closed") }, repository, onBuilt = { built = true }).run()

        assertEquals(AutoDeleteOutcome.NO_SESSION, outcome)
        assertEquals(false, built)
        assertEquals(emptyList<Long>(), repository.cutoffs)
    }

    @Test
    fun `the PIN runs the pass when the last run is over a day old, and only then`() = runTest {
        val repository = RecordingRepository()
        val clock = FixedClock(now)
        val reminder = InMemoryStorageSettings().apply { autoDelete = AutoDeletePeriod.DAYS_90 }
        fun start() = StartStorageWorkUseCase(reminder, reminder, clock, CountingScheduler(), FakeSessionOpening(), job({ true }, repository, settings = reminder, clock = clock))

        start()()
        assertEquals(1, repository.cutoffs.size)
        assertEquals(now, reminder.lastAutoDelete)

        clock.now = now + TimeUnit.HOURS.toMillis(23)
        start()()
        assertEquals(1, repository.cutoffs.size)

        clock.now = now + TimeUnit.HOURS.toMillis(25)
        start()()
        assertEquals(2, repository.cutoffs.size)
    }

    @Test
    fun `the PIN does not run the pass when it is off, or when the last pass failed to finish`() = runTest {
        val repository = RecordingRepository(fail = true)
        val reminder = InMemoryStorageSettings()
        val clock = FixedClock(now)

        StartStorageWorkUseCase(reminder, reminder, clock, CountingScheduler(), FakeSessionOpening(), job({ true }, repository, settings = reminder, clock = clock))()
        assertEquals(emptyList<Long>(), repository.cutoffs)

        reminder.autoDelete = AutoDeletePeriod.DAYS_30
        StartStorageWorkUseCase(reminder, reminder, clock, CountingScheduler(), FakeSessionOpening(), job({ true }, repository, settings = reminder, clock = clock))()
        // It tried, it failed, so no run is recorded and the next PIN tries again
        assertNull(reminder.lastAutoDelete)
    }
}
