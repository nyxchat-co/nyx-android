package com.nyx.nyxchat.domain.conversation.usecase

import com.nyx.nyxchat.domain.control.usecase.OwePeerProfileUseCase
import com.nyx.nyxchat.domain.repository.MessageRepository
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify

class SetConversationBlockedUseCaseTest {
    private val messageRepository: MessageRepository = mock()
    private val owePeerProfile: OwePeerProfileUseCase = mock()
    private val useCase = SetConversationBlockedUseCase(messageRepository, owePeerProfile)

    @Test
    fun `unblocking owes the contact our name again, and blocking does not`() = runTest {
        useCase("chat-1", blocked = true)
        verify(owePeerProfile, never()).invoke("chat-1", false)

        useCase("chat-1", blocked = false)

        verify(messageRepository).setConversationBlocked("chat-1", false)
        verify(owePeerProfile).invoke("chat-1", false)
    }
}
