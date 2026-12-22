package com.nyx.nyxchat.domain.transfer

import com.nyx.nyxchat.domain.chats.usecase.GetConversationsIncludingHiddenUseCase
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.model.Result
import com.nyx.nyxchat.domain.transfer.usecase.CloseOpenWhistlesUseCase
import com.nyx.nyxchat.domain.whistle.model.WhistleCloseReason
import com.nyx.nyxchat.domain.whistle.usecase.CloseWhistleUseCase
import com.nyx.nyxchat.ui.selection.selectionConversation
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify

/**
 * The close of the open whistles before the old phone is erased: it goes through the stream that
 * includes hidden conversations, so a hidden whistle is told the source left like any other.
 */
class CloseOpenWhistlesUseCaseTest {

    private val closeWhistle: CloseWhistleUseCase = mock {
        onBlocking { invoke(any(), any()) } doReturn Result.Success(Unit)
    }

    private fun useCase(vararg rows: com.nyx.nyxchat.domain.model.Conversation): CloseOpenWhistlesUseCase {
        val getConversations: GetConversationsIncludingHiddenUseCase = mock {
            onBlocking { invoke() } doReturn flowOf(rows.toList())
        }
        return CloseOpenWhistlesUseCase(getConversations, closeWhistle)
    }

    @Test
    fun `a hidden open whistle is closed with the others, and a closed or a chat one is left alone`() = runTest {
        val shown = selectionConversation("w-shown", type = ConversationType.WHISTLE)
        val hidden = selectionConversation("w-hidden", type = ConversationType.WHISTLE, hidden = true)
        val pending = selectionConversation("w-pending", type = ConversationType.WHISTLE, status = ConversationStatus.PENDING, hidden = true)
        val closed = selectionConversation("w-closed", type = ConversationType.WHISTLE, status = ConversationStatus.CLOSED, hidden = true)
        val chat = selectionConversation("chat", hidden = true)

        val count = useCase(shown, hidden, pending, closed, chat)()

        assertEquals(3, count)
        verify(closeWhistle).invoke("w-shown", WhistleCloseReason.SOURCE_LEFT)
        verify(closeWhistle).invoke("w-hidden", WhistleCloseReason.SOURCE_LEFT)
        verify(closeWhistle).invoke("w-pending", WhistleCloseReason.SOURCE_LEFT)
        verify(closeWhistle, never()).invoke(eq("w-closed"), any())
        verify(closeWhistle, never()).invoke(eq("chat"), any())
    }
}
