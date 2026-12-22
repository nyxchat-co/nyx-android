package com.nyx.nyxchat.ui.hidden

import com.nyx.nyxchat.domain.hidden.usecase.IsHiddenCodeSetUseCase
import com.nyx.nyxchat.domain.hidden.usecase.RemoveHiddenCodeUseCase
import com.nyx.nyxchat.domain.hidden.usecase.SetHiddenCodeUseCase
import com.nyx.nyxchat.ui.security.PinStepUpTestKit
import com.nyx.nyxchat.ui.security.typePin
import com.nyx.nyxchat.util.MainDispatcherRule
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

/**
 * Settings -> Security -> Secret code: nothing is offered before the PIN step-up passes, a code
 * of the wrong shape or two that differ are refused with their reason, a good pair is saved once
 * and closes the screen, and the digits are never part of the state.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class HiddenCodeViewModelTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val stepUpKit = PinStepUpTestKit()
    private val isSet: IsHiddenCodeSetUseCase = mock { onBlocking { invoke() } doReturn false }
    private val setCode: SetHiddenCodeUseCase = mock()
    private val removeCode: RemoveHiddenCodeUseCase = mock()

    private fun viewModel() = HiddenCodeViewModel(isSet, setCode, removeCode, stepUpKit.pinStepUp)

    private suspend fun kotlinx.coroutines.test.TestScope.unlocked(): HiddenCodeViewModel {
        val vm = viewModel()
        advanceUntilIdle()
        vm.stepUp.typePin()
        advanceUntilIdle()
        return vm
    }

    @Test
    fun `it asks the PIN at once and offers nothing before it is right`() = runTest {
        val vm = viewModel()
        advanceUntilIdle()

        assertNotNull(vm.stepUp.state.value)
        assertFalse(vm.uiState.value.unlocked)
        vm.onSubmit("4821", "4821")
        advanceUntilIdle()
        verify(setCode, never()).invoke(any(), any())
    }

    @Test
    fun `a dismissed PIN prompt closes the screen`() = runTest {
        val vm = viewModel()
        val events = mutableListOf<HiddenCodeEvent>()
        val collector = launch(UnconfinedTestDispatcher(testScheduler)) { vm.events.toList(events) }
        advanceUntilIdle()

        vm.stepUp.dismiss()
        advanceUntilIdle()

        assertEquals(listOf<HiddenCodeEvent>(HiddenCodeEvent.Close), events)
        collector.cancel()
    }

    @Test
    fun `after the PIN it says whether a code is set already`() = runTest {
        whenever(isSet.invoke()).thenReturn(true)

        val vm = unlocked()

        assertTrue(vm.uiState.value.unlocked)
        assertTrue(vm.uiState.value.isSet)
    }

    @Test
    fun `a code of the wrong shape or two that differ are refused with their reason, and nothing is saved`() = runTest {
        val vm = unlocked()

        vm.onSubmit("12", "12")
        assertEquals(SecretCodeError.INVALID, vm.uiState.value.error)
        vm.onSubmit("12a4", "12a4")
        assertEquals(SecretCodeError.INVALID, vm.uiState.value.error)
        vm.onSubmit("4821", "4822")
        assertEquals(SecretCodeError.MISMATCH, vm.uiState.value.error)
        advanceUntilIdle()

        verify(setCode, never()).invoke(any(), any())
    }

    @Test
    fun `a good pair is saved with no conversation to hide, and the screen closes`() = runTest {
        val vm = unlocked()
        val events = mutableListOf<HiddenCodeEvent>()
        val collector = launch(UnconfinedTestDispatcher(testScheduler)) { vm.events.toList(events) }

        vm.onSubmit("4821", "4821")
        advanceUntilIdle()

        verify(setCode).invoke("4821", emptyList())
        assertEquals(listOf<HiddenCodeEvent>(HiddenCodeEvent.Close), events)
        collector.cancel()
    }

    @Test
    fun `a failed save says so, keeps the screen open and can be tried again`() = runTest {
        whenever(setCode.invoke(any(), any())).thenThrow(IllegalStateException("disk"))
        val vm = unlocked()

        vm.onSubmit("4821", "4821")
        advanceUntilIdle()

        assertEquals(SecretCodeError.FAILED, vm.uiState.value.error)
        assertFalse(vm.uiState.value.isSaving)
    }

    @Test
    fun `a set code is removed and the screen closes, and a failed removal says so`() = runTest {
        whenever(isSet.invoke()).thenReturn(true)
        whenever(removeCode.invoke()).thenThrow(IllegalStateException("disk")).thenReturn(Unit)
        val vm = unlocked()

        vm.onRemoveConfirmed()
        advanceUntilIdle()
        assertEquals(SecretCodeError.REMOVE_FAILED, vm.uiState.value.error)
        assertFalse(vm.uiState.value.isSaving)

        val events = mutableListOf<HiddenCodeEvent>()
        val collector = launch(UnconfinedTestDispatcher(testScheduler)) { vm.events.toList(events) }
        vm.onRemoveConfirmed()
        advanceUntilIdle()

        assertEquals(listOf<HiddenCodeEvent>(HiddenCodeEvent.Close), events)
        collector.cancel()
    }

    @Test
    fun `the digits are not in the state's text`() = runTest {
        val vm = unlocked()
        vm.onSubmit("4821", "4822")

        assertFalse(vm.uiState.first().toString().contains("4821"))
        assertFalse(vm.uiState.first().toString().contains("4822"))
    }
}
