package com.nyx.nyxchat.domain.chat.usecase

import com.nyx.nyxchat.constants.AppConstants
import com.nyx.nyxchat.domain.attachment.repository.AttachmentTransferRepository
import com.nyx.nyxchat.domain.attachment.repository.ForwardAttachmentRepository
import com.nyx.nyxchat.domain.chat.ForwardRules
import com.nyx.nyxchat.domain.model.AppError
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.model.Message
import com.nyx.nyxchat.domain.model.MessageStatus
import com.nyx.nyxchat.domain.model.MessageType
import com.nyx.nyxchat.domain.model.Participant
import com.nyx.nyxchat.domain.model.ParticipantRole
import com.nyx.nyxchat.domain.notification.usecase.RequestNotificationPermissionUseCase
import com.nyx.nyxchat.domain.repository.GroupRepository
import com.nyx.nyxchat.domain.repository.MessageRepository
import com.nyx.nyxchat.domain.whistle.ChatSpacing
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.doSuspendableAnswer
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.whenever
import kotlin.random.Random

/**
 * [ForwardMessagesUseCase]: what is refused before anything is sent, and what each chat gets: new
 * messages of ours under new ids, in the order they were sent, with the target's own DID, no
 * reference to the source, attachments made again from a copy, and the comment last.
 */
class ForwardMessagesUseCaseTest {

    private companion object {
        const val SOURCE = "source"
        const val DIRECT = "direct-1"
        const val GROUP = "group-1"
        const val WHISTLE = "whistle-1"
        const val NOTE = "note-1"
        const val OUR_SOURCE = "did:key:zOurSource"
        const val OUR_DIRECT = "did:key:zOurDirect"
        const val OUR_GROUP = "did:key:zOurGroup"
        const val PEER = "did:key:zPeer"
    }

    private val messages: MessageRepository = mock()
    private val groups: GroupRepository = mock()
    private val sendMessage: SendMessageUseCase = mock()
    private val forwardAttachments: ForwardAttachmentRepository = mock()
    private val transfers: AttachmentTransferRepository = mock()
    private val permission: RequestNotificationPermissionUseCase = mock()
    private val useCase = ForwardMessagesUseCase(messages, groups, sendMessage, forwardAttachments, transfers, permission, CoroutineScope(Dispatchers.Unconfined), ChatSpacing({ false }, Random(1)))

    private val stored = mutableMapOf<String, Message>()

    private fun conversation(id: String, type: ConversationType, status: ConversationStatus = ConversationStatus.ACTIVE, ours: String? = OUR_DIRECT) = Conversation(
        id = id,
        name = null,
        participants = listOfNotNull(
            Participant(PEER, "Peer", null, ParticipantRole.MEMBER, 0L, isCurrentUser = false).takeIf { type == ConversationType.DIRECT },
            ours?.let { Participant(it, "Me", null, ParticipantRole.MEMBER, 0L, isCurrentUser = true) },
        ),
        lastMessage = null,
        unreadCount = 0,
        isPinned = false,
        createdAt = 0,
        updatedAt = 0,
        type = type,
        status = status,
        avatarUrl = null,
    )

    private fun message(
        id: String,
        content: String = "text $id",
        timestamp: Long = 100,
        type: MessageType = MessageType.TEXT,
        conversationId: String = SOURCE,
        viewOnce: Boolean = false,
    ) = Message(
        id = id,
        conversationId = conversationId,
        senderId = OUR_SOURCE,
        content = content,
        timestamp = timestamp,
        status = MessageStatus.DELIVERED,
        type = type,
        viewOnce = viewOnce,
    ).also { stored[id] = it }

    @Before
    fun setUp() = runTest {
        whenever(messages.getConversationById(SOURCE)).thenReturn(conversation(SOURCE, ConversationType.DIRECT, ours = OUR_SOURCE))
        whenever(messages.getConversationById(DIRECT)).thenReturn(conversation(DIRECT, ConversationType.DIRECT))
        whenever(messages.getConversationById(GROUP)).thenReturn(conversation(GROUP, ConversationType.GROUP, ours = null))
        whenever(messages.getConversationById(WHISTLE)).thenReturn(conversation(WHISTLE, ConversationType.WHISTLE))
        whenever(messages.getConversationById(NOTE)).thenReturn(conversation(NOTE, ConversationType.NOTE_TO_SELF, ours = "note-to-self-me"))
        whenever(groups.getOurGroupDid(GROUP)).thenReturn(OUR_GROUP)
        whenever(messages.getMessage(any())).thenAnswer { stored[it.getArgument<String>(0)] }
        whenever(sendMessage.store(any())).thenAnswer {
            val params = it.getArgument<SendMessageParams>(0)
            val id = "new-${asked.size}"
            asked[id] = params
            message(id, conversationId = params.conversationId)
        }
        whenever(sendMessage.send(any())).thenAnswer {
            sent.add(asked.getValue(it.getArgument(0)))
            Unit
        }
        whenever(forwardAttachments.isForwardable(any())).thenReturn(true)
        whenever(forwardAttachments.createForward(any(), any())).thenAnswer { it.getArgument<Message>(0) }
    }

    private suspend fun forward(ids: List<String>, targets: List<String>, comment: String? = null) = useCase(ForwardParams(SOURCE, ids, targets, comment))

    private fun refusal(block: suspend () -> Unit): AppError.ValidationError = assertThrows(AppError.ValidationError::class.java) { kotlinx.coroutines.runBlocking { block() } }

    private val asked = mutableMapOf<String, SendMessageParams>()
    private val sent = mutableListOf<SendMessageParams>()

    private fun sentTo(conversation: String): List<SendMessageParams> = sent.filter { it.conversationId == conversation }

    @Test
    fun `should start each chat a gap after the one before at the maximum level`() = runTest {
        val spaced = ForwardMessagesUseCase(messages, groups, sendMessage, forwardAttachments, transfers, permission, CoroutineScope(UnconfinedTestDispatcher(testScheduler)), ChatSpacing({ true }, Random(1)))
        message("m1")

        spaced(ForwardParams(SOURCE, listOf("m1"), listOf(DIRECT, GROUP), null))
        advanceTimeBy(AppConstants.Mailbox.CATCH_UP_GAP_MIN_MS - 1)
        assertEquals(listOf(1, 0), listOf(sentTo(DIRECT).size, sentTo(GROUP).size))

        advanceTimeBy(AppConstants.Mailbox.CATCH_UP_GAP_MAX_MS)
        runCurrent()
        assertEquals(listOf(1, 1), listOf(sentTo(DIRECT).size, sentTo(GROUP).size))
    }

    private fun TestScope.forwardAt(spacing: ChatSpacing) = ForwardMessagesUseCase(messages, groups, sendMessage, forwardAttachments, transfers, permission, CoroutineScope(UnconfinedTestDispatcher(testScheduler)), spacing)

    @Test
    fun `should hold a chat on a mailbox a gap behind a chat of the main account in the same forward`() = runTest {
        message("m1")

        forwardAt(ChatSpacing({ true }, Random(1)) { it == OUR_GROUP })(ForwardParams(SOURCE, listOf("m1"), listOf(GROUP, DIRECT), null))
        assertEquals(listOf(1, 0), listOf(sentTo(DIRECT).size, sentTo(GROUP).size))

        advanceTimeBy(AppConstants.Mailbox.CATCH_UP_GAP_MAX_MS)
        runCurrent()
        assertEquals(listOf(1, 1), listOf(sentTo(DIRECT).size, sentTo(GROUP).size))
    }

    @Test
    fun `should count the next chat's gap from when the turn before it ran`() = runTest {
        message("m1")
        val gate = CompletableDeferred<Unit>()
        whenever(sendMessage.send(any())).doSuspendableAnswer {
            val params = asked.getValue(it.getArgument(0))
            if (params.conversationId == DIRECT) gate.await()
            sent.add(params)
            Unit
        }

        forwardAt(ChatSpacing({ true }, Random(1)))(ForwardParams(SOURCE, listOf("m1"), listOf(DIRECT, GROUP), null))
        advanceTimeBy(2 * AppConstants.Mailbox.CATCH_UP_GAP_MAX_MS)
        runCurrent()
        assertEquals(0, sentTo(GROUP).size)

        gate.complete(Unit)
        advanceTimeBy(AppConstants.Mailbox.CATCH_UP_GAP_MAX_MS)
        runCurrent()
        assertEquals(1, sentTo(GROUP).size)
    }

    // what goes

    @Test
    fun `should send each text to each chat as ours under the DID of that chat, in the order they were sent`() = runTest {
        message("late", timestamp = 300)
        message("early", timestamp = 100)

        val result = forward(listOf("late", "early"), listOf(DIRECT, GROUP))

        assertEquals(ForwardResult(targets = 2, refusedTargets = 0), result)
        assertEquals(listOf("text early", "text late"), sentTo(DIRECT).map { it.content })
        assertEquals(listOf(OUR_DIRECT), sentTo(DIRECT).map { it.senderId }.distinct())
        assertEquals(listOf("text early", "text late"), sentTo(GROUP).map { it.content })
        assertEquals(listOf(OUR_GROUP), sentTo(GROUP).map { it.senderId }.distinct())
    }

    @Test
    fun `should carry no reference to the source and no preview`() = runTest {
        message("m1")

        forward(listOf("m1"), listOf(DIRECT))

        val params = sentTo(DIRECT).single()
        assertEquals(null, params.replyTo)
        assertEquals(null, params.linkPreview)
    }

    @Test
    fun `should strip the mentions of a forwarded text`() = runTest {
        stored["m1"] = message("m1", content = "hi @Bob").copy(mentions = listOf(com.nyx.nyxchat.domain.model.Mention(3, 4, "did:key:zBob")))

        forward(listOf("m1"), listOf(GROUP))

        assertEquals(emptyList<com.nyx.nyxchat.domain.model.Mention>(), sentTo(GROUP).single().mentions)
    }

    @Test
    fun `should send the comment after the forwarded messages, and none when it is blank`() = runTest {
        message("m1")

        forward(listOf("m1"), listOf(DIRECT), comment = "  look at this  ")
        forward(listOf("m1"), listOf(GROUP), comment = "   ")

        assertEquals(listOf("text m1", "look at this"), sentTo(DIRECT).map { it.content })
        assertEquals(listOf("text m1"), sentTo(GROUP).map { it.content })
    }

    @Test
    fun `should make an attachment message again under a new id, from a copy, and hand it to the transfer layer`() = runTest {
        message("photo", content = "caption", type = MessageType.IMAGE)

        forward(listOf("photo"), listOf(DIRECT))

        val draft = argumentCaptor<Message>()
        verify(forwardAttachments).createForward(draft.capture(), eq("photo"))
        val made = draft.firstValue
        assertNotEquals("photo", made.id)
        assertEquals(made.id, made.wireId)
        assertEquals(DIRECT, made.conversationId)
        assertEquals(OUR_DIRECT, made.senderId)
        assertEquals("caption", made.content)
        assertEquals(MessageType.IMAGE, made.type)
        assertEquals(MessageStatus.SENDING, made.status)
        assertFalse(made.viewOnce)
        assertEquals(null, made.replyTo)
        verify(transfers).enqueueSend(made.id)
    }

    @Test
    fun `should give every chat an attachment message of its own`() = runTest {
        message("photo", type = MessageType.IMAGE)

        forward(listOf("photo"), listOf(DIRECT, GROUP))

        val drafts = argumentCaptor<Message>()
        verify(forwardAttachments, times(2)).createForward(drafts.capture(), eq("photo"))
        assertEquals(2, drafts.allValues.map { it.id }.distinct().size)
        assertEquals(setOf(DIRECT, GROUP), drafts.allValues.map { it.conversationId }.toSet())
    }

    @Test
    fun `should take the note to self as a target`() = runTest {
        message("photo", type = MessageType.IMAGE)
        message("text", timestamp = 200)

        val result = forward(listOf("photo", "text"), listOf(NOTE))

        assertEquals(1, result.targets)
        assertEquals(listOf("note-to-self-me"), sentTo(NOTE).map { it.senderId })
    }

    @Test
    fun `should forward from the note to self`() = runTest {
        whenever(messages.getConversationById(SOURCE)).thenReturn(conversation(SOURCE, ConversationType.NOTE_TO_SELF, ours = "note-to-self-me"))
        message("m1")

        assertEquals(1, forward(listOf("m1"), listOf(DIRECT)).targets)
    }

    @Test
    fun `should go on with the other messages when one fails`() = runTest {
        message("a", timestamp = 1)
        message("b", timestamp = 2)
        whenever(sendMessage.store(org.mockito.kotlin.argThat { content == "text a" })).thenThrow(IllegalStateException("disk"))

        forward(listOf("a", "b"), listOf(DIRECT))

        assertEquals(listOf("text b"), sentTo(DIRECT).map { it.content })
    }

    @Test
    fun `should skip an attachment whose item was gone and go on`() = runTest {
        message("photo", type = MessageType.IMAGE, timestamp = 1)
        message("text", timestamp = 2)
        whenever(forwardAttachments.createForward(any(), eq("photo"))).thenReturn(null)

        forward(listOf("photo", "text"), listOf(DIRECT))

        verify(transfers, never()).enqueueSend(any())
        assertEquals(listOf("text text"), sentTo(DIRECT).map { it.content })
    }

    // what is refused

    @Test
    fun `should refuse a view-once message and send nothing`() = runTest {
        message("ok")
        message("once", type = MessageType.IMAGE, viewOnce = true)

        val error = refusal { forward(listOf("ok", "once"), listOf(DIRECT)) }

        assertEquals(ForwardMessagesUseCase.FIELD_MESSAGES, error.field)
        verifyNoInteractions(sendMessage, transfers)
        verify(forwardAttachments, never()).createForward(any(), any())
    }

    @Test
    fun `should refuse a system line and a text with nothing in it`() = runTest {
        message("line", type = MessageType.SYSTEM)
        message("blank", content = "  ")

        for (id in listOf("line", "blank")) {
            assertEquals(id, ForwardMessagesUseCase.FIELD_MESSAGES, refusal { forward(listOf(id), listOf(DIRECT)) }.field)
        }
        verifyNoInteractions(sendMessage)
    }

    @Test
    fun `should refuse a message of another chat and one that is not there`() = runTest {
        message("elsewhere", conversationId = "other")

        assertEquals(ForwardMessagesUseCase.FIELD_MESSAGES, refusal { forward(listOf("elsewhere"), listOf(DIRECT)) }.field)
        assertEquals(ForwardMessagesUseCase.FIELD_MESSAGES, refusal { forward(listOf("missing"), listOf(DIRECT)) }.field)
        verifyNoInteractions(sendMessage)
    }

    @Test
    fun `should refuse an attachment message whose items are not on this device`() = runTest {
        message("photo", type = MessageType.IMAGE)
        whenever(forwardAttachments.isForwardable("photo")).thenReturn(false)

        assertEquals(ForwardMessagesUseCase.FIELD_ITEMS, refusal { forward(listOf("photo"), listOf(DIRECT)) }.field)
        verify(forwardAttachments, never()).createForward(any(), any())
    }

    @Test
    fun `should refuse to forward out of a whistle thread`() = runTest {
        whenever(messages.getConversationById(SOURCE)).thenReturn(conversation(SOURCE, ConversationType.WHISTLE))
        message("m1")

        assertEquals(ForwardMessagesUseCase.FIELD_SOURCE, refusal { forward(listOf("m1"), listOf(DIRECT)) }.field)
        verifyNoInteractions(sendMessage)
    }

    @Test
    fun `should leave a whistle, a closed chat and a missing chat out and say how many`() = runTest {
        message("m1")
        whenever(messages.getConversationById("closed")).thenReturn(conversation("closed", ConversationType.DIRECT, status = ConversationStatus.CLOSED))
        whenever(messages.getConversationById("pending")).thenReturn(conversation("pending", ConversationType.DIRECT, status = ConversationStatus.PENDING))

        val result = forward(listOf("m1"), listOf(DIRECT, WHISTLE, "closed", "pending", "missing"))

        assertEquals(ForwardResult(targets = 1, refusedTargets = 4), result)
        assertEquals(1, sentTo(DIRECT).size)
        assertTrue(sentTo(WHISTLE).isEmpty())
    }

    @Test
    fun `should refuse when no chat takes a forward`() = runTest {
        message("m1")

        assertEquals(ForwardMessagesUseCase.FIELD_TARGETS, refusal { forward(listOf("m1"), listOf(WHISTLE)) }.field)
        verifyNoInteractions(sendMessage)
    }

    @Test
    fun `should refuse an empty selection and too many messages or chats`() = runTest {
        message("m1")

        assertEquals(ForwardMessagesUseCase.FIELD_MESSAGES, refusal { forward(emptyList(), listOf(DIRECT)) }.field)
        assertEquals(ForwardMessagesUseCase.FIELD_MESSAGES, refusal { forward((0..ForwardRules.MAX_MESSAGES).map { "m$it" }, listOf(DIRECT)) }.field)
        assertEquals(ForwardMessagesUseCase.FIELD_TARGETS, refusal { forward(listOf("m1"), emptyList()) }.field)
        assertEquals(ForwardMessagesUseCase.FIELD_TARGETS, refusal { forward(listOf("m1"), (0..ForwardRules.MAX_TARGETS).map { "chat$it" }) }.field)
        verifyNoInteractions(sendMessage)
    }

    @Test
    fun `should refuse a comment over the chat budget`() = runTest {
        message("m1")

        assertEquals(ForwardMessagesUseCase.FIELD_COMMENT, refusal { forward(listOf("m1"), listOf(DIRECT), comment = "x".repeat(200_000)) }.field)
        verifyNoInteractions(sendMessage)
    }

    @Test
    fun `should count a chat and a message named twice once`() = runTest {
        message("m1")

        val result = forward(listOf("m1", "m1"), listOf(DIRECT, DIRECT))

        assertEquals(1, result.targets)
        assertEquals(1, sentTo(DIRECT).size)
    }

    @Test
    fun `should keep the ids and the comment out of its text form`() {
        val text = ForwardParams(SOURCE, listOf("secret-id"), listOf("chat-id"), "secret comment").toString()

        assertFalse(text.contains("secret"))
        assertFalse(text.contains("chat-id"))
    }
}
