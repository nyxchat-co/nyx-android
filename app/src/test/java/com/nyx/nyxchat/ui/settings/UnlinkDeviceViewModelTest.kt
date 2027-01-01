package com.nyx.nyxchat.ui.settings

import androidx.lifecycle.viewModelScope
import com.nyx.nyxchat.domain.devices.DeviceLeaver
import com.nyx.nyxchat.domain.tor.model.PrivacyLevel
import com.nyx.nyxchat.ui.security.PinStepUpTestKit
import com.nyx.nyxchat.ui.security.typePin
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock

@OptIn(ExperimentalCoroutinesApi::class)
class UnlinkDeviceViewModelTest {
    private val dispatcher = StandardTestDispatcher()
    private var left = 0
    private var told = 0

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun TestScope.viewModel() = UnlinkDeviceViewModel(
        dagger.Lazy { DeviceLeaver { _ -> left++ } },
        {
            delay(1_000)
            told++
        },
        PinStepUpTestKit().pinStepUp,
        this,
        mock(),
        mock { on { invoke() } doReturn MutableStateFlow(PrivacyLevel.MAXIMUM) },
    )

    @Test
    fun `the device leaves only after the PIN and the answer to the question`() = runTest(dispatcher) {
        val viewModel = viewModel()

        viewModel.onUnlinkClicked()
        assertEquals(LeaveStep.IDLE, viewModel.leaving.value)
        viewModel.stepUp.typePin()
        advanceUntilIdle()
        assertEquals(LeaveStep.CONFIRMING, viewModel.leaving.value)
        assertEquals(0, left)

        viewModel.onUnlinkDismissed()
        viewModel.onUnlinkConfirmed()
        advanceUntilIdle()
        assertEquals(0, left)

        viewModel.onUnlinkClicked()
        viewModel.stepUp.typePin()
        advanceUntilIdle()
        viewModel.onUnlinkConfirmed()
        advanceUntilIdle()

        assertEquals(1, left)
        assertEquals(1, told)
        assertEquals(LeaveStep.LEAVING, viewModel.leaving.value)
    }

    @Test
    fun `a screen that is left while the others are told does not stop the erase`() = runTest(dispatcher) {
        val viewModel = viewModel()
        viewModel.onUnlinkClicked()
        viewModel.stepUp.typePin()
        advanceUntilIdle()

        viewModel.onUnlinkConfirmed()
        runCurrent()
        viewModel.viewModelScope.cancel()
        advanceUntilIdle()

        assertEquals(1, left)
    }
}
