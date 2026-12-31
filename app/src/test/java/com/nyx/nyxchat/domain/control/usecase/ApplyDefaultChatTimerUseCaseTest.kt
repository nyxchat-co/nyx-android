package com.nyx.nyxchat.domain.control.usecase

import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.repository.DefaultChatTimerRepository
import com.nyx.nyxchat.domain.repository.MessageRepository
import com.nyx.nyxchat.domain.repository.TimerChange
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

class ApplyDefaultChatTimerUseCaseTest {

    private val repository: DefaultChatTimerRepository = mock()
    private val setChatTimer: SetChatTimerUseCase = mock()
    private val messageRepository: MessageRepository = mock()
    private val useCase = ApplyDefaultChatTimerUseCase(repository, setChatTimer, messageRepository)

    private fun chat(rev: Long) = Conversation(
        id = "chat", name = null, participants = emptyList(), lastMessage = null, unreadCount = 0, isPinned = false,
        createdAt = 0, updatedAt = 0, type = ConversationType.DIRECT, status = ConversationStatus.ACTIVE, avatarUrl = null, disappearRev = rev,
    )

    @Test
    fun `a new chat takes the default through the chat's own timer change`() = runTest {
        whenever(repository.secs()).thenReturn(86_400)
        whenever(messageRepository.getConversationById("chat")).thenReturn(chat(rev = 0))
        whenever(setChatTimer("chat", 86_400)).thenReturn(TimerChange.CHANGED)

        useCase("chat")

        verify(setChatTimer).invoke("chat", 86_400)
    }

    @Test
    fun `with the default off nothing is set`() = runTest {
        whenever(repository.secs()).thenReturn(0)

        useCase("chat")

        verify(setChatTimer, never()).invoke(org.mockito.kotlin.any(), org.mockito.kotlin.any(), org.mockito.kotlin.any())
    }

    @Test
    fun `a chat whose timer was ever set is not new`() = runTest {
        whenever(repository.secs()).thenReturn(86_400)
        whenever(messageRepository.getConversationById("chat")).thenReturn(chat(rev = 1))

        useCase("chat")

        verify(setChatTimer, never()).invoke(org.mockito.kotlin.any(), org.mockito.kotlin.any(), org.mockito.kotlin.any())
    }

    @Test
    fun `a failing timer change does not fail the chat that was made`() = runTest {
        whenever(repository.secs()).thenReturn(3600)
        whenever(messageRepository.getConversationById("chat")).thenReturn(chat(rev = 0))
        whenever(setChatTimer("chat", 3600)).thenThrow(IllegalStateException("db"))

        useCase("chat")
    }
}
