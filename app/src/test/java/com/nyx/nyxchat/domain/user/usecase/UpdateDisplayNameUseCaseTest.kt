package com.nyx.nyxchat.domain.user.usecase

import com.nyx.nyxchat.domain.control.usecase.FlushControlOutboxUseCase
import com.nyx.nyxchat.domain.repository.ControlOutboxRepository
import com.nyx.nyxchat.util.MainDispatcherRule
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

/**
 * Every branch of [UpdateDisplayNameUseCase].
 *
 * The interesting case is the non-ASCII one: validation deliberately matches onboarding's rule
 * rather than `ValidationRules.validateDisplayName`, whose ASCII-only pattern would lock a name
 * created at setup out of ever being edited.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class UpdateDisplayNameUseCaseTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val controlOutbox: ControlOutboxRepository = mock()
    private val flush: FlushControlOutboxUseCase = mock()
    private val useCase = UpdateDisplayNameUseCase(controlOutbox, flush, TestScope(UnconfinedTestDispatcher()))

    @Test
    fun `should store the trimmed name and send it when it is valid`() = runTest {
        whenever(controlOutbox.setDisplayName(any())).thenReturn(true)

        val result = useCase(UpdateDisplayNameUseCase.Params("  Mark Anderson  "))

        assertEquals(UpdateDisplayNameUseCase.Result.Success, result)
        verify(controlOutbox).setDisplayName("Mark Anderson")
        verify(flush).invoke()
    }

    @Test
    fun `should accept a non-ASCII name and a name exactly at the cap`() = runTest {
        whenever(controlOutbox.setDisplayName(any())).thenReturn(true)
        val atLimit = "a".repeat(UpdateDisplayNameUseCase.MAX_LENGTH)

        for (name in listOf("José Álvarez", atLimit)) {
            assertEquals(name, UpdateDisplayNameUseCase.Result.Success, useCase(UpdateDisplayNameUseCase.Params(name)))
            verify(controlOutbox).setDisplayName(name)
        }
    }

    @Test
    fun `should reject a blank name and one over the cap without touching the repository`() = runTest {
        val tooLong = "a".repeat(UpdateDisplayNameUseCase.MAX_LENGTH + 1)

        assertEquals(UpdateDisplayNameUseCase.Result.Invalid(UpdateDisplayNameUseCase.Result.Reason.EMPTY), useCase(UpdateDisplayNameUseCase.Params("   ")))
        assertEquals(UpdateDisplayNameUseCase.Result.Invalid(UpdateDisplayNameUseCase.Result.Reason.TOO_LONG), useCase(UpdateDisplayNameUseCase.Params(tooLong)))

        verify(controlOutbox, never()).setDisplayName(any())
        verify(flush, never()).invoke()
    }

    @Test
    fun `should return Error and send nothing when the revision cannot move on or the repository throws`() = runTest {
        whenever(controlOutbox.setDisplayName("Refused")).thenReturn(false)
        whenever(controlOutbox.setDisplayName("Broken")).thenThrow(RuntimeException("disk full"))

        assertEquals(UpdateDisplayNameUseCase.Result.Error("The name can no longer be revised"), useCase(UpdateDisplayNameUseCase.Params("Refused")))
        assertEquals(UpdateDisplayNameUseCase.Result.Error("disk full"), useCase(UpdateDisplayNameUseCase.Params("Broken")))

        verify(flush, never()).invoke()
    }
}
