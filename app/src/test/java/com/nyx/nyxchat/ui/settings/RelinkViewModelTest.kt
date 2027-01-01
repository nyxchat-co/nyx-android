package com.nyx.nyxchat.ui.settings

import com.nyx.nyxchat.domain.auth.AuthenticationStateManager
import com.nyx.nyxchat.domain.call.CallController
import com.nyx.nyxchat.domain.call.model.CallPhase
import com.nyx.nyxchat.domain.call.model.CallState
import com.nyx.nyxchat.domain.devices.AccountDevice
import com.nyx.nyxchat.domain.devices.LinkedDevices
import com.nyx.nyxchat.domain.devices.OwnDevice
import com.nyx.nyxchat.domain.devices.RelinkAtMaximum
import com.nyx.nyxchat.domain.tor.model.PrivacyLevel
import com.nyx.nyxchat.domain.tor.usecase.ObservePrivacyLevelUseCase
import com.nyx.nyxchat.domain.tor.usecase.SetPrivacyLevelUseCase
import com.nyx.nyxchat.ui.security.PinStepUpTestKit
import com.nyx.nyxchat.ui.security.typePin
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyBlocking

@OptIn(ExperimentalCoroutinesApi::class)
class RelinkViewModelTest {
    private val dispatcher = StandardTestDispatcher()
    private val tablet = OwnDevice("d1", "Tablet", "android", false, "did:peer:l1", "did:peer:l2")
    private val kept = mutableSetOf<String>()
    private val locked = MutableStateFlow(false)
    private val authenticated = MutableStateFlow(true)
    private val callState = MutableStateFlow(CallState())
    private val pin = PinStepUpTestKit()

    private val relink: RelinkAtMaximum = mock {
        onBlocking { unasked() } doAnswer { listOf(tablet).filterNot { it.id in kept } }
        onBlocking { keep(any()) } doAnswer { invocation ->
            kept += invocation.getArgument<List<String>>(0)
            Unit
        }
    }
    private val devices: LinkedDevices = mock { on { observe() } doReturn flowOf(emptyList<AccountDevice>()) }
    private val level: ObservePrivacyLevelUseCase = mock { on { invoke() } doReturn MutableStateFlow(PrivacyLevel.MAXIMUM) }
    private val setLevel: SetPrivacyLevelUseCase = mock { on { switching } doReturn flowOf(false) }
    private val auth: AuthenticationStateManager = mock {
        on { isLocked } doReturn locked
        on { isAuthenticated } doReturn authenticated
    }
    private val calls: CallController = mock { on { state } doReturn callState }

    @Before
    fun setUp() = Dispatchers.setMain(dispatcher)

    @After
    fun tearDown() = Dispatchers.resetMain()

    private fun TestScope.viewModel() = RelinkViewModel(relink, devices, level, setLevel, auth, calls, pin.pinStepUp, this)

    @Test
    fun `the question waits for the app lock and for a ringing call`() = runTest(dispatcher) {
        val viewModel = viewModel()
        assertEquals(listOf(tablet), viewModel.asked.first())

        locked.value = true
        assertEquals(emptyList<OwnDevice>(), viewModel.asked.first())
        locked.value = false
        authenticated.value = false
        assertEquals(emptyList<OwnDevice>(), viewModel.asked.first())
        authenticated.value = true
        callState.value = CallState(phase = CallPhase.RINGING)
        assertEquals(emptyList<OwnDevice>(), viewModel.asked.first())
        callState.value = CallState()
        assertEquals(listOf(tablet), viewModel.asked.first())
    }

    @Test
    fun `Not now is stored, and the question is not asked again`() = runTest(dispatcher) {
        val viewModel = viewModel()

        viewModel.onKeep(listOf(tablet))
        advanceUntilIdle()

        assertEquals(emptyList<OwnDevice>(), viewModel.asked.first())
        // The next start of the app reads what was stored
        assertEquals(emptyList<OwnDevice>(), viewModel().asked.first())
        verifyBlocking(relink) { keep(listOf("d1")) }
    }

    @Test
    fun `a sheet closed without an answer is gone until the app is opened again`() = runTest(dispatcher) {
        val viewModel = viewModel()
        advanceUntilIdle()

        viewModel.onClose(listOf(tablet))
        advanceUntilIdle()
        assertEquals(emptyList<OwnDevice>(), viewModel.asked.first())
        verify(relink, never()).keep(any())

        locked.value = true
        advanceUntilIdle()
        locked.value = false
        assertEquals(listOf(tablet), viewModel.asked.first())
    }

    @Test
    fun `unlinking takes the PIN, and closing the keypad leaves the question open`() = runTest(dispatcher) {
        val viewModel = viewModel()

        viewModel.onUnlink(listOf(tablet))
        viewModel.stepUp.dismiss()
        advanceUntilIdle()
        assertEquals(listOf(tablet), viewModel.asked.first())
        verify(setLevel, never()).unlinkAtMaximum(any())
        verify(relink, never()).keep(any())

        viewModel.onUnlink(listOf(tablet))
        viewModel.stepUp.typePin()
        advanceUntilIdle()

        verifyBlocking(setLevel) { unlinkAtMaximum(listOf("d1")) }
        assertEquals(emptyList<OwnDevice>(), viewModel.asked.first())
    }
}
