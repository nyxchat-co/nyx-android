package com.nyx.nyxchat.domain.control.handler

import com.nyx.nyxchat.domain.control.ChatDeleteCodec
import com.nyx.nyxchat.domain.control.ControlFrameSender
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.repository.ConversationLeftovers
import com.nyx.nyxchat.domain.repository.MessageDeletionRepository
import com.nyx.nyxchat.domain.repository.MessageRepository
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * `chat-delete`: only the proven sender's one direct chat is deleted, silently; anything that does not
 * resolve to it changes nothing, and a failure is rethrown for the inbound journal to run again.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class IncomingChatDeleteHandlerTest {

    private val sender: ControlFrameSender = mock()
    private val messages: MessageRepository = mock()
    private val deletion: MessageDeletionRepository = mock()
    private val handler = IncomingChatDeleteHandler(sender, messages, deletion, TestScope(UnconfinedTestDispatcher()))
    private val leftovers = ConversationLeftovers(blobIds = listOf("blob-1"), hadUnread = true)

    private fun frame(from: String = PEER) = ChatDeleteCodec.frameOf(from, OUR)

    private fun resolved(type: ConversationType, blocked: Boolean = false) = ControlFrameSender.Resolved(
        Conversation(
            id = CHAT,
            name = null,
            participants = emptyList(),
            lastMessage = null,
            unreadCount = 0,
            isPinned = false,
            createdAt = 0L,
            updatedAt = 0L,
            type = type,
            status = ConversationStatus.ACTIVE,
            avatarUrl = null,
            blocked = blocked,
        ),
        OUR,
    )

    @Test
    fun `should delete the direct chat of the proven sender with its blobs and notification`() = runTest {
        whenever(sender.resolve(PEER)).thenReturn(resolved(ConversationType.DIRECT))
        whenever(deletion.leftoversOf(CHAT)).thenReturn(leftovers)

        handler.handleMessage(frame())

        verify(messages).deleteConversation(CHAT, false)
        verify(deletion).clearLeftovers(CHAT, leftovers, true)
    }

    @Test
    fun `should delete the chat our other device deleted, blocked or not, as ours`() = runTest {
        whenever(sender.resolveOwn(OUR, CHAT)).thenReturn(resolved(ConversationType.DIRECT, blocked = true))
        whenever(deletion.leftoversOf(CHAT)).thenReturn(leftovers)

        handler.handleMessage(JSONObject(frame(from = OUR)).put("sync_conv", CHAT).toString())

        verify(messages).deleteConversation(CHAT, false)
        verify(messages, never()).updateConversationStatus(any(), any())
    }

    @Test
    fun `should close a blocked chat and keep its history`() = runTest {
        whenever(sender.resolve(PEER)).thenReturn(resolved(ConversationType.DIRECT, blocked = true))

        handler.handleMessage(frame())

        verify(messages).updateConversationStatus(CHAT, ConversationStatus.CLOSED)
        verify(messages, never()).deleteConversation(any(), any())
    }

    @Test
    fun `should change nothing for a group member, a whistle thread, an unknown or own DID and another type`() = runTest {
        val cases = listOf(
            ConversationType.GROUP to frame(),
            ConversationType.WHISTLE to frame(),
            null to frame(),
            null to frame(from = OUR),
        )
        for ((type, message) in cases) {
            whenever(sender.resolve(any())).thenReturn(type?.let(::resolved))

            handler.handleMessage(message)
        }
        handler.handleMessage(ChatDeleteCodec.frameOf(PEER, OUR).replace(ChatDeleteCodec.TYPE_CHAT_DELETE, "https://didcomm.org/navia/1.0/chat-timer"))
        handler.handleMessage("not json")

        verify(messages, never()).deleteConversation(any(), any())
        verify(deletion, never()).clearLeftovers(any(), any(), any())
    }

    @Test
    fun `should rethrow a database failure so the journal runs the frame again`() = runTest {
        whenever(sender.resolve(PEER)).thenReturn(resolved(ConversationType.DIRECT))
        whenever(deletion.leftoversOf(CHAT)).thenReturn(leftovers)
        whenever(messages.deleteConversation(any(), any())).thenThrow(IllegalStateException("disk"))

        assertThrows(IllegalStateException::class.java) { kotlinx.coroutines.runBlocking { handler.handleMessage(frame()) } }
    }

    private companion object {
        const val CHAT = "chat-1"
        const val PEER = "did:key:zPeer"
        const val OUR = "did:key:zOur"
    }
}
