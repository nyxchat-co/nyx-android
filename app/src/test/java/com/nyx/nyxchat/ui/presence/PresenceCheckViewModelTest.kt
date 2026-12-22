package com.nyx.nyxchat.ui.presence

import com.nyx.nyxchat.R
import com.nyx.nyxchat.domain.auth.usecase.ValidatePinUseCase
import com.nyx.nyxchat.domain.model.AppError
import com.nyx.nyxchat.domain.security.PresenceCheck
import com.nyx.nyxchat.domain.security.PresenceInterval
import com.nyx.nyxchat.domain.security.PresenceStatus
import com.nyx.nyxchat.ui.error.ErrorHandler
import com.nyx.nyxchat.ui.security.PinStepUpTestKit
import com.nyx.nyxchat.ui.security.typePin
import com.nyx.nyxchat.util.MainDispatcherRule
import kotlinx.coroutines.ExperimentalCoroutinesApi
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
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

/**
 * Turning the presence check on and off each wait for the PIN
 * step-up: nothing is configured before the PIN is right, and a wrong PIN configures nothing.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class PresenceCheckViewModelTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val presenceCheck: PresenceCheck = mock()

    private fun viewModel(kit: PinStepUpTestKit = PinStepUpTestKit(), running: PresenceStatus? = null): PresenceCheckViewModel {
        org.mockito.kotlin.whenever(presenceCheck.status()).thenReturn(running)
        org.mockito.kotlin.whenever(presenceCheck.configure(any(), any())).thenReturn(true)
        return PresenceCheckViewModel(presenceCheck, kit.pinStepUp)
    }

    private val running = PresenceStatus(PresenceInterval.DAYS_14, deadlineWallMs = 1_000L)

    @Test
    fun `turning on opens the picker and does not enable yet`() = runTest {
        val vm = viewModel()

        vm.onToggle(true)

        assertTrue(vm.uiState.value.showEnableDialog)
        assertNull(vm.stepUp.state.value)
        verify(presenceCheck, never()).configure(any(), any())
    }

    @Test
    fun `confirming a picked interval enables it after the PIN`() = runTest {
        val vm = viewModel()

        vm.onToggle(true)
        vm.onIntervalPicked(PresenceInterval.DAYS_30)
        vm.onEnableConfirmed()
        assertFalse(vm.uiState.value.showEnableDialog)
        assertNotNull("the PIN prompt is up", vm.stepUp.state.value)
        verify(presenceCheck, never()).configure(any(), any())

        vm.stepUp.typePin()
        advanceUntilIdle()

        verify(presenceCheck).configure(true, PresenceInterval.DAYS_30)
    }

    @Test
    fun `dismissing the picker leaves the check off`() = runTest {
        val vm = viewModel()

        vm.onToggle(true)
        vm.onEnableDismissed()

        assertFalse(vm.uiState.value.showEnableDialog)
        assertFalse(vm.uiState.value.enabled)
        assertNull(vm.stepUp.state.value)
        verify(presenceCheck, never()).configure(any(), any())
    }

    @Test
    fun `turning off needs the PIN`() = runTest {
        val vm = viewModel(running = running)

        vm.onToggle(false)
        assertNotNull(vm.stepUp.state.value)
        verify(presenceCheck, never()).configure(any(), any())

        vm.stepUp.typePin()
        advanceUntilIdle()

        verify(presenceCheck).configure(false, PresenceInterval.DAYS_14)
    }

    @Test
    fun `a change that could not be saved shows the error and keeps the interval`() = runTest {
        val handler: ErrorHandler = mock()
        val vm = viewModel(running = running).also { it.globalErrorHandler = handler }
        whenever(presenceCheck.configure(any(), any())).thenReturn(false)

        vm.onToggle(false)
        vm.stepUp.typePin()
        advanceUntilIdle()

        val shown = argumentCaptor<AppError>()
        verify(handler).handleError(shown.capture(), anyOrNull(), anyOrNull())
        assertEquals(R.string.presence_save_failed, (shown.firstValue as AppError.ActionFailed).messageResId)
        assertEquals(PresenceInterval.DAYS_14, vm.uiState.value.interval)
    }

    @Test
    fun `a wrong PIN, or a duress PIN that erased, configures nothing`() = runTest {
        val vm = viewModel(PinStepUpTestKit(result = ValidatePinUseCase.Result.InvalidPin), running = running)

        vm.onToggle(false)
        vm.stepUp.typePin()
        advanceUntilIdle()

        verify(presenceCheck, never()).configure(any(), any())
        assertFalse(vm.uiState.value.showEnableDialog)
    }
}
