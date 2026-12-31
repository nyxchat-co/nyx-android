package com.nyx.nyxchat.domain.chat.usecase

import com.nyx.nyxchat.domain.chat.EditOutcome
import com.nyx.nyxchat.domain.chat.ReactionOutcome
import com.nyx.nyxchat.domain.chat.ReactionUsage
import com.nyx.nyxchat.domain.control.usecase.FlushControlOutboxUseCase
import com.nyx.nyxchat.domain.repository.ControlOutboxRepository
import com.nyx.nyxchat.domain.repository.FlushCause
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.argThat
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

/** The two writes, which flush the control outbox in the application scope unless they were refused. */
@OptIn(ExperimentalCoroutinesApi::class)
class ReactionAndEditUseCasesTest {

    private val repository: ControlOutboxRepository = mock()
    private val usage: ReactionUsage = mock()
    private val flush: FlushControlOutboxUseCase = mock()

    private fun TestScope.react() = ReactToMessageUseCase(repository, usage, flush, backgroundScope)
    private fun TestScope.edit() = EditMessageUseCase(repository, flush, backgroundScope)

    @Test
    fun `should flush after a reaction was set or taken back`() = runTest(StandardTestDispatcher()) {
        whenever(repository.react("m", "x")).thenReturn(ReactionOutcome.SET)
        whenever(repository.react("n", "x")).thenReturn(ReactionOutcome.REMOVED)

        assertEquals(ReactionOutcome.SET, react().invoke("m", "x"))
        assertEquals(ReactionOutcome.REMOVED, react().invoke("n", "x"))
        runCurrent()

        verify(flush).invoke(argThat { this is FlushCause.Message && messageId == "m" })
        verify(flush).invoke(argThat { this is FlushCause.Message && messageId == "n" })
    }

    @Test
    fun `should count only a reaction that was set`() = runTest(StandardTestDispatcher()) {
        whenever(repository.react("m", "x")).thenReturn(ReactionOutcome.SET)
        whenever(repository.react("n", "y")).thenReturn(ReactionOutcome.REMOVED)

        react().invoke("m", "x")
        react().invoke("n", "y")

        verify(usage).record(eq("x"), any())
        verify(usage, never()).record(eq("y"), any())
    }

    @Test
    fun `should not flush after a refused reaction`() = runTest(StandardTestDispatcher()) {
        whenever(repository.react(any(), any())).thenReturn(ReactionOutcome.REFUSED)

        assertEquals(ReactionOutcome.REFUSED, react().invoke("m", "x"))
        runCurrent()

        verify(flush, never()).invoke(anyOrNull())
    }

    @Test
    fun `should flush after an edit and after nothing else`() = runTest(StandardTestDispatcher()) {
        whenever(repository.editMessage("a", "t", null)).thenReturn(EditOutcome.EDITED)
        whenever(repository.editMessage("b", "t", null)).thenReturn(EditOutcome.UNCHANGED)
        whenever(repository.editMessage("c", "t", null)).thenReturn(EditOutcome.INVALID)
        whenever(repository.editMessage("d", "t", null)).thenReturn(EditOutcome.REFUSED)

        assertEquals(EditOutcome.EDITED, edit().invoke("a", "t", null))
        runCurrent()
        verify(flush).invoke(argThat { this is FlushCause.Message && messageId == "a" })
        for (id in listOf("b", "c", "d")) edit().invoke(id, "t", null)
        runCurrent()

        verify(flush, org.mockito.kotlin.times(1)).invoke(anyOrNull())
    }
}
