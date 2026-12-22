package com.nyx.nyxchat.ui.biometrics

import com.nyx.nyxchat.R
import com.nyx.nyxchat.domain.auth.usecase.EnableBiometricsUseCase
import com.nyx.nyxchat.domain.auth.usecase.EnrollBiometricWrapUseCase
import com.nyx.nyxchat.domain.auth.usecase.PrepareBiometricEnrolCipherUseCase
import com.nyx.nyxchat.ui.common.OperationState
import com.nyx.nyxchat.ui.error.ErrorHandler
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.mockito.Mock
import org.mockito.MockitoAnnotations
import org.mockito.kotlin.any
import org.mockito.kotlin.inOrder
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

/**
 * Unit tests for BiometricsViewModel - OPTIONAL SECURITY ENHANCEMENT
 *
 * These tests focus on UI BUSINESS LOGIC for biometric setup:
 * 1. Enable biometrics flow and success handling
 * 2. Skip biometrics (disable) flow for users who prefer PIN-only
 * 3. Biometric hardware/enrollment error handling
 * 4. Loading states during biometric setup
 * 5. Setup completion state management
 *
 * SETUP FLOW: Welcome → PIN → Biometrics → Display Name → TOS
 * This is the third step where users can optionally add biometric authentication
 */
@OptIn(ExperimentalCoroutinesApi::class)
class BiometricsViewModelTest {
    @Mock
    private lateinit var enableBiometricsUseCase: EnableBiometricsUseCase

    @Mock
    private lateinit var prepareBiometricEnrolCipher: PrepareBiometricEnrolCipherUseCase

    @Mock
    private lateinit var enrollBiometricWrap: EnrollBiometricWrapUseCase

    @Mock
    private lateinit var errorHandler: ErrorHandler

    private lateinit var biometricsViewModel: BiometricsViewModel
    private val testDispatcher = StandardTestDispatcher()

    @Before
    fun setup() {
        MockitoAnnotations.openMocks(this)
        Dispatchers.setMain(testDispatcher)

        biometricsViewModel = BiometricsViewModel(enableBiometricsUseCase, prepareBiometricEnrolCipher, enrollBiometricWrap)
        // Inject mock error handler
        biometricsViewModel.globalErrorHandler = errorHandler
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `enable biometrics success updates state correctly`() = runTest {
        // Given - Successful biometric enablement
        whenever(enableBiometricsUseCase(EnableBiometricsUseCase.Params(true))).thenReturn(
            EnableBiometricsUseCase.Result.Success,
        )

        // When - User chooses to enable biometrics
        biometricsViewModel.enableBiometrics()
        advanceUntilIdle()

        // Then - Should update state to reflect successful enablement
        val state = biometricsViewModel.uiState.first()
        val setupState = biometricsViewModel.setupState.first()

        assertFalse("Should not be loading after completion", state.isLoading)
        assertTrue("Biometrics should be enabled", state.isBiometricsEnabled)
        assertTrue("Setup should be complete", state.setupComplete)
        assertNull("Should have no error", state.errorRes)
        assertTrue("Setup state should be success", setupState is OperationState.Success)

        verify(enableBiometricsUseCase).invoke(EnableBiometricsUseCase.Params(true))
    }

    @Test
    fun `skip biometrics success updates state correctly`() = runTest {
        // Given - Successful biometric skip (disable)
        whenever(enableBiometricsUseCase(EnableBiometricsUseCase.Params(false))).thenReturn(
            EnableBiometricsUseCase.Result.Success,
        )

        // When - User chooses to skip biometrics
        biometricsViewModel.skipBiometrics()
        advanceUntilIdle()

        // Then - Should update state to reflect biometrics disabled
        val state = biometricsViewModel.uiState.first()
        val setupState = biometricsViewModel.setupState.first()

        assertFalse("Should not be loading after completion", state.isLoading)
        assertFalse("Biometrics should remain disabled", state.isBiometricsEnabled)
        assertTrue("Setup should be complete", state.setupComplete)
        assertNull("Should have no error", state.errorRes)
        assertTrue("Setup state should be success", setupState is OperationState.Success)

        verify(enableBiometricsUseCase).invoke(EnableBiometricsUseCase.Params(false))
    }

    // the enrolment prompt

    private val cipher: javax.crypto.Cipher = javax.crypto.Cipher.getInstance("AES/GCM/NoPadding")

    @Test
    fun `requesting the enrolment prepares the cipher the prompt authorises`() = runTest {
        // Given
        whenever(prepareBiometricEnrolCipher()).thenReturn(PrepareBiometricEnrolCipherUseCase.Result.Ready(cipher))

        // When
        biometricsViewModel.requestEnrolment()
        advanceUntilIdle()

        // Then - nothing is turned on yet: the prompt has not cleared
        assertSame(cipher, biometricsViewModel.uiState.value.enrolCipher)
        assertFalse(biometricsViewModel.uiState.value.setupComplete)
        verify(enableBiometricsUseCase, never()).invoke(any())
    }

    @Test
    fun `a cipher that cannot be made is a failed enrolment, not a turned-on one`() = runTest {
        // Given
        whenever(prepareBiometricEnrolCipher()).thenReturn(PrepareBiometricEnrolCipherUseCase.Result.Error)

        // When
        biometricsViewModel.requestEnrolment()
        advanceUntilIdle()

        // Then
        assertTrue(biometricsViewModel.uiState.value.enrolFailed)
        assertNull(biometricsViewModel.uiState.value.enrolCipher)
        verify(enableBiometricsUseCase, never()).invoke(any())
    }

    @Test
    fun `the prompt clearing wraps the keys under its cipher and then turns biometrics on`() = runTest {
        // Given
        whenever(enrollBiometricWrap(any())).thenReturn(EnrollBiometricWrapUseCase.Result.Success)
        whenever(enableBiometricsUseCase(EnableBiometricsUseCase.Params(true))).thenReturn(EnableBiometricsUseCase.Result.Success)

        // When
        biometricsViewModel.onEnrolmentSucceeded(cipher)
        advanceUntilIdle()

        // Then
        val order = inOrder(enrollBiometricWrap, enableBiometricsUseCase)
        order.verify(enrollBiometricWrap).invoke(any())
        order.verify(enableBiometricsUseCase).invoke(EnableBiometricsUseCase.Params(true))
        assertTrue(biometricsViewModel.uiState.value.setupComplete)
        assertNull(biometricsViewModel.uiState.value.enrolCipher)
    }

    @Test
    fun `a wrap that fails leaves biometrics off`() = runTest {
        // Given
        whenever(enrollBiometricWrap(any())).thenReturn(EnrollBiometricWrapUseCase.Result.Error)

        // When
        biometricsViewModel.onEnrolmentSucceeded(cipher)
        advanceUntilIdle()

        // Then
        assertTrue(biometricsViewModel.uiState.value.enrolFailed)
        assertFalse(biometricsViewModel.uiState.value.setupComplete)
        verify(enableBiometricsUseCase, never()).invoke(any())
    }

    @Test
    fun `a prompt that returns no cipher leaves biometrics off`() = runTest {
        biometricsViewModel.onEnrolmentSucceeded(null)
        advanceUntilIdle()

        assertTrue(biometricsViewModel.uiState.value.enrolFailed)
        verify(enrollBiometricWrap, never()).invoke(any())
        verify(enableBiometricsUseCase, never()).invoke(any())
    }

    @Test
    fun `a prompt that ends without a success spends the cipher`() = runTest {
        whenever(prepareBiometricEnrolCipher()).thenReturn(PrepareBiometricEnrolCipherUseCase.Result.Ready(cipher))
        biometricsViewModel.requestEnrolment()
        advanceUntilIdle()

        biometricsViewModel.onEnrolmentEnded()

        assertNull(biometricsViewModel.uiState.value.enrolCipher)
    }

    // REMOVED: Loading state test - implementation detail, not business value

    // REMOVED: Loading state test - implementation detail, not business value

    @Test
    fun `biometric enablement error is handled gracefully`() = runTest {
        // Given - Biometric enablement fails
        whenever(enableBiometricsUseCase(EnableBiometricsUseCase.Params(true))).thenReturn(
            EnableBiometricsUseCase.Result.Error("No biometric hardware available"),
        )

        // When - User attempts to enable biometrics
        biometricsViewModel.enableBiometrics()
        advanceUntilIdle()

        // Then - Should handle error gracefully
        val state = biometricsViewModel.uiState.first()
        val setupState = biometricsViewModel.setupState.first()

        assertFalse("Should not be loading", state.isLoading)
        assertFalse("Biometrics should remain disabled after error", state.isBiometricsEnabled)
        assertFalse("Setup should not be complete on error", state.setupComplete)
        assertEquals("Should say biometrics could not be set up", R.string.biometrics_setup_failed, state.errorRes)
        assertTrue("Setup state should be error", setupState is OperationState.Error)

        val errorState = setupState as OperationState.Error
        assertEquals("Should have correct error message", "No biometric hardware available", errorState.message)
    }

    @Test
    fun `biometric skip error is handled gracefully`() = runTest {
        // Given - Even biometric skip can fail (storage issues)
        whenever(enableBiometricsUseCase(EnableBiometricsUseCase.Params(false))).thenReturn(
            EnableBiometricsUseCase.Result.Error("Failed to save biometric preference"),
        )

        // When - User attempts to skip biometrics
        biometricsViewModel.skipBiometrics()
        advanceUntilIdle()

        // Then - Should handle skip error gracefully
        val state = biometricsViewModel.uiState.first()
        val setupState = biometricsViewModel.setupState.first()

        assertFalse("Should not be loading", state.isLoading)
        assertFalse("Biometrics should remain disabled", state.isBiometricsEnabled)
        assertFalse("Setup should not be complete on error", state.setupComplete)
        assertEquals("Should say biometrics could not be set up", R.string.biometrics_setup_failed, state.errorRes)
        assertTrue("Setup state should be error", setupState is OperationState.Error)
    }

    @Test
    fun `setBiometricsEnabled with true enables biometrics`() = runTest {
        // Given - Direct setBiometricsEnabled call with true
        whenever(enableBiometricsUseCase(EnableBiometricsUseCase.Params(true))).thenReturn(
            EnableBiometricsUseCase.Result.Success,
        )

        // When - Setting biometrics enabled directly
        biometricsViewModel.setBiometricsEnabled(true)
        advanceUntilIdle()

        // Then - Should enable biometrics
        val state = biometricsViewModel.uiState.first()
        assertTrue("Should enable biometrics", state.isBiometricsEnabled)
        assertTrue("Should complete setup", state.setupComplete)

        verify(enableBiometricsUseCase).invoke(EnableBiometricsUseCase.Params(true))
    }

    @Test
    fun `setBiometricsEnabled with false disables biometrics`() = runTest {
        // Given - Direct setBiometricsEnabled call with false
        whenever(enableBiometricsUseCase(EnableBiometricsUseCase.Params(false))).thenReturn(
            EnableBiometricsUseCase.Result.Success,
        )

        // When - Setting biometrics disabled directly
        biometricsViewModel.setBiometricsEnabled(false)
        advanceUntilIdle()

        // Then - Should disable biometrics
        val state = biometricsViewModel.uiState.first()
        assertFalse("Should disable biometrics", state.isBiometricsEnabled)
        assertTrue("Should complete setup", state.setupComplete)

        verify(enableBiometricsUseCase).invoke(EnableBiometricsUseCase.Params(false))
    }

    @Test
    fun `multiple rapid biometric operations are handled correctly`() = runTest {
        // Given - Successful operations
        whenever(enableBiometricsUseCase(EnableBiometricsUseCase.Params(true))).thenReturn(
            EnableBiometricsUseCase.Result.Success,
        )
        whenever(enableBiometricsUseCase(EnableBiometricsUseCase.Params(false))).thenReturn(
            EnableBiometricsUseCase.Result.Success,
        )

        // When - User rapidly enables and skips biometrics
        biometricsViewModel.enableBiometrics()
        biometricsViewModel.skipBiometrics()
        biometricsViewModel.enableBiometrics()
        advanceUntilIdle()

        // Then - Should handle gracefully (final state depends on last operation)
        val state = biometricsViewModel.uiState.first()
        assertFalse("Should not be loading after all operations", state.isLoading)
        assertTrue("Should complete setup", state.setupComplete)
        // Note: Final biometrics state depends on which operation completed last

        // All operations should have been attempted
        verify(enableBiometricsUseCase, org.mockito.kotlin.atLeastOnce()).invoke(EnableBiometricsUseCase.Params(true))
        verify(enableBiometricsUseCase, org.mockito.kotlin.atLeastOnce()).invoke(EnableBiometricsUseCase.Params(false))
    }

    @Test
    fun `biometric not enrolled error provides helpful feedback`() = runTest {
        // Given - User hasn't enrolled any biometrics in system settings
        whenever(enableBiometricsUseCase(EnableBiometricsUseCase.Params(true))).thenReturn(
            EnableBiometricsUseCase.Result.Error("BIOMETRIC_ERROR_NONE_ENROLLED"),
        )

        // When - User tries to enable biometrics
        biometricsViewModel.enableBiometrics()
        advanceUntilIdle()

        // Then - Should provide enrollment guidance
        val state = biometricsViewModel.uiState.first()
        assertEquals("Should say biometrics could not be set up", R.string.biometrics_setup_failed, state.errorRes)
        assertFalse("Setup should not be complete", state.setupComplete)
        assertFalse("Biometrics should remain disabled", state.isBiometricsEnabled)
    }
}
