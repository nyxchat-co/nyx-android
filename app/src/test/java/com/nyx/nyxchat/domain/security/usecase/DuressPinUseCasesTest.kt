package com.nyx.nyxchat.domain.security.usecase

import com.nyx.nyxchat.domain.repository.DuressPinChange
import com.nyx.nyxchat.domain.repository.SecurityRepository
import com.nyx.nyxchat.util.MainDispatcherRule
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

/**
 * The use cases of the duress PIN: the cheap checks that stop a PIN that cannot be right before it
 * costs an attempt, the mapping of what the repository says, and no PIN in any text.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class DuressPinUseCasesTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val repository: SecurityRepository = mock()
    private val set = SetDuressPinUseCase(repository)
    private val clear = ClearDuressPinUseCase(repository)
    private val status = GetDuressPinStatusUseCase(repository)

    @Test
    fun `should set the duress PIN and report success`() = runTest {
        whenever(repository.setDuressPin(CURRENT, DURESS)).thenReturn(DuressPinChange.DONE)

        assertEquals(SetDuressPinUseCase.Result.Success, set(SetDuressPinUseCase.Params(CURRENT, DURESS)))
    }

    @Test
    fun `should not reach the repository for a PIN the policy refuses`() = runTest {
        listOf("1234", "1234567", "letters", "      ", "abc\ndef").forEach { bad ->
            assertEquals(SetDuressPinUseCase.Result.InvalidPin, set(SetDuressPinUseCase.Params(CURRENT, bad)))
        }
        verify(repository, never()).setDuressPin(any(), any())
    }

    @Test
    fun `should not reach the repository for a duress PIN equal to the current PIN`() = runTest {
        assertEquals(SetDuressPinUseCase.Result.SameAsPin, set(SetDuressPinUseCase.Params(CURRENT, CURRENT)))
        verify(repository, never()).setDuressPin(any(), any())
    }

    @Test
    fun `should map what the repository says`() = runTest {
        whenever(repository.setDuressPin(CURRENT, DURESS))
            .thenReturn(DuressPinChange.INCORRECT_CURRENT, DuressPinChange.SAME_AS_PIN, DuressPinChange.INVALID)

        assertEquals(SetDuressPinUseCase.Result.IncorrectCurrentPin, set(SetDuressPinUseCase.Params(CURRENT, DURESS)))
        assertEquals(SetDuressPinUseCase.Result.SameAsPin, set(SetDuressPinUseCase.Params(CURRENT, DURESS)))
        assertEquals(SetDuressPinUseCase.Result.InvalidPin, set(SetDuressPinUseCase.Params(CURRENT, DURESS)))
    }

    @Test
    fun `should answer a failure without its message when the repository throws`() = runTest {
        whenever(repository.setDuressPin(any(), any())).thenThrow(IllegalStateException("secret 111222"))

        val result = set(SetDuressPinUseCase.Params(CURRENT, DURESS))

        assertTrue(result is SetDuressPinUseCase.Result.Error)
        assertFalse((result as SetDuressPinUseCase.Result.Error).message.contains("111222"))
    }

    @Test
    fun `should turn the duress PIN off and map the answers`() = runTest {
        whenever(repository.clearDuressPin(CURRENT)).thenReturn(DuressPinChange.DONE, DuressPinChange.INCORRECT_CURRENT, DuressPinChange.SAME_AS_PIN)

        assertEquals(ClearDuressPinUseCase.Result.Success, clear(ClearDuressPinUseCase.Params(CURRENT)))
        assertEquals(ClearDuressPinUseCase.Result.IncorrectCurrentPin, clear(ClearDuressPinUseCase.Params(CURRENT)))
        assertTrue(clear(ClearDuressPinUseCase.Params(CURRENT)) is ClearDuressPinUseCase.Result.Error)
    }

    @Test
    fun `should answer a failure when turning off throws`() = runTest {
        whenever(repository.clearDuressPin(any())).thenThrow(IllegalStateException("keystore"))

        assertTrue(clear(ClearDuressPinUseCase.Params(CURRENT)) is ClearDuressPinUseCase.Result.Error)
    }

    @Test
    fun `should read whether a duress PIN is set`() = runTest {
        whenever(repository.isDuressPinSet()).thenReturn(true)

        assertTrue(status())
    }

    @Test
    fun `the parameters' text carries no PIN`() {
        val set = SetDuressPinUseCase.Params("hunter2hunter2", "swordfish99").toString()
        val clear = ClearDuressPinUseCase.Params("hunter2hunter2").toString()

        assertTrue(!set.contains("hunter2") && !set.contains("swordfish"))
        assertTrue(!clear.contains("hunter2"))
    }

    private companion object {
        const val CURRENT = "123456"
        const val DURESS = "111222"
    }
}
