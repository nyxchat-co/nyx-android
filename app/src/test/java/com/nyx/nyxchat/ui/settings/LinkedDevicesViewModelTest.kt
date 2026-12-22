package com.nyx.nyxchat.ui.settings

import com.nyx.nyxchat.domain.devices.LinkDeviceUseCase
import com.nyx.nyxchat.domain.devices.LinkStage
import com.nyx.nyxchat.domain.devices.LinkedDevices
import com.nyx.nyxchat.domain.devices.UnlinkDeviceUseCase
import com.nyx.nyxchat.ui.security.PinStepUpTestKit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyBlocking

@OptIn(ExperimentalCoroutinesApi::class)
class LinkedDevicesViewModelTest {
    private val dispatcher = StandardTestDispatcher()
    private val stage = MutableStateFlow(LinkStage.IDLE)
    private val devices: LinkedDevices = mock {
        on { observe() } doReturn flowOf(emptyList())
        onBlocking { isMain() } doReturn true
    }
    private val link: LinkDeviceUseCase = mock { on { stage } doReturn stage }

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun viewModel() = LinkedDevicesViewModel(devices, link, mock<UnlinkDeviceUseCase>(), PinStepUpTestKit().pinStepUp)

    @Test
    fun `the link is in progress exactly while it runs, and a failure shows once and clears the spinner`() = runTest(dispatcher) {
        val viewModel = viewModel()
        advanceUntilIdle()
        assertFalse(viewModel.uiState.value.linking)

        for (running in listOf(LinkStage.WAITING, LinkStage.PREPARING, LinkStage.SENDING, LinkStage.SETTLING)) {
            stage.value = running
            advanceUntilIdle()
            assertTrue(running.name, viewModel.uiState.value.linking)
        }

        stage.value = LinkStage.FAILED
        advanceUntilIdle()

        assertFalse(viewModel.uiState.value.linking)
        assertEquals(LinkedDevicesNotice.FAILED, viewModel.uiState.value.notice)
        verify(link).failureShown()
    }

    @Test
    fun `Cancel ends the link and clears the screen`() = runTest(dispatcher) {
        val viewModel = viewModel()
        stage.value = LinkStage.SENDING
        advanceUntilIdle()

        viewModel.onLinkCancelled()
        advanceUntilIdle()

        verifyBlocking(link) { cancel() }
        assertFalse(viewModel.uiState.value.busy)
        assertNull(viewModel.uiState.value.notice)
    }
}
