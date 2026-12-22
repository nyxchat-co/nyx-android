package com.nyx.nyxchat.ui.duress

import com.nyx.nyxchat.domain.auth.usecase.ValidatePinUseCase
import com.nyx.nyxchat.domain.security.usecase.ClearDuressPinUseCase
import com.nyx.nyxchat.domain.security.usecase.GetDuressPinStatusUseCase
import com.nyx.nyxchat.domain.security.usecase.SetDuressPinUseCase
import com.nyx.nyxchat.ui.security.PinStepUpTestKit
import com.nyx.nyxchat.ui.security.typePin
import com.nyx.nyxchat.util.MainDispatcherRule
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.whenever

/**
 * The duress PIN screen: nothing is offered before the PIN step-up passes, the PIN it checked is
 * the one every write presents, the duress PIN is six digits typed on the keypad, and no PIN sits in the state or survives the ViewModel.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class DuressPinViewModelTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val stepUpKit = PinStepUpTestKit()
    private val getStatus: GetDuressPinStatusUseCase = mock { onBlocking { invoke() } doReturn false }
    private val setDuressPin: SetDuressPinUseCase = mock()
    private val clearDuressPin: ClearDuressPinUseCase = mock()

    private fun viewModel(isSet: Boolean = false): DuressPinViewModel {
        runBlocking {
            whenever(getStatus()).thenReturn(isSet)
        }
        return DuressPinViewModel(stepUpKit.pinStepUp, getStatus, setDuressPin, clearDuressPin)
    }

    private fun DuressPinViewModel.type(pin: String) = pin.forEach { onDigitPressed(it.toString()) }

    /** The ViewModel with its step-up passed. */
    private suspend fun TestScope.unlocked(isSet: Boolean = false): DuressPinViewModel {
        val vm = viewModel(isSet)
        advanceUntilIdle()
        vm.stepUp.typePin()
        advanceUntilIdle()
        return vm
    }

    @Test
    fun `should offer nothing before the step-up passes, and ask for the PIN at once`() = runTest {
        val vm = viewModel()
        advanceUntilIdle()

        assertNotNull("the PIN prompt is up", vm.stepUp.state.value)
        assertFalse(vm.uiState.first().unlocked)
        // Keys pressed behind the prompt change nothing
        vm.type("123456")
        advanceUntilIdle()
        assertEquals("", vm.uiState.first().enteredPin)
        verifyNoInteractions(setDuressPin, clearDuressPin)
    }

    @Test
    fun `should close the screen when the step-up is dismissed`() = runTest {
        val vm = viewModel()
        val events = mutableListOf<DuressPinEvent>()
        val collector = launch { vm.events.toList(events) }
        advanceUntilIdle()

        vm.stepUp.dismiss()
        advanceUntilIdle()
        collector.cancel()

        assertEquals(listOf<DuressPinEvent>(DuressPinEvent.Close), events)
        assertFalse(vm.uiState.first().unlocked)
    }

    @Test
    fun `should unlock after a right PIN and say whether a duress PIN is set`() = runTest {
        val vm = unlocked(isSet = true)

        val state = vm.uiState.first()
        assertTrue(state.unlocked)
        assertTrue(state.isSet)
        assertEquals(DuressPinStep.ENTER, state.step)
    }

    @Test
    fun `should stay locked after a wrong PIN at the step-up`() = runTest {
        val kit = PinStepUpTestKit(result = ValidatePinUseCase.Result.InvalidPin)
        whenever(getStatus.invoke()).thenReturn(false)
        val vm = DuressPinViewModel(kit.pinStepUp, getStatus, setDuressPin, clearDuressPin)
        advanceUntilIdle()

        vm.stepUp.typePin()
        advanceUntilIdle()

        assertFalse(vm.uiState.first().unlocked)
        verify(getStatus, never()).invoke()
    }

    @Test
    fun `should enter, confirm and set the duress PIN with the PIN of the step-up`() = runTest {
        whenever(setDuressPin(any())).thenReturn(SetDuressPinUseCase.Result.Success)
        val vm = unlocked()

        vm.type(DURESS)
        advanceUntilIdle()
        assertEquals(DuressPinStep.CONFIRM, vm.uiState.first().step)
        vm.type(DURESS)
        advanceUntilIdle()

        verify(setDuressPin).invoke(SetDuressPinUseCase.Params(currentPin = PinStepUpTestKit.PIN, duressPin = DURESS))
        val state = vm.uiState.first()
        assertTrue("the status now says one is set", state.isSet)
        assertEquals(DuressPinStep.ENTER, state.step)
        assertEquals("", state.enteredPin)
    }

    @Test
    fun `should send the user back to the first pass when the two PINs differ`() = runTest {
        val vm = unlocked()
        vm.type(DURESS)
        advanceUntilIdle()

        vm.type("999999")
        advanceUntilIdle()

        verifyNoInteractions(setDuressPin)
        val state = vm.uiState.first()
        assertEquals(DuressPinStep.ENTER, state.step)
        assertNull("the error clears after the shake", state.error)
    }

    @Test
    fun `should name the error when the two PINs differ`() = runTest {
        val vm = unlocked()
        vm.type(DURESS)
        advanceUntilIdle()

        vm.type("999999")
        testScheduler.runCurrent()

        assertEquals(DuressPinError.MISMATCH, vm.uiState.first().error)
    }

    @Test
    fun `should say the duress PIN is the PIN and start over from the first pass`() = runTest {
        whenever(setDuressPin(any())).thenReturn(SetDuressPinUseCase.Result.SameAsPin)
        val vm = unlocked()
        vm.type(DURESS)
        advanceUntilIdle()
        vm.type(DURESS)
        testScheduler.runCurrent()

        assertEquals(DuressPinError.SAME_AS_PIN, vm.uiState.value.error)
        advanceUntilIdle()
        assertEquals(DuressPinStep.ENTER, vm.uiState.value.step)
        assertFalse(vm.uiState.value.isSet)
    }

    @Test
    fun `should say the duress PIN is invalid when the vault refuses it`() = runTest {
        whenever(setDuressPin(any())).thenReturn(SetDuressPinUseCase.Result.InvalidPin)
        val vm = unlocked()
        vm.type(DURESS)
        advanceUntilIdle()
        vm.type(DURESS)
        testScheduler.runCurrent()

        assertEquals(DuressPinError.INVALID, vm.uiState.value.error)
    }

    @Test
    fun `should say it failed when setting fails`() = runTest {
        whenever(setDuressPin(any())).thenReturn(SetDuressPinUseCase.Result.Error("Failed"))
        val vm = unlocked()
        vm.type(DURESS)
        advanceUntilIdle()
        vm.type(DURESS)
        testScheduler.runCurrent()

        assertEquals(DuressPinError.FAILED, vm.uiState.value.error)
    }

    @Test
    fun `should go back to the step-up when the vault refuses the PIN of the step-up`() = runTest {
        whenever(setDuressPin(any())).thenReturn(SetDuressPinUseCase.Result.IncorrectCurrentPin)
        val vm = unlocked()
        vm.type(DURESS)
        advanceUntilIdle()
        vm.type(DURESS)
        advanceUntilIdle()

        assertFalse(vm.uiState.value.unlocked)
        assertNotNull("the PIN prompt is up again", vm.stepUp.state.value)
    }

    @Test
    fun `should turn the duress PIN off with the PIN of the step-up`() = runTest {
        whenever(clearDuressPin(any())).thenReturn(ClearDuressPinUseCase.Result.Success)
        val vm = unlocked(isSet = true)

        vm.onTurnOffClicked()
        advanceUntilIdle()

        verify(clearDuressPin).invoke(ClearDuressPinUseCase.Params(PinStepUpTestKit.PIN))
        assertFalse(vm.uiState.value.isSet)
    }

    @Test
    fun `should not offer turning off when none is set`() = runTest {
        val vm = unlocked(isSet = false)

        vm.onTurnOffClicked()
        advanceUntilIdle()

        verifyNoInteractions(clearDuressPin)
    }

    @Test
    fun `should go back to the step-up when turning off is refused for the PIN`() = runTest {
        whenever(clearDuressPin(any())).thenReturn(ClearDuressPinUseCase.Result.IncorrectCurrentPin)
        val vm = unlocked(isSet = true)

        vm.onTurnOffClicked()
        advanceUntilIdle()

        assertFalse(vm.uiState.value.unlocked)
        assertNotNull(vm.stepUp.state.value)
    }

    @Test
    fun `should keep every PIN out of the state's text`() = runTest {
        val vm = unlocked()

        vm.type("12345")

        assertFalse(vm.uiState.value.toString().contains("12345"))
        assertFalse(vm.uiState.value.toString().contains(PinStepUpTestKit.PIN))
    }

    @Test
    fun `should drop both PINs when the ViewModel is cleared`() = runTest {
        whenever(setDuressPin(any())).thenReturn(SetDuressPinUseCase.Result.Success)
        val vm = unlocked()
        vm.type(DURESS)
        advanceUntilIdle()
        assertEquals(DuressPinStep.CONFIRM, vm.uiState.value.step)

        vm.onCleared()
        vm.type(DURESS)
        advanceUntilIdle()

        // With both PINs gone nothing is written: the screen starts over at the step-up
        verify(setDuressPin, never()).invoke(any())
        assertFalse(vm.uiState.value.unlocked)
    }

    private companion object {
        const val DURESS = "111222"
    }
}
