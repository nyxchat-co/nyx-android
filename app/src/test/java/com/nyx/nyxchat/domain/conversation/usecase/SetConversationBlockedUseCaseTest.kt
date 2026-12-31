package com.nyx.nyxchat.domain.conversation.usecase

import org.mockito.kotlin.inOrder
import com.nyx.nyxchat.domain.sync.SentSync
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
    private val sync: SentSync = mock()
    private val useCase = SetConversationBlockedUseCase(messageRepository, owePeerProfile, sync)

    @Test
    fun `a block goes to the other devices behind its own chat's trigger`() = runTest {
        useCase("chat-1", blocked = true)

        inOrder(sync) {
            verify(sync).conversationsChanged(listOf("chat-1"))
            verify(sync).flushChat("chat-1")
        }
    }

    @Test
    fun `unblocking owes the contact our name again, and blocking does not`() = runTest {
        useCase("chat-1", blocked = true)
        verify(owePeerProfile, never()).invoke("chat-1", false)

        useCase("chat-1", blocked = false)

        verify(messageRepository).setConversationBlocked("chat-1", false)
        verify(owePeerProfile).invoke("chat-1", false)
    }
}
