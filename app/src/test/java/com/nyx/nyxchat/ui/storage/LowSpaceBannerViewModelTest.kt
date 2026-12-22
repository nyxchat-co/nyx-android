package com.nyx.nyxchat.ui.storage

import com.nyx.nyxchat.domain.storage.usecase.DismissLowSpaceBannerUseCase
import com.nyx.nyxchat.domain.storage.usecase.GetLowSpaceBannerUseCase
import com.nyx.nyxchat.domain.storage.usecase.LowSpaceBanner
import com.nyx.nyxchat.util.MainDispatcherRule
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.mockito.kotlin.doSuspendableAnswer
import org.mockito.kotlin.mock

@OptIn(ExperimentalCoroutinesApi::class)
class LowSpaceBannerViewModelTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    @Test
    fun `a banner read that finishes after the dismissal does not bring the banner back`() = runTest {
        val read = CompletableDeferred<LowSpaceBanner?>()
        val getBanner: GetLowSpaceBannerUseCase = mock {
            onBlocking { invoke() } doSuspendableAnswer { read.await() }
        }
        val viewModel = LowSpaceBannerViewModel(getBanner, mock<DismissLowSpaceBannerUseCase>(), mainDispatcherRule.testDispatcher)

        viewModel.refresh()
        mainDispatcherRule.testDispatcher.scheduler.runCurrent()
        viewModel.onDismissed()
        read.complete(LowSpaceBanner(nyxBytes = 1))
        advanceUntilIdle()
        mainDispatcherRule.testDispatcher.scheduler.advanceUntilIdle()

        assertNull(viewModel.banner.value)
    }
}
