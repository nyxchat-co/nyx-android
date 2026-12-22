package com.nyx.nyxchat.domain.security.usecase

import com.nyx.nyxchat.domain.repository.PinChange
import com.nyx.nyxchat.domain.repository.SecurityRepository
import com.nyx.nyxchat.util.MainDispatcherRule
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

/**
 * Every branch of [ChangePinUseCase].
 *
 * The branches that matter most are the ones that must NOT reach storage: a malformed new PIN,
 * a new PIN identical to the current one, and a current PIN that no longer verifies.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ChangePinUseCaseTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val securityRepository: SecurityRepository = mock()
    private val useCase = ChangePinUseCase(securityRepository)

    private companion object {
        const val CURRENT = "111111"
        const val NEW = "222222"
    }

    @Test
    fun `should return Success when the current PIN verifies and the new one is stored`() = runTest {
        // Given
        whenever(securityRepository.updatePin(CURRENT, NEW)).thenReturn(PinChange.CHANGED)

        // When
        val result = useCase(ChangePinUseCase.Params(currentPin = CURRENT, newPin = NEW))

        // Then
        assertEquals(ChangePinUseCase.Result.Success(duressPinCleared = false), result)
        verify(securityRepository).updatePin(eq(CURRENT), eq(NEW))
    }

    @Test
    fun `should say a duress PIN was turned off when the PIN change cleared one`() = runTest {
        whenever(securityRepository.updatePin(CURRENT, NEW)).thenReturn(PinChange.CHANGED_DURESS_PIN_CLEARED)

        val result = useCase(ChangePinUseCase.Params(currentPin = CURRENT, newPin = NEW))

        assertEquals(ChangePinUseCase.Result.Success(duressPinCleared = true), result)
    }

    @Test
    fun `should return IncorrectCurrentPin when the repository rejects the current PIN`() = runTest {
        // Given
        whenever(securityRepository.updatePin(any(), any())).thenReturn(PinChange.INCORRECT_CURRENT)

        // When
        val result = useCase(ChangePinUseCase.Params(currentPin = "999999", newPin = NEW))

        // Then
        assertEquals(ChangePinUseCase.Result.IncorrectCurrentPin, result)
    }

    @Test
    fun `should reject a new PIN that is not six digits without touching storage`() = runTest {
        listOf("1234", "1234567", "12a456", "      ").forEach { bad ->
            assertEquals(ChangePinUseCase.Result.InvalidNewPin, useCase(ChangePinUseCase.Params(currentPin = CURRENT, newPin = bad)))
        }
        verify(securityRepository, never()).updatePin(any(), any())
    }

    @Test
    fun `the parameters' text carries neither PIN`() {
        val text = ChangePinUseCase.Params(currentPin = "hunter2hunter2", newPin = "swordfish99").toString()

        assertTrue(!text.contains("hunter2") && !text.contains("swordfish"))
    }

    @Test
    fun `should reject a new PIN identical to the current one`() = runTest {
        // When
        val result = useCase(ChangePinUseCase.Params(currentPin = CURRENT, newPin = CURRENT))

        // Then rewriting the same secret is a no-op the user would read as a successful change
        assertEquals(ChangePinUseCase.Result.SameAsCurrentPin, result)
        verify(securityRepository, never()).updatePin(any(), any())
    }

    @Test
    fun `should return a generic Error that leaks nothing when the repository throws`() = runTest {
        // Given a failure whose message could carry the entered digits or key material
        whenever(securityRepository.updatePin(any(), any()))
            .thenThrow(RuntimeException("keystore failure for pin $CURRENT"))

        // When
        val result = useCase(ChangePinUseCase.Params(currentPin = CURRENT, newPin = NEW))

        // Then the PIN never reaches the message that ends up on screen or in a log
        val error = result as ChangePinUseCase.Result.Error
        assertEquals("Failed to change the PIN", error.message)
    }
}
