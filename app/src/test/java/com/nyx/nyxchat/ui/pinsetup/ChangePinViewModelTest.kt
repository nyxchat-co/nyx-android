package com.nyx.nyxchat.ui.pinsetup

import com.nyx.nyxchat.domain.auth.usecase.ValidatePinUseCase
import com.nyx.nyxchat.domain.security.usecase.ChangePinUseCase
import com.nyx.nyxchat.util.MainDispatcherRule
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.whenever

/**
 * Tests for the Settings change-PIN flow.
 *
 * The invariant worth guarding is that no path reaches [ChangePinUseCase] without the current
 * PIN having been verified first, and that a wrong current PIN never advances the flow.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ChangePinViewModelTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val validatePinUseCase: ValidatePinUseCase = mock()
    private val changePinUseCase: ChangePinUseCase = mock()

    private companion object {
        const val CURRENT = "111111"
        const val NEW = "222222"
    }

    private fun viewModel() = ChangePinViewModel(validatePinUseCase, changePinUseCase)

    private fun ChangePinViewModel.type(pin: String) = pin.forEach { onDigitPressed(it.toString()) }

    private suspend fun givenCurrentPinAccepted() {
        whenever(validatePinUseCase(ValidatePinUseCase.Params(CURRENT)))
            .thenReturn(ValidatePinUseCase.Result.Success)
    }

    @Test
    fun `should start by asking for the current PIN`() = runTest {
        // When
        val vm = viewModel()
        advanceUntilIdle()

        // Then
        assertEquals(ChangePinStep.VERIFY_CURRENT, vm.uiState.first().step)
        verifyNoInteractions(changePinUseCase)
    }

    @Test
    fun `the state's text carries no PIN`() = runTest {
        val vm = viewModel()
        advanceUntilIdle()

        vm.type("11111")

        assertTrue(!vm.uiState.first().toString().contains("11111"))
    }

    @Test
    fun `should advance to the new PIN once the current one is verified`() = runTest {
        // Given
        givenCurrentPinAccepted()
        val vm = viewModel()

        // When
        vm.type(CURRENT)
        advanceUntilIdle()

        // Then
        val state = vm.uiState.first()
        assertEquals(ChangePinStep.ENTER_NEW, state.step)
        assertEquals("", state.enteredPin)
    }

    @Test
    fun `should reject a wrong current PIN and stay on the first step`() = runTest {
        // Given
        whenever(validatePinUseCase(any())).thenReturn(ValidatePinUseCase.Result.InvalidPin)
        val vm = viewModel()

        // When
        vm.type("999999")
        advanceUntilIdle()

        // Then the flow does not advance and nothing is written
        val state = vm.uiState.first()
        assertEquals(ChangePinStep.VERIFY_CURRENT, state.step)
        assertEquals(ChangePinError.INCORRECT_CURRENT, state.error)
        assertEquals("", state.enteredPin)
        verifyNoInteractions(changePinUseCase)
    }

    @Test
    fun `should report the lockout when too many current-PIN attempts have failed`() = runTest {
        // Given the shared PinAttemptManager ladder has kicked in
        whenever(validatePinUseCase(any())).thenReturn(ValidatePinUseCase.Result.LockedOut(remainingSeconds = 42))
        val vm = viewModel()

        // When
        vm.type("999999")
        advanceUntilIdle()

        // Then
        val state = vm.uiState.first()
        assertEquals(ChangePinError.LOCKED_OUT, state.error)
        assertEquals(ChangePinStep.VERIFY_CURRENT, state.step)
        verifyNoInteractions(changePinUseCase)
    }

    @Test
    fun `should write the new PIN and finish when both passes match`() = runTest {
        // Given
        givenCurrentPinAccepted()
        whenever(changePinUseCase(any())).thenReturn(ChangePinUseCase.Result.Success(duressPinCleared = false))
        val vm = viewModel()

        val events = mutableListOf<ChangePinEvent>()
        val collector = launch { vm.events.toList(events) }
        advanceUntilIdle()

        // When
        vm.type(CURRENT)
        advanceUntilIdle()
        vm.type(NEW)
        advanceUntilIdle()
        vm.type(NEW)
        advanceUntilIdle()
        collector.cancel()

        // Then
        verify(changePinUseCase).invoke(ChangePinUseCase.Params(currentPin = CURRENT, newPin = NEW))
        assertEquals(listOf(ChangePinEvent.Completed(duressPinCleared = false)), events)
    }

    @Test
    fun `should carry that a duress PIN was cleared in the event that finishes the change`() = runTest {
        givenCurrentPinAccepted()
        whenever(changePinUseCase(any())).thenReturn(ChangePinUseCase.Result.Success(duressPinCleared = true))
        val vm = viewModel()
        val events = mutableListOf<ChangePinEvent>()
        val collector = launch { vm.events.toList(events) }
        advanceUntilIdle()

        vm.type(CURRENT)
        advanceUntilIdle()
        vm.type(NEW)
        advanceUntilIdle()
        vm.type(NEW)
        advanceUntilIdle()
        collector.cancel()

        assertEquals(listOf(ChangePinEvent.Completed(duressPinCleared = true)), events)
    }

    @Test
    fun `should send the user back one step when the two new PINs differ`() = runTest {
        // Given
        givenCurrentPinAccepted()
        val vm = viewModel()

        // When
        vm.type(CURRENT)
        advanceUntilIdle()
        vm.type(NEW)
        advanceUntilIdle()
        vm.type("333333")
        advanceUntilIdle()

        // Then back to ENTER_NEW, not all the way to VERIFY_CURRENT: the current PIN is still
        // verified, so re-typing it would be busywork.
        val state = vm.uiState.first()
        assertEquals(ChangePinStep.ENTER_NEW, state.step)
        assertEquals("", state.enteredPin)
        verify(changePinUseCase, never()).invoke(any())
    }

    @Test
    fun `should refuse a new PIN identical to the current one`() = runTest {
        // Given
        givenCurrentPinAccepted()
        whenever(changePinUseCase(any())).thenReturn(ChangePinUseCase.Result.SameAsCurrentPin)
        val vm = viewModel()

        // When
        vm.type(CURRENT)
        advanceUntilIdle()
        vm.type(CURRENT)
        advanceUntilIdle()
        vm.type(CURRENT)
        advanceUntilIdle()

        // Then the user is returned to the "choose a new PIN" pass, told why
        assertEquals(ChangePinStep.ENTER_NEW, vm.uiState.first().step)
        assertEquals(ChangePinError.SAME_AS_CURRENT, vm.uiState.first().error)

        // and the message goes with the next digit
        vm.onDigitPressed("1")
        assertEquals(null, vm.uiState.first().error)
    }

    @Test
    fun `should restart the whole flow when the current PIN stops matching at write time`() = runTest {
        // Given the stored PIN changed between verification and the write
        givenCurrentPinAccepted()
        whenever(changePinUseCase(any())).thenReturn(ChangePinUseCase.Result.IncorrectCurrentPin)
        val vm = viewModel()

        // When
        vm.type(CURRENT)
        advanceUntilIdle()
        vm.type(NEW)
        advanceUntilIdle()
        vm.type(NEW)
        advanceUntilIdle()

        // Then everything is thrown away and the current PIN must be proven again
        val state = vm.uiState.first()
        assertEquals(ChangePinStep.VERIFY_CURRENT, state.step)
        assertEquals(ChangePinError.INCORRECT_CURRENT, state.error)
        assertEquals("", state.enteredPin)
    }

    @Test
    fun `should trigger shake and haptic feedback on a rejected PIN`() = runTest {
        // Given
        whenever(validatePinUseCase(any())).thenReturn(ValidatePinUseCase.Result.InvalidPin)
        val vm = viewModel()

        val states = mutableListOf<ChangePinUiState>()
        val collector = launch { vm.uiState.toList(states) }
        advanceUntilIdle()

        // When
        vm.type("999999")
        advanceUntilIdle()
        collector.cancel()

        // Then both cues fired at some point during the rejection
        assertTrue(states.any { it.shouldShake })
        assertTrue(states.any { it.shouldVibrate })
    }

    @Test
    fun `should drop the held PINs when the ViewModel is cleared`() = runTest {
        // Given a flow carried all the way to the final confirmation, so both the verified
        // current PIN and the pending new one are held in the ViewModel
        givenCurrentPinAccepted()
        whenever(changePinUseCase(any())).thenReturn(ChangePinUseCase.Result.Success(duressPinCleared = false))
        val vm = viewModel()
        vm.type(CURRENT)
        advanceUntilIdle()
        vm.type(NEW)
        advanceUntilIdle()
        assertEquals(ChangePinStep.CONFIRM_NEW, vm.uiState.first().step)

        // When the screen goes away
        vm.onCleared()

        // Then finishing the flow cannot write anything: with both secrets gone the guard
        // restarts from scratch rather than reaching storage with a half-known state.
        vm.type(NEW)
        advanceUntilIdle()

        verify(changePinUseCase, never()).invoke(any())
        val state = vm.uiState.first()
        assertEquals(ChangePinStep.VERIFY_CURRENT, state.step)
        assertEquals(ChangePinError.FAILED, state.error)
    }

    @Test
    fun `should drop the last digit on backspace`() = runTest {
        // Given
        val vm = viewModel()

        // When
        vm.type("123")
        vm.onBackspacePressed()
        advanceUntilIdle()

        // Then
        assertEquals("12", vm.uiState.first().enteredPin)
    }

    @Test
    fun `should ignore extra digits once the PIN is complete`() = runTest {
        // Given a verification that never resolves would leave isLoading true; use a real one
        givenCurrentPinAccepted()
        val vm = viewModel()

        // When more than six digits are pressed on the first pass
        vm.type(CURRENT)
        advanceUntilIdle()
        // ENTER_NEW: seven digits
        vm.type("1234567")
        advanceUntilIdle()

        // Then only six were consumed, which moved the flow to CONFIRM_NEW; the seventh press
        // came while the sixth dot was still filling and was dropped
        val state = vm.uiState.first()
        assertEquals(ChangePinStep.CONFIRM_NEW, state.step)
        assertEquals("", state.enteredPin)
    }
}
