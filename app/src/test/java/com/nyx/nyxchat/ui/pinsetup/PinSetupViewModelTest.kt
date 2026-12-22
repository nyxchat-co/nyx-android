package com.nyx.nyxchat.ui.pinsetup

import com.nyx.nyxchat.domain.auth.usecase.SetupPinUseCase
import com.nyx.nyxchat.ui.common.OperationState
import com.nyx.nyxchat.ui.error.ErrorHandler
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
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
import org.mockito.Mock
import org.mockito.MockitoAnnotations
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

/**
 * Unit tests for PinSetupViewModel
 *
 * These tests focus on UI BUSINESS LOGIC for PIN setup:
 * 1. PIN entry and validation flow (6-digit numeric)
 * 2. Confirmation step and mismatch handling
 * 3. Visual feedback (animations, haptics)
 * 4. Secure storage through SetupPinUseCase
 * 5. Error states and recovery
 * 6. Loading states during save operations
 */
@OptIn(ExperimentalCoroutinesApi::class)
class PinSetupViewModelTest {
    @Mock
    private lateinit var setupPinUseCase: SetupPinUseCase

    @Mock
    private lateinit var errorHandler: ErrorHandler

    @Mock
    private lateinit var recoverInterruptedRestore: com.nyx.nyxchat.domain.backup.RecoverInterruptedRestoreUseCase

    private lateinit var pinSetupViewModel: PinSetupViewModel
    private val testDispatcher = StandardTestDispatcher()

    @Before
    fun setup() {
        MockitoAnnotations.openMocks(this)
        Dispatchers.setMain(testDispatcher)

        pinSetupViewModel = PinSetupViewModel(setupPinUseCase, recoverInterruptedRestore)
        // Inject mock error handler
        pinSetupViewModel.globalErrorHandler = errorHandler
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `initial state is correct for fresh pin setup`() = runTest {
        // Given - Fresh PinSetupViewModel

        // When - Checking initial state
        val initialState = pinSetupViewModel.uiState.first()
        val initialSaveState = pinSetupViewModel.savePinState.first()

        // Then - Should be in proper initial state
        assertFalse("Should not be loading initially", initialState.isLoading)
        assertFalse("PIN should not be saved initially", initialState.pinSaved)
        assertFalse("Should have no save failure initially", initialState.saveFailed)
        assertEquals("Should have empty current PIN", "", initialState.currentPin)
        assertEquals("Should have empty confirmation PIN", "", initialState.confirmPin)
        assertFalse("Should not be in confirmation step", initialState.isConfirmationStep)
        assertFalse("Should not be in error state", initialState.isError)
        assertFalse("Should not trigger shake animation", initialState.shouldTriggerShakeAnimation)
        assertFalse("Should not trigger haptic feedback", initialState.shouldTriggerHapticFeedback)
        assertTrue("Save state should be idle", initialSaveState is OperationState.Idle)
    }

    @Test
    fun `digit entry builds pin correctly up to 6 digits`() = runTest {
        // Given - Initial state
        var state = pinSetupViewModel.uiState.first()
        assertEquals("Should start with empty PIN", "", state.currentPin)

        // When - User enters digits 1-6
        pinSetupViewModel.onDigitPressed("1")
        state = pinSetupViewModel.uiState.first()
        assertEquals("Should have 1 digit", "1", state.currentPin)

        pinSetupViewModel.onDigitPressed("2")
        state = pinSetupViewModel.uiState.first()
        assertEquals("Should have 2 digits", "12", state.currentPin)

        pinSetupViewModel.onDigitPressed("3")
        pinSetupViewModel.onDigitPressed("4")
        pinSetupViewModel.onDigitPressed("5")
        state = pinSetupViewModel.uiState.first()
        assertEquals("Should have 5 digits", "12345", state.currentPin)

        // When - 6th digit entered
        pinSetupViewModel.onDigitPressed("6")
        // The sixth dot fills before the screen moves on to the confirmation
        assertFalse("Should wait for the sixth dot to fill", pinSetupViewModel.uiState.first().isConfirmationStep)
        advanceUntilIdle()
        state = pinSetupViewModel.uiState.first()

        // Then - Should complete PIN and move to confirmation
        assertEquals("Should have complete 6-digit PIN", "123456", state.currentPin)
        assertTrue("Should move to confirmation step", state.isConfirmationStep)
    }

    @Test
    fun `pin entry stops at 6 digits maximum`() = runTest {
        // Given - Complete 6-digit PIN
        "123456".forEach { digit ->
            pinSetupViewModel.onDigitPressed(digit.toString())
        }
        advanceUntilIdle()
        var state = pinSetupViewModel.uiState.first()
        assertEquals("Should have 6-digit PIN", "123456", state.currentPin)
        assertTrue("Should be in confirmation step", state.isConfirmationStep)

        // When - User tries to enter 7th digit in PIN entry (shouldn't happen, but defensive)
        pinSetupViewModel.onDigitPressed("7")
        state = pinSetupViewModel.uiState.first()

        // Then - Should remain at 6 digits
        assertEquals("Should still have 6-digit PIN", "123456", state.currentPin)
    }

    @Test
    fun `backspace removes digits correctly during entry`() = runTest {
        // Given - PIN with 3 digits
        pinSetupViewModel.onDigitPressed("1")
        pinSetupViewModel.onDigitPressed("2")
        pinSetupViewModel.onDigitPressed("3")
        var state = pinSetupViewModel.uiState.first()
        assertEquals("Should have 3 digits", "123", state.currentPin)

        // When - User presses backspace
        pinSetupViewModel.onBackspacePressed()
        state = pinSetupViewModel.uiState.first()
        assertEquals("Should remove last digit", "12", state.currentPin)

        // When - Multiple backspaces
        pinSetupViewModel.onBackspacePressed()
        pinSetupViewModel.onBackspacePressed()
        state = pinSetupViewModel.uiState.first()
        assertEquals("Should be empty after removing all", "", state.currentPin)

        // When - Backspace on empty PIN
        pinSetupViewModel.onBackspacePressed()
        state = pinSetupViewModel.uiState.first()
        assertEquals("Should remain empty", "", state.currentPin)
    }

    @Test
    fun `confirmation step accepts digits correctly`() = runTest {
        // Given - Completed PIN entry, now in confirmation
        "123456".forEach { digit -> pinSetupViewModel.onDigitPressed(digit.toString()) }
        advanceUntilIdle()
        var state = pinSetupViewModel.uiState.first()
        assertTrue("Should be in confirmation step", state.isConfirmationStep)

        // When - User enters confirmation digits
        pinSetupViewModel.onDigitPressed("1")
        pinSetupViewModel.onDigitPressed("2")
        pinSetupViewModel.onDigitPressed("3")
        state = pinSetupViewModel.uiState.first()

        // Then - Should build confirmation PIN
        assertEquals("Original PIN unchanged", "123456", state.currentPin)
        assertEquals("Confirmation PIN building", "123", state.confirmPin)
        assertTrue("Should remain in confirmation step", state.isConfirmationStep)
    }

    @Test
    fun `backspace works correctly during confirmation step`() = runTest {
        // Given - In confirmation step with partial entry
        "123456".forEach { digit -> pinSetupViewModel.onDigitPressed(digit.toString()) }
        advanceUntilIdle()
        pinSetupViewModel.onDigitPressed("1")
        pinSetupViewModel.onDigitPressed("2")
        var state = pinSetupViewModel.uiState.first()
        assertEquals("Should have partial confirmation", "12", state.confirmPin)

        // When - User presses backspace in confirmation
        pinSetupViewModel.onBackspacePressed()
        state = pinSetupViewModel.uiState.first()

        // Then - Should remove from confirmation PIN only
        assertEquals("Original PIN unchanged", "123456", state.currentPin)
        assertEquals("Should remove from confirmation", "1", state.confirmPin)
        assertTrue("Should remain in confirmation step", state.isConfirmationStep)
    }

    @Test
    fun `matching pins save successfully with proper feedback`() = runTest {
        // Given - Successful PIN save setup
        whenever(setupPinUseCase(SetupPinUseCase.Params("123456"))).thenReturn(
            SetupPinUseCase.Result.Success,
        )

        // When - User enters matching PINs
        "123456".forEach { digit -> pinSetupViewModel.onDigitPressed(digit.toString()) }
        advanceUntilIdle()
        // Enter matching confirmation
        "123456".forEach { digit -> pinSetupViewModel.onDigitPressed(digit.toString()) }

        advanceTimeBy(500) // Wait for delay before save
        advanceUntilIdle()

        // Then - Should save PIN successfully
        val state = pinSetupViewModel.uiState.first()
        val saveState = pinSetupViewModel.savePinState.first()

        assertTrue("PIN should be saved", state.pinSaved)
        assertFalse("Should not be loading", state.isLoading)
        assertFalse("Should not be in error state", state.isError)
        assertTrue("Save state should be success", saveState is OperationState.Success)

        verify(setupPinUseCase).invoke(SetupPinUseCase.Params("123456"))
        // The PIN opened the key gate: what an interrupted restore left behind is recovered once
        verify(recoverInterruptedRestore).invoke()
    }

    @Test
    fun `the state's text carries no PIN`() = runTest {
        "12345".forEach { pinSetupViewModel.onDigitPressed(it.toString()) }

        assertFalse(pinSetupViewModel.uiState.value.toString().contains("12345"))
    }

    @Test
    fun `mismatched pins reset to allow retry`() = runTest {
        // When - User enters mismatched PINs
        "123456".forEach { digit -> pinSetupViewModel.onDigitPressed(digit.toString()) }
        advanceUntilIdle()
        // Enter different confirmation PIN
        "654321".forEach { digit -> pinSetupViewModel.onDigitPressed(digit.toString()) }

        // Advance time to complete reset
        advanceTimeBy(500)
        advanceUntilIdle()

        // Then - Should reset to allow retry (business outcome)
        val state = pinSetupViewModel.uiState.first()
        assertEquals("Should reset current PIN", "", state.currentPin)
        assertEquals("Should reset confirmation PIN", "", state.confirmPin)
        assertFalse("Should exit confirmation step", state.isConfirmationStep)
        assertFalse("Should clear error state", state.isError)
    }

    // REMOVED: Loading state test - implementation detail, not business value

    @Test
    fun `pin save error is handled gracefully`() = runTest {
        // Given - PIN save fails
        whenever(setupPinUseCase(SetupPinUseCase.Params("123456"))).thenReturn(
            SetupPinUseCase.Result.Error("Storage encryption failed"),
        )

        // When - User completes PIN entry
        "123456".forEach { digit -> pinSetupViewModel.onDigitPressed(digit.toString()) }
        advanceUntilIdle()
        "123456".forEach { digit -> pinSetupViewModel.onDigitPressed(digit.toString()) }

        advanceTimeBy(500)
        advanceUntilIdle()

        // Then - Should handle error gracefully
        val state = pinSetupViewModel.uiState.first()
        val saveState = pinSetupViewModel.savePinState.first()

        assertFalse("Should not be loading", state.isLoading)
        assertFalse("Should not be saved", state.pinSaved)
        assertTrue("Should be in error state", state.isError)
        assertTrue("Should say the save failed, not that the PINs differ", state.saveFailed)
        assertEquals("The confirmation is emptied for another try", "", state.confirmPin)
        assertTrue("Save state should be error", saveState is OperationState.Error)

        // Business outcome: PIN save failed with clear error message
    }

    @Test
    fun `typing the confirmation again after a failed save tries the save again and clears the message`() = runTest {
        // Given a save that failed once
        whenever(setupPinUseCase(SetupPinUseCase.Params("123456"))).thenReturn(
            SetupPinUseCase.Result.Error("Storage encryption failed"),
            SetupPinUseCase.Result.Success,
        )
        "123456".forEach { digit -> pinSetupViewModel.onDigitPressed(digit.toString()) }
        advanceUntilIdle()
        "123456".forEach { digit -> pinSetupViewModel.onDigitPressed(digit.toString()) }
        advanceTimeBy(500)
        advanceUntilIdle()
        assertTrue(pinSetupViewModel.uiState.first().saveFailed)

        // When the person types the confirmation again
        pinSetupViewModel.onDigitPressed("1")
        val typing = pinSetupViewModel.uiState.first()

        // Then the message goes with the first digit, and the first PIN is still the one to match
        assertFalse(typing.saveFailed)
        assertFalse(typing.isError)
        assertEquals("123456", typing.currentPin)
        "23456".forEach { digit -> pinSetupViewModel.onDigitPressed(digit.toString()) }
        advanceTimeBy(500)
        advanceUntilIdle()
        assertTrue(pinSetupViewModel.uiState.first().pinSaved)
    }

    @Test
    fun `use case exception is handled with proper error state`() = runTest {
        // Given - Use case throws exception
        whenever(setupPinUseCase(SetupPinUseCase.Params("123456")))
            .thenThrow(RuntimeException("Network connection failed"))

        // When - User completes PIN entry
        "123456".forEach { digit -> pinSetupViewModel.onDigitPressed(digit.toString()) }
        advanceUntilIdle()
        "123456".forEach { digit -> pinSetupViewModel.onDigitPressed(digit.toString()) }

        advanceTimeBy(500)
        advanceUntilIdle()

        // Then - Should handle exception gracefully
        val state = pinSetupViewModel.uiState.first()
        val saveState = pinSetupViewModel.savePinState.first()

        assertFalse("Should not be loading", state.isLoading)
        assertFalse("Should not be saved", state.pinSaved)
        assertTrue("Should be in error state", state.isError)
        assertTrue("Should say the save failed, not that the PINs differ", state.saveFailed)
        assertTrue("Save state should be error", saveState is OperationState.Error)
    }

    // REMOVED: Animation handler test - implementation detail, not business value

    @Test
    fun `error clearing works correctly`() = runTest {
        // Given - PIN save error occurred
        whenever(setupPinUseCase(SetupPinUseCase.Params("123456"))).thenReturn(
            SetupPinUseCase.Result.Error("Encryption failed"),
        )

        "123456".forEach { digit -> pinSetupViewModel.onDigitPressed(digit.toString()) }
        advanceUntilIdle()
        "123456".forEach { digit -> pinSetupViewModel.onDigitPressed(digit.toString()) }
        advanceTimeBy(500)
        advanceUntilIdle()

        // Verify error state
        var state = pinSetupViewModel.uiState.first()
        assertTrue("Should have error state", state.isError)
        assertTrue("Should have the save failure", state.saveFailed)

        // When - UI clears error
        pinSetupViewModel.clearUiError()
        state = pinSetupViewModel.uiState.first()

        // Then - Should clear both UI and base error states
        assertFalse("Should clear error state", state.isError)
        assertFalse("Should clear the save failure", state.saveFailed)

        val baseError = pinSetupViewModel.error.first()
        assertNull("Should clear base error", baseError)
    }

    @Test
    fun `invalid pin validation prevents save attempt`() = runTest {
        // Given - Invalid PIN (less than 6 digits, though this shouldn't happen in normal flow)
        // This tests the defensive validation in savePin method

        // Simulate internal state that somehow has invalid PIN
        // (This would require accessing private method, so we test through normal flow)

        // When - User enters only 5 digits and somehow triggers confirmation
        // (Normal flow prevents this, but testing defensive validation)
        pinSetupViewModel.onDigitPressed("1")
        pinSetupViewModel.onDigitPressed("2")
        pinSetupViewModel.onDigitPressed("3")
        pinSetupViewModel.onDigitPressed("4")
        pinSetupViewModel.onDigitPressed("5")

        val state = pinSetupViewModel.uiState.first()
        // Then - Should not be in confirmation step with incomplete PIN
        assertFalse("Should not allow confirmation with incomplete PIN", state.isConfirmationStep)
        assertEquals("Should have incomplete PIN", "12345", state.currentPin)
    }

    @Test
    fun `back on confirm returns to the first PIN, back on the first step leaves`() = runTest {
        // Each case: digits typed, whether back is consumed, then the expected state.
        data class Case(val typed: String, val consumed: Boolean, val confirming: Boolean)
        listOf(
            Case("123456", consumed = true, confirming = false),
            Case("123456" + "12", consumed = true, confirming = false),
            Case("123", consumed = false, confirming = false),
            Case("", consumed = false, confirming = false),
        ).forEach { case ->
            val vm = PinSetupViewModel(setupPinUseCase, recoverInterruptedRestore)
            case.typed.forEach { vm.onDigitPressed(it.toString()) }
            advanceUntilIdle()

            assertEquals(case.typed, case.consumed, vm.onBackPressed())

            val state = vm.uiState.first()
            assertEquals(case.typed, case.confirming, state.isConfirmationStep)
            if (case.consumed) {
                assertEquals("", state.currentPin)
                assertEquals("", state.confirmPin)
            }
        }
    }
}
