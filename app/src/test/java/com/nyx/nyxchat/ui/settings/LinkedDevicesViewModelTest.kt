package com.nyx.nyxchat.ui.settings

import com.nyx.nyxchat.domain.devices.AccountDevice
import com.nyx.nyxchat.domain.devices.DeclareLostUseCase
import com.nyx.nyxchat.domain.devices.LinkDeviceUseCase
import com.nyx.nyxchat.domain.devices.LinkStage
import com.nyx.nyxchat.domain.devices.LinkedDevices
import com.nyx.nyxchat.domain.devices.OwnDevice
import com.nyx.nyxchat.domain.devices.RelinkAtMaximum
import com.nyx.nyxchat.domain.devices.RelinkNeed
import com.nyx.nyxchat.domain.devices.RemovalState
import com.nyx.nyxchat.domain.devices.UnlinkDeviceUseCase
import com.nyx.nyxchat.domain.tor.model.PrivacyLevel
import com.nyx.nyxchat.domain.tor.usecase.ObservePrivacyLevelUseCase
import com.nyx.nyxchat.ui.security.PinStepUpTestKit
import com.nyx.nyxchat.ui.security.typePin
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
import org.mockito.kotlin.never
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
    private val untold = MutableStateFlow(0)
    private val held = MutableStateFlow(false)
    private val removals: RemovalState = mock {
        on { observeUncuttable() } doReturn flowOf(setOf("d1"))
        on { observeUntold() } doReturn untold
        on { observeHeld() } doReturn held
        on { observeWaiting() } doReturn flowOf(false)
    }

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun viewModel(unlink: UnlinkDeviceUseCase = mock(), declareLost: DeclareLostUseCase = mock()) = LinkedDevicesViewModel(devices, link, unlink, declareLost, PinStepUpTestKit().pinStepUp, relink, level, removals)

    @Test
    fun `Remove and lost or stolen each remove the device, and only the second as lost`() = runTest(dispatcher) {
        val unlink: UnlinkDeviceUseCase = mock()
        val viewModel = viewModel(unlink)
        advanceUntilIdle()
        val choices = listOf<Pair<() -> Unit, Boolean>>(viewModel::onRemoveConfirmed to false, viewModel::onLostOrStolen to true)
        for ((choose, lost) in choices) {
            viewModel.onRemoveClicked(LinkedDeviceRow("d1", "Laptop", "desktop", pending = false))
            choose()
            advanceUntilIdle()
            viewModel.stepUp.typePin()
            advanceUntilIdle()
            verifyBlocking(unlink) { invoke("d1", lost) }
        }
    }

    @Test
    fun `a removed device can be said lost while that would send something, once the PIN is entered`() = runTest(dispatcher) {
        val declareLost: DeclareLostUseCase = mock()
        val viewModel = viewModel(declareLost = declareLost)
        advanceUntilIdle()
        viewModel.onRemovedClicked()
        assertFalse(viewModel.uiState.value.declaring)

        held.value = true
        advanceUntilIdle()
        viewModel.onRemovedClicked()
        assertTrue(viewModel.uiState.value.declaring)
        viewModel.onRemovedLost()
        advanceUntilIdle()
        verifyBlocking(declareLost, never()) { invoke() }

        viewModel.stepUp.typePin()
        advanceUntilIdle()
        verifyBlocking(declareLost) { invoke() }
        assertFalse(viewModel.uiState.value.declaring)
    }

    @Test
    fun `a device with no closing says so on its row, and contacts not told are counted until none is left`() = runTest(dispatcher) {
        whenever(devices.observe()).thenReturn(flowOf(listOf(AccountDevice("d1", "Laptop", "desktop", main = false), AccountDevice("d2", "Mac", "macos", main = false))))

        val viewModel = viewModel()
        untold.value = 3
        advanceUntilIdle()

        assertEquals(listOf("d1" to true, "d2" to false), viewModel.uiState.value.devices.map { it.id to it.cannotBeCut })
        assertEquals(3, viewModel.uiState.value.untold)
        assertTrue(viewModel.uiState.value.maximum)
        untold.value = 0
        advanceUntilIdle()
        assertEquals(0, viewModel.uiState.value.untold)
    }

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
