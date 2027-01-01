package com.nyx.nyxchat.ui.settings

import com.nyx.nyxchat.domain.devices.AccountDevice
import com.nyx.nyxchat.domain.devices.LinkDeviceUseCase
import com.nyx.nyxchat.domain.devices.LinkStage
import com.nyx.nyxchat.domain.devices.LinkedDevices
import com.nyx.nyxchat.domain.devices.OwnDevice
import com.nyx.nyxchat.domain.devices.RelinkAtMaximum
import com.nyx.nyxchat.domain.devices.RelinkNeed
import com.nyx.nyxchat.domain.devices.UnlinkDeviceUseCase
import com.nyx.nyxchat.domain.tor.model.PrivacyLevel
import com.nyx.nyxchat.domain.tor.usecase.ObservePrivacyLevelUseCase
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
import org.mockito.kotlin.whenever

@OptIn(ExperimentalCoroutinesApi::class)
class LinkedDevicesViewModelTest {
    private val dispatcher = StandardTestDispatcher()
    private val stage = MutableStateFlow(LinkStage.IDLE)
    private val devices: LinkedDevices = mock {
        on { observe() } doReturn flowOf(emptyList())
        onBlocking { isMain() } doReturn true
    }
    private val link: LinkDeviceUseCase = mock { on { stage } doReturn stage }
    private val relink: RelinkAtMaximum = mock { onBlocking { atMaximum() } doReturn RelinkNeed() }
    private val level: ObservePrivacyLevelUseCase = mock { on { invoke() } doReturn MutableStateFlow(PrivacyLevel.MAXIMUM) }

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun viewModel() = LinkedDevicesViewModel(devices, link, mock<UnlinkDeviceUseCase>(), PinStepUpTestKit().pinStepUp, relink, level)

    @Test
    fun `a device linked below Maximum says so on its row`() = runTest(dispatcher) {
        whenever(devices.observe()).thenReturn(flowOf(listOf(AccountDevice("d1", "Tablet", "android", main = false), AccountDevice("d2", "Mac", "computer", main = false))))
        whenever(relink.atMaximum()).thenReturn(RelinkNeed(listOf(OwnDevice("d1", "Tablet", "android", false, "did:peer:l1", "did:peer:l2"))))

        val viewModel = viewModel()
        advanceUntilIdle()

        assertEquals(listOf("d1" to true, "d2" to false), viewModel.uiState.value.devices.map { it.id to it.linkedBelowMaximum })
    }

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
