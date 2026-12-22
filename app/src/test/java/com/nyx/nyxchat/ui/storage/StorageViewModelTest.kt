package com.nyx.nyxchat.ui.storage

import com.nyx.nyxchat.domain.storage.AutoDeleteResult
import com.nyx.nyxchat.domain.storage.ChatStorageUsage
import com.nyx.nyxchat.domain.storage.ClearChatResult
import com.nyx.nyxchat.domain.storage.CountingScheduler
import com.nyx.nyxchat.domain.storage.FixedClock
import com.nyx.nyxchat.domain.storage.InMemoryStorageSettings
import com.nyx.nyxchat.domain.storage.MediaAge
import com.nyx.nyxchat.domain.storage.MediaRemoval
import com.nyx.nyxchat.domain.storage.StorageRepository
import com.nyx.nyxchat.domain.storage.StorageTotals
import com.nyx.nyxchat.domain.storage.usecase.DeleteOldMediaUseCase
import com.nyx.nyxchat.domain.storage.usecase.GetAutoDeletePeriodUseCase
import com.nyx.nyxchat.domain.storage.usecase.GetStorageUsageUseCase
import com.nyx.nyxchat.domain.storage.usecase.RunAutoDeleteUseCase
import com.nyx.nyxchat.domain.storage.usecase.SetAutoDeletePeriodUseCase
import com.nyx.nyxchat.util.MainDispatcherRule
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class StorageViewModelTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val settings = InMemoryStorageSettings()
    private val clock = FixedClock(0)
    private val release = CompletableDeferred<Unit>()
    private var removals = 0

    private val repository = object : StorageRepository {
        override suspend fun totals() = StorageTotals(0, 0, 0)

        override suspend fun chatUsages() = emptyList<ChatStorageUsage>()

        override suspend fun chatUsage(conversationId: String): ChatStorageUsage? = null

        override suspend fun removeMedia(olderThan: Long, conversationId: String?): MediaRemoval {
            removals++
            release.await()
            return MediaRemoval(0, 0)
        }

        override suspend fun clearChat(conversationId: String) = ClearChatResult(0, 0)

        override suspend fun autoDelete(olderThan: Long) = AutoDeleteResult(MediaRemoval(0, 0), 0)
    }

    @Test
    fun `a media deletion confirmed while another still runs is not started`() = runTest {
        val viewModel = StorageViewModel(
            GetStorageUsageUseCase(repository),
            DeleteOldMediaUseCase(repository, clock),
            GetAutoDeletePeriodUseCase(settings),
            SetAutoDeletePeriodUseCase(settings, CountingScheduler()),
            RunAutoDeleteUseCase(settings, repository, clock),
        )
        viewModel.onDeleteMediaAgeChosen(MediaAge.DAYS_30)
        viewModel.onDeleteMediaConfirmed()
        advanceUntilIdle()

        viewModel.onDeleteMediaAgeChosen(MediaAge.ALL)
        viewModel.onDeleteMediaConfirmed()
        advanceUntilIdle()
        release.complete(Unit)
        advanceUntilIdle()

        assertEquals(1, removals)
    }
}
