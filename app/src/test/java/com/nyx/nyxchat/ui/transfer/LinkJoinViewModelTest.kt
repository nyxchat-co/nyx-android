package com.nyx.nyxchat.ui.transfer

import com.nyx.nyxchat.domain.auth.AuthenticationStateManager
import com.nyx.nyxchat.domain.backup.BackupWorkHold
import com.nyx.nyxchat.domain.backup.RestoreFlowStore
import com.nyx.nyxchat.domain.backup.RestoreMode
import com.nyx.nyxchat.domain.devices.HistoryState
import com.nyx.nyxchat.domain.devices.JoinAccountUseCase
import com.nyx.nyxchat.domain.devices.JoinProgress
import com.nyx.nyxchat.domain.devices.JoinStep
import com.nyx.nyxchat.domain.devices.LinkCodec
import com.nyx.nyxchat.domain.devices.OwedHistory
import com.nyx.nyxchat.domain.qr.RenderQrCodeUseCase
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.mockito.kotlin.atLeastOnce
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.inOrder
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

@OptIn(ExperimentalCoroutinesApi::class)
class LinkJoinViewModelTest {
    private val dispatcher = StandardTestDispatcher()
    private val join: JoinAccountUseCase = mock()
    private val sessionOpen = MutableStateFlow(false)
    private val authState: AuthenticationStateManager = mock { on { isAuthenticated } doReturn sessionOpen }
    private val flow = RestoreFlowStore()
    private val history = MutableStateFlow<HistoryState?>(null)
    private val owed: OwedHistory = mock { on { state } doReturn history }

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private val progress = JoinProgress(BackupWorkHold(), CoroutineScope(Dispatchers.Unconfined))

    private fun viewModel() = LinkJoinViewModel(join, progress, mock<RenderQrCodeUseCase>(), flow, authState, owed, dispatcher)

    @Test
    fun `the session opens before the first code and only once across a retry`() = runTest(dispatcher) {
        val viewModel = viewModel()
        advanceUntilIdle()
        viewModel.showCode()
        advanceUntilIdle()

        inOrder(authState, join) {
            verify(authState).onSetupCompleted()
            verify(join, times(2)).showCode()
        }
        verify(authState, times(1)).onSetupCompleted()
    }

    @Test
    fun `Cancel closes the session`() = runTest(dispatcher) {
        val viewModel = viewModel()
        advanceUntilIdle()

        viewModel.onCancelClicked()
        advanceUntilIdle()

        verify(join).cancel()
        verify(authState).onSetupAbandoned()
    }

    @Test
    fun `Cancel ends the session even when the join cannot be cancelled, and a second tap does nothing`() = runTest(dispatcher) {
        whenever(join.showCode()).thenReturn(null)
        whenever(join.cancel()).thenThrow(IllegalStateException("closed"))
        val viewModel = viewModel()
        advanceUntilIdle()

        viewModel.onCancelClicked()
        viewModel.onCancelClicked()
        advanceUntilIdle()

        verify(authState, times(1)).onSetupAbandoned()
    }

    @Test
    fun `a change of the level keeps the session and the link mode, and the next code does not open the session again`() = runTest(dispatcher) {
        flow.choose(RestoreMode.LinkDevice)
        val viewModel = viewModel()
        advanceUntilIdle()
        sessionOpen.value = true

        viewModel.onChangeLevelClicked()
        advanceUntilIdle()

        assertEquals(LinkJoinEvent.GoPrivacyLevel, viewModel.events.first())
        verify(join).cancel()
        verify(authState, never()).onSetupAbandoned()
        assertEquals(RestoreMode.LinkDevice, flow.mode.value)

        viewModel()
        advanceUntilIdle()
        verify(authState, times(1)).onSetupCompleted()
    }

    @Test
    fun `the app opens once the messages of the account are here`() = runTest(dispatcher) {
        val viewModel = viewModel()
        progress.set(JoinStep.DONE)
        history.value = HistoryState.TRYING
        advanceUntilIdle()
        assertFalse(viewModel.uiState.value.canGoOn)
        history.value = HistoryState.RECEIVING
        advanceUntilIdle()
        verify(owed, atLeastOnce()).awaited = true
        assertEquals(HistoryState.RECEIVING, viewModel.uiState.value.history)
        assertNull(withTimeoutOrNull(1) { viewModel.events.first() })

        history.value = HistoryState.SETTLED

        assertEquals(LinkJoinEvent.GoHome, viewModel.events.first())
    }

    @Test
    fun `the person can go on without the messages, on their way or not, and Cancel no longer undoes the join`() = runTest(dispatcher) {
        val viewModel = viewModel()
        progress.set(JoinStep.DONE)
        for (state in listOf(HistoryState.WAITING, HistoryState.RECEIVING)) {
            history.value = state
            advanceUntilIdle()
            assertTrue("$state", viewModel.uiState.value.canGoOn)
        }

        viewModel.onCancelClicked()
        advanceUntilIdle()
        verify(join, never()).cancel()

        viewModel.onLaterClicked()
        assertEquals(LinkJoinEvent.GoHome, viewModel.events.first())
        verify(owed).awaited = false
    }

    @Test
    fun `a code after Cancel opens the session again`() = runTest(dispatcher) {
        whenever(join.showCode()).thenReturn(null)
        val viewModel = viewModel()
        advanceUntilIdle()
        viewModel.onCancelClicked()
        advanceUntilIdle()

        viewModel.showCode()
        advanceUntilIdle()

        verify(authState, times(2)).onSetupCompleted()
    }

    @Test
    fun `a code still on show is made anew before it lapses, and one that was scanned is not`() = runTest(dispatcher) {
        whenever(join.showCode()).thenReturn("code")
        val viewModel = viewModel()
        progress.set(JoinStep.SHOWING_CODE)
        runCurrent()
        verify(join, times(1)).showCode()

        advanceTimeBy(LinkCodec.RENEW_SECONDS * 1000 + 1)
        runCurrent()
        verify(join, times(2)).showCode()

        progress.set(JoinStep.PAIRED)
        advanceTimeBy(LinkCodec.RENEW_SECONDS * 1000 + 1)
        runCurrent()
        verify(join, times(2)).showCode()
    }
}
