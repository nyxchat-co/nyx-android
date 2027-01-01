package com.nyx.nyxchat.ui.account

import com.nyx.nyxchat.domain.account.AdminGroup
import com.nyx.nyxchat.domain.account.DeleteAccountUseCase
import com.nyx.nyxchat.domain.account.DeleteAccountUseCase.Outcome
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
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import javax.inject.Provider

/** Nothing is deleted before the confirmation and a right PIN; a failure offers a retry and an erase of this phone only. */
@OptIn(ExperimentalCoroutinesApi::class)
class DeleteAccountViewModelTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val useCase: DeleteAccountUseCase = mock {
        onBlocking { handsOverGroups() } doReturn true
        onBlocking { adminGroups() } doReturn emptyList()
    }

    private fun viewModel(kit: PinStepUpTestKit = PinStepUpTestKit()): DeleteAccountViewModel = DeleteAccountViewModel(Provider { useCase }, kit.pinStepUp).also { it.globalErrorHandler = mock<ErrorHandler>() }

    @Test
    fun `the screen lists the groups that go to a next admin, without the hidden ones`() = runTest {
        val shown = AdminGroup("g1", "Projekat", "did:b", "Bob", hidden = false)
        whenever(useCase.adminGroups()).thenReturn(listOf(shown, shown.copy(groupId = "g2", hidden = true)))

        val vm = viewModel()
        advanceUntilIdle()

        assertEquals(listOf(shown), vm.groups.value)
        verify(useCase, never()).invoke()
    }

    @Test
    fun `the screen knows that a delete hands nothing over`() = runTest {
        whenever(useCase.handsOverGroups()).thenReturn(false)

        val vm = viewModel()
        advanceUntilIdle()

        assertFalse(vm.handsOver.value)
    }

    @Test
    fun `a failure after a handover says so from then on, and the list is read again`() = runTest {
        val handed = AdminGroup("g1", "Projekat", "did:b", "Bob", hidden = false)
        whenever(useCase.adminGroups()).thenReturn(listOf(handed), emptyList())
        whenever(useCase.invoke()).thenReturn(Outcome.Failed, Outcome.FailedHandedOver, Outcome.Failed)
        val vm = viewModel()
        vm.onConfirmed()
        vm.stepUp.typePin()
        advanceUntilIdle()
        assertTrue(vm.uiState.value.failed)
        assertFalse("nothing was handed over yet", vm.uiState.value.groupsLeft)

        vm.onRetry()
        advanceUntilIdle()
        assertTrue(vm.uiState.value.groupsLeft)
        assertEquals(emptyList<AdminGroup>(), vm.groups.value)

        vm.onRetry()
        advanceUntilIdle()
        assertTrue(vm.uiState.value.groupsLeft)
    }

    @Test
    fun `the button asks first and runs nothing`() = runTest {
        val vm = viewModel()

        vm.onDeleteClicked()

        assertTrue(vm.uiState.value.confirming)
        assertNull(vm.stepUp.state.value)
        verify(useCase, never()).invoke()
    }

    @Test
    fun `a confirmed delete runs only after the right PIN`() = runTest {
        whenever(useCase.invoke()).thenReturn(Outcome.Deleted)
        val vm = viewModel()

        vm.onDeleteClicked()
        vm.onConfirmed()
        assertFalse(vm.uiState.value.confirming)
        assertNotNull("the PIN prompt is up", vm.stepUp.state.value)
        verify(useCase, never()).invoke()

        vm.stepUp.typePin()
        advanceUntilIdle()

        verify(useCase).invoke()
        assertTrue(vm.uiState.value.working)
    }

    @Test
    fun `dismissing the confirmation or the PIN prompt deletes nothing`() = runTest {
        val vm = viewModel()

        vm.onDeleteClicked()
        vm.onConfirmDismissed()
        vm.onDeleteClicked()
        vm.onConfirmed()
        vm.stepUp.dismiss()
        advanceUntilIdle()

        verify(useCase, never()).invoke()
        assertEquals(DeleteAccountUiState(), vm.uiState.value)
    }

    @Test
    fun `a failed delete shows the failure and Try again runs it again`() = runTest {
        whenever(useCase.invoke()).thenReturn(Outcome.Failed, Outcome.Deleted)
        val vm = viewModel()
        vm.onConfirmed()
        vm.stepUp.typePin()
        advanceUntilIdle()
        assertTrue(vm.uiState.value.failed)
        assertFalse(vm.uiState.value.working)

        vm.onRetry()
        advanceUntilIdle()

        assertTrue(vm.uiState.value.working)
        assertFalse(vm.uiState.value.failed)
    }

    @Test
    fun `Erase this phone only wipes without the server call`() = runTest {
        val vm = viewModel()

        vm.onEraseOnly()
        advanceUntilIdle()

        verify(useCase).eraseOnly()
        verify(useCase, never()).invoke()
    }

    @Test
    fun `a wipe that failed after the server delete offers only Erase this phone only`() = runTest {
        whenever(useCase.invoke()).thenReturn(Outcome.WipeFailed)
        val vm = viewModel()
        vm.onConfirmed()
        vm.stepUp.typePin()
        advanceUntilIdle()

        assertTrue(vm.uiState.value.wipeFailed)
        assertFalse(vm.uiState.value.failed)
        assertFalse(vm.uiState.value.working)
    }
}
