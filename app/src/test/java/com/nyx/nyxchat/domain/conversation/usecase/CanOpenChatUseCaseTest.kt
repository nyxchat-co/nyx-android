package com.nyx.nyxchat.domain.conversation.usecase

import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.repository.MessageRepository
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever

class CanOpenChatUseCaseTest {

    private val messages: MessageRepository = mock()

    @Test
    fun `should open only a chat that exists, is visible, is not blocked and is a direct chat or a group`() = runTest {
        val direct = Conversation.noteToSelf(id = "direct").copy(type = ConversationType.DIRECT)
        whenever(messages.getConversationById("direct")).thenReturn(direct)
        whenever(messages.getConversationById("group")).thenReturn(direct.copy(id = "group", type = ConversationType.GROUP))
        whenever(messages.getConversationById("hidden")).thenReturn(direct.copy(id = "hidden", isHidden = true))
        whenever(messages.getConversationById("whistle")).thenReturn(direct.copy(id = "whistle", type = ConversationType.WHISTLE))
        whenever(messages.getConversationById("blocked")).thenReturn(direct.copy(id = "blocked", blocked = true))
        val canOpen = CanOpenChatUseCase(messages)

        assertEquals(listOf(true, true, false, false, false, false), listOf("direct", "group", "hidden", "whistle", "blocked", "gone").map { canOpen(it) })
    }
}
