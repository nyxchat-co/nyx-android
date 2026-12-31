package com.nyx.nyxchat.ui.transfer

import androidx.lifecycle.viewModelScope
import com.nyx.nyxchat.domain.auth.AuthenticationStateManager
import com.nyx.nyxchat.domain.backup.BackupWorkHold
import com.nyx.nyxchat.domain.backup.RestoreFlowStore
import com.nyx.nyxchat.domain.backup.RestoreMode
import com.nyx.nyxchat.domain.devices.HistoryState
import com.nyx.nyxchat.domain.devices.JoinAccountUseCase
import com.nyx.nyxchat.domain.devices.JoinProblem
import com.nyx.nyxchat.domain.devices.JoinProgress
import com.nyx.nyxchat.domain.devices.JoinStep
import com.nyx.nyxchat.domain.devices.LinkCodec
import com.nyx.nyxchat.domain.devices.MemoryJoinMarker
import com.nyx.nyxchat.domain.devices.OwedHistory
import com.nyx.nyxchat.domain.qr.RenderQrCodeUseCase
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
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
import org.mockito.kotlin.clearInvocations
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

    private var elapsed = 0L
    private val progress = JoinProgress(BackupWorkHold(), { elapsed }, MemoryJoinMarker(), CoroutineScope(Dispatchers.Unconfined))

    private val viewModels = mutableListOf<LinkJoinViewModel>()

    private fun viewModel() = LinkJoinViewModel(join, progress, mock<RenderQrCodeUseCase>(), flow, authState, owed, dispatcher).also { viewModels += it }

    /** Closes the view models with the test: one with a code on show asks for its age for ever. */
    private fun test(body: suspend TestScope.() -> Unit) = runTest(dispatcher) {
        try {
            body()
        } finally {
            viewModels.forEach { it.viewModelScope.cancel() }
        }
    }

    @Test
    fun `the session opens before the first code and only once across a retry`() = test {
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
    fun `Cancel closes the session`() = test {
        val viewModel = viewModel()
        advanceUntilIdle()

        viewModel.onCancelClicked()
        advanceUntilIdle()

        verify(join).cancel()
        verify(authState).onSetupAbandoned()
    }

    @Test
    fun `Cancel ends the session even when the join cannot be cancelled, and a second tap does nothing`() = test {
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
    fun `a change of the level keeps the session and the link mode, and the next code does not open the session again`() = test {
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
    fun `the app opens once the messages of the account are here`() = test {
        val viewModel = viewModel()
        viewModel.onShown(true)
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
    fun `a new screen over a join that is complete waits for the messages and makes no code`() = test {
        progress.set(JoinStep.DONE)
        history.value = HistoryState.RECEIVING

        val viewModel = viewModel()
        advanceUntilIdle()

        verify(join, never()).showCode()
        assertFalse(viewModel.uiState.value.codeFailed)
    }

    @Test
    fun `the person can go on without the messages, on their way or not, and Cancel no longer undoes the join`() = test {
        val viewModel = viewModel()
        progress.set(JoinStep.DONE)
        for (state in listOf(HistoryState.WAITING, HistoryState.UNREACHABLE, HistoryState.BLOCKED, HistoryState.RECEIVING)) {
            history.value = state
            advanceUntilIdle()
            assertTrue("$state", viewModel.uiState.value.canGoOn)
        }

        viewModel.onCancelClicked()
        advanceUntilIdle()
        verify(join, never()).cancel()

        viewModel.onLaterClicked()
        assertEquals(LinkJoinEvent.GoHome, viewModel.events.first())
        verify(owed, atLeastOnce()).awaited = false
    }

    @Test
    fun `the messages are waited for only while the screen is in front`() = test {
        val viewModel = viewModel()
        progress.set(JoinStep.DONE)
        advanceUntilIdle()
        verify(owed, never()).awaited = true

        viewModel.onShown(true)
        advanceUntilIdle()
        verify(owed).awaited = true

        clearInvocations(owed)
        viewModel.onShown(false)
        advanceUntilIdle()
        verify(owed).awaited = false
    }

    @Test
    fun `a code after Cancel opens the session again`() = test {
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
    fun `a code is made anew once it is old, sleep included, and one that was scanned is not`() = test {
        whenever(join.showCode()).thenReturn("code")
        whenever(join.codeAgeMs()).thenReturn(0L)
        viewModel()
        progress.set(JoinStep.SHOWING_CODE)
        advanceTimeBy(60_001)
        verify(join, times(1)).showCode()

        whenever(join.codeAgeMs()).thenReturn(LinkCodec.RENEW_SECONDS * 1000)
        advanceTimeBy(5_000)
        verify(join, times(2)).showCode()

        progress.set(JoinStep.PAIRED)
        advanceTimeBy(LinkCodec.RENEW_SECONDS * 1000 + 1)
        verify(join, times(2)).showCode()
    }

    @Test
    fun `a join that failed shows a new code by itself and says that nothing was kept, until the next one is under way`() = test {
        whenever(join.showCode()).thenAnswer {
            progress.set(JoinStep.SHOWING_CODE)
            "code"
        }
        val viewModel = viewModel()
        advanceTimeBy(1)
        assertFalse(viewModel.uiState.value.startedOver)

        progress.set(JoinStep.PAIRED)
        runCurrent()
        progress.set(JoinStep.FAILED)
        runCurrent()

        verify(join, times(2)).showCode()
        assertEquals(JoinStep.SHOWING_CODE, viewModel.uiState.value.step)
        assertTrue(viewModel.uiState.value.startedOver)

        progress.set(JoinStep.PAIRED)
        runCurrent()
        assertFalse(viewModel.uiState.value.startedOver)
    }

    @Test
    fun `a join the person has to put something right for shows that, and a new code only when asked`() = test {
        whenever(join.showCode()).thenAnswer {
            progress.set(JoinStep.SHOWING_CODE)
            "code"
        }
        val viewModel = viewModel()
        advanceTimeBy(1)
        progress.set(JoinStep.IMPORTING)

        progress.fail(JoinProblem.OUTDATED)
        advanceTimeBy(1)

        verify(join, times(1)).showCode()
        assertEquals(JoinProblem.OUTDATED, viewModel.uiState.value.problem)

        viewModel.showCode()
        advanceTimeBy(1)
        assertNull(viewModel.uiState.value.problem)
    }

    @Test
    fun `a join that is being undone is no failed code, and Cancel leaves it alone`() = test {
        whenever(join.showCode()).thenAnswer {
            progress.set(JoinStep.STARTING_OVER)
            null
        }
        val viewModel = viewModel()
        advanceTimeBy(1)

        viewModel.onCancelClicked()
        advanceTimeBy(1)

        assertFalse(viewModel.uiState.value.codeFailed)
        assertEquals(JoinStep.STARTING_OVER, viewModel.uiState.value.step)
        verify(join, never()).cancel()
        verify(authState, never()).onSetupAbandoned()
    }

    @Test
    fun `a Cancel that meets the account already filed leaves the session to the undo`() = test {
        progress.set(JoinStep.RECEIVING)
        whenever(join.cancel()).thenAnswer { progress.set(JoinStep.STARTING_OVER) }
        val viewModel = viewModel()

        viewModel.onCancelClicked()
        advanceTimeBy(1)

        verify(authState, never()).onSetupAbandoned()
        assertEquals(JoinStep.STARTING_OVER, viewModel.uiState.value.step)
    }

    @Test
    fun `a screen that comes back to a join on its way in makes no new code`() = test {
        progress.set(JoinStep.RECEIVING)

        viewModel()
        advanceTimeBy(1)

        verify(join, never()).showCode()
    }
}
