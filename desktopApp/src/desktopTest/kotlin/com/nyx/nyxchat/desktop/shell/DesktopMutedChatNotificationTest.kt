package com.nyx.nyxchat.desktop.shell

import com.nyx.nyxchat.domain.chat.handler.IncomingChatMessageHandler
import com.nyx.nyxchat.domain.group.PendingGroupFrameBuffer
import com.nyx.nyxchat.domain.message.DeliveredReceiptQueue
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.repository.GroupRepository
import com.nyx.nyxchat.domain.repository.IncomingStore
import com.nyx.nyxchat.domain.repository.MessageRepository
import java.util.Locale
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.test.runTest
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever

class DesktopMutedChatNotificationTest {
    private class RecordingSink : NotificationSink {
        val shown = mutableListOf<Pair<Int, String>>()

        override fun show(id: Int, text: String) {
            shown += id to text
        }

        override fun cancel(id: Int) = Unit
    }

    private val sink = RecordingSink()
    private val messageRepository: MessageRepository = mock()
    private val notifier = DesktopIncomingNotifier(sink, { false }, { false }, { Locale.ENGLISH }, { 1_000L }, {})
    private val handler = IncomingChatMessageHandler(
        messageRepository = messageRepository,
        groupRepository = mock<GroupRepository>(),
        incomingNotifier = notifier,
        receipts = mock<DeliveredReceiptQueue>(),
        pendingFrames = mock<PendingGroupFrameBuffer>(),
    )

    private fun conversation(mutedUntil: Long?) = Conversation(
        id = "direct-1",
        name = "Chat",
        participants = emptyList(),
        lastMessage = null,
        unreadCount = 0,
        isPinned = false,
        createdAt = 0L,
        updatedAt = 0L,
        type = ConversationType.DIRECT,
        status = ConversationStatus.ACTIVE,
        avatarUrl = null,
        mutedUntil = mutedUntil,
    )

    private suspend fun receiveFrom(conversation: Conversation) {
        whenever(messageRepository.saveIncomingMessage(any())).thenReturn(IncomingStore.STORED)
        whenever(messageRepository.isTombstoned(any(), any())).thenReturn(false)
        whenever(messageRepository.findConversationByParticipantDid(PEER)).thenReturn(conversation)
        handler.handleMessage("""{"id":"m1","type":"https://example.org/protocols/basic/1.0/message","from":"$PEER","body":"hi"}""")
    }

    @Test
    fun `a message in a muted chat is stored and posts no desktop notification`() = runTest {
        receiveFrom(conversation(mutedUntil = Long.MAX_VALUE))

        assertEquals(emptyList(), sink.shown)
    }

    @Test
    fun `a message in a chat that is not muted posts one`() = runTest {
        receiveFrom(conversation(mutedUntil = null))

        assertEquals(listOf(1001 to "New message"), sink.shown)
    }

    private companion object {
        const val PEER = "did:key:zPeerPairwise00000000"
    }
}
