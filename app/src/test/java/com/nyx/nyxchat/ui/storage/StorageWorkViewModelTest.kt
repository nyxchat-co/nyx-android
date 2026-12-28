package com.nyx.nyxchat.ui.storage

import androidx.lifecycle.viewModelScope
import com.nyx.nyxchat.domain.backup.StartStorageWorkUseCase
import com.nyx.nyxchat.domain.message.usecase.RunMessageExpiryUseCase
import com.nyx.nyxchat.domain.storage.AutoDeleteJob
import com.nyx.nyxchat.domain.storage.AutoDeletePeriod
import com.nyx.nyxchat.domain.storage.AutoDeleteResult
import com.nyx.nyxchat.domain.storage.ChatStorageUsage
import com.nyx.nyxchat.domain.storage.ClearChatResult
import com.nyx.nyxchat.domain.storage.CountingScheduler
import com.nyx.nyxchat.domain.storage.FakeSessionOpening
import com.nyx.nyxchat.domain.storage.FixedClock
import com.nyx.nyxchat.domain.storage.InMemoryStorageSettings
import com.nyx.nyxchat.domain.storage.MediaRemoval
import com.nyx.nyxchat.domain.storage.StorageRepository
import com.nyx.nyxchat.domain.storage.StorageTotals
import com.nyx.nyxchat.domain.storage.usecase.RunAutoDeleteUseCase
import com.nyx.nyxchat.util.MainDispatcherRule
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.mockito.kotlin.mock
import java.util.concurrent.TimeUnit

/**
 * The signed-in shell's start of the storage work: the pass that is due waits for the session to
 * open (Navia is still opening just after the PIN), and no wait happens when no pass is due.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class StorageWorkViewModelTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val now = TimeUnit.DAYS.toMillis(500)
    private val clock = FixedClock(now)
    private val settings = InMemoryStorageSettings()
    private val scheduler = CountingScheduler()
    private val repository = RecordingRepository()

    private class RecordingRepository : StorageRepository {
        val cutoffs = mutableListOf<Long>()

        override suspend fun totals() = StorageTotals(0, 0, 0)

        override suspend fun chatUsages() = emptyList<ChatStorageUsage>()

        override suspend fun chatUsage(conversationId: String): ChatStorageUsage? = null

        override suspend fun removeMedia(olderThan: Long, conversationId: String?) = MediaRemoval(0, 0)

        override suspend fun clearChat(conversationId: String) = ClearChatResult(0, 0)

        override suspend fun autoDelete(olderThan: Long): AutoDeleteResult {
            cutoffs += olderThan
            return AutoDeleteResult(MediaRemoval(0, 0), 0)
        }
    }

    private fun viewModel(opening: FakeSessionOpening, dispatcher: TestDispatcher) = StorageWorkViewModel(
        StartStorageWorkUseCase(
            settings,
            settings,
            clock,
            scheduler,
            opening,
            AutoDeleteJob({ true }) { RunAutoDeleteUseCase(settings, repository, clock) },
        ),
        // A locked session: the message lifetimes end at once and reach no repository
        RunMessageExpiryUseCase({ }, { false }, dagger.Lazy { error("The lifetimes are not reached while the session is locked") }, clock, dagger.Lazy { error("The held frames are not reached while the session is locked") }, dagger.Lazy { error("The group calls are not reached while the session is locked") }, mock()),
        dispatcher,
    )

    @Test
    fun `the pass that is due runs once the session opens, once`() = runTest {
        settings.autoDelete = AutoDeletePeriod.DAYS_30
        val opening = FakeSessionOpening(open = false)
        val dispatcher = StandardTestDispatcher(testScheduler)

        viewModel(opening, dispatcher)
        advanceUntilIdle()

        // The shell started while Navia was still opening: the schedule is made, the pass waits
        assertEquals(1, opening.waits)
        assertEquals(1, scheduler.refreshes)
        assertEquals(emptyList<Long>(), repository.cutoffs)

        opening.open()
        advanceUntilIdle()

        assertEquals(listOf(now - TimeUnit.DAYS.toMillis(30)), repository.cutoffs)
        assertEquals(now, settings.lastAutoDelete)
        assertEquals(1, opening.waits)
    }

    @Test
    fun `nothing waits when no pass is due`() = runTest {
        val opening = FakeSessionOpening(open = false)
        val dispatcher = StandardTestDispatcher(testScheduler)

        // Off
        viewModel(opening, dispatcher)
        advanceUntilIdle()
        // On, and run less than a day ago
        settings.autoDelete = AutoDeletePeriod.DAYS_30
        settings.lastAutoDelete = now - TimeUnit.HOURS.toMillis(23)
        viewModel(opening, dispatcher)
        advanceUntilIdle()

        assertEquals(0, opening.waits)
        assertEquals(2, scheduler.refreshes)
        assertEquals(emptyList<Long>(), repository.cutoffs)
    }

    @Test
    fun `a scope cancelled while it waits, by a lock or a logout, runs no pass`() = runTest {
        settings.autoDelete = AutoDeletePeriod.DAYS_30
        val opening = FakeSessionOpening(open = false)
        val dispatcher = StandardTestDispatcher(testScheduler)
        val viewModel = viewModel(opening, dispatcher)
        advanceUntilIdle()
        assertEquals(1, opening.waits)

        viewModel.viewModelScope.cancel()
        advanceUntilIdle()
        opening.open()
        advanceUntilIdle()

        assertEquals(emptyList<Long>(), repository.cutoffs)
        assertNull(settings.lastAutoDelete)
    }
}
