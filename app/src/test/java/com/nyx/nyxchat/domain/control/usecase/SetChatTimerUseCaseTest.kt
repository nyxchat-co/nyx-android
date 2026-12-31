package com.nyx.nyxchat.domain.control.usecase

import com.nyx.nyxchat.domain.repository.ControlFlushSummary
import com.nyx.nyxchat.domain.repository.ControlOutboxRepository
import com.nyx.nyxchat.domain.repository.FlushCause
import com.nyx.nyxchat.domain.repository.TimerChange
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.argThat
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

class SetChatTimerUseCaseTest {

    private val repository: ControlOutboxRepository = mock()
    private val dispatcher = StandardTestDispatcher()
    private val appScope = CoroutineScope(Job() + dispatcher)
    private val useCase = SetChatTimerUseCase(repository, FlushControlOutboxUseCase(repository), appScope)

    @Test
    fun `should flush in the application scope so leaving the chat does not cancel the send`() = runTest {
        whenever(repository.setChatTimer("c1", 300)).thenReturn(TimerChange.CHANGED)
        whenever(repository.flush(anyOrNull())).thenReturn(ControlFlushSummary(sent = 1, dropped = 0, owed = 0))

        val change = useCase("c1", 300)
        // The call is over, as the chat's scope is when the user leaves; the send is the application's
        verify(repository, never()).flush(anyOrNull())
        dispatcher.scheduler.advanceUntilIdle()

        assertEquals(TimerChange.CHANGED, change)
        // The person set it, so it may dial that chat's link
        verify(repository).flush(argThat { this is FlushCause.Chat && conversationId == "c1" })
    }

    @Test
    fun `should not flush for a change that changed nothing`() = runTest {
        whenever(repository.setChatTimer("c1", 300)).thenReturn(TimerChange.UNCHANGED)

        useCase("c1", 300)
        dispatcher.scheduler.advanceUntilIdle()

        verify(repository, never()).flush(anyOrNull())
    }
}
