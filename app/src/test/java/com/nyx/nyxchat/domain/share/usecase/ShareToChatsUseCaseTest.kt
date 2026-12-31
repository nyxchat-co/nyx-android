package com.nyx.nyxchat.domain.share.usecase

import com.nyx.nyxchat.constants.AppConstants
import com.nyx.nyxchat.domain.attachment.FeaturesLimits
import com.nyx.nyxchat.domain.attachment.model.AttachmentKind
import com.nyx.nyxchat.domain.attachment.model.OutgoingAttachment
import com.nyx.nyxchat.domain.attachment.model.PickedSource
import com.nyx.nyxchat.domain.attachment.model.PickedSourceKind
import com.nyx.nyxchat.domain.attachment.repository.PickedSourceRepository
import com.nyx.nyxchat.domain.attachment.usecase.ClassifyPickedAttachmentsUseCase
import com.nyx.nyxchat.domain.attachment.usecase.SendAttachmentsParams
import com.nyx.nyxchat.domain.attachment.usecase.SendAttachmentsUseCase
import com.nyx.nyxchat.domain.auth.KeyGate
import com.nyx.nyxchat.domain.auth.KeyGateClosedException
import com.nyx.nyxchat.domain.chat.ForwardRules
import com.nyx.nyxchat.domain.model.AppError
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.model.Message
import com.nyx.nyxchat.domain.model.Participant
import com.nyx.nyxchat.domain.model.ParticipantRole
import com.nyx.nyxchat.domain.repository.GroupRepository
import com.nyx.nyxchat.domain.repository.MessageRepository
import com.nyx.nyxchat.domain.share.PendingShareStore
import com.nyx.nyxchat.domain.share.model.SharedContent
import com.nyx.nyxchat.domain.whistle.ChatSpacing
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.inOrder
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.whenever
import kotlin.random.Random

/** [ShareToChatsUseCase]: a share sent to several chats at once, and what keeps it waiting instead. */
class ShareToChatsUseCaseTest {

    private companion object {
        const val DIRECT = "direct-1"
        const val GROUP = "group-1"
        const val WHISTLE = "whistle-1"
        const val OUR_DIRECT = "did:key:zOurDirect"
        const val OUR_GROUP = "did:key:zOurGroup"
        const val PHOTO = "content://media/external/images/1"
        const val DOCUMENT = "content://docs/document/2"
    }

    private val messages: MessageRepository = mock()
    private val groups: GroupRepository = mock()
    private val sources: PickedSourceRepository = mock()
    private val sendAttachments: SendAttachmentsUseCase = mock()
    private val store = PendingShareStore()
    private val useCase = ShareToChatsUseCase(
        messages,
        groups,
        ClassifyPickedAttachmentsUseCase(sources),
        sendAttachments,
        store,
        // As the application's: one send that fails takes no other with it
        CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
        ChatSpacing.None,
    )

    private fun conversation(id: String, type: ConversationType) = Conversation(
        id = id,
        name = null,
        participants = listOf(Participant(OUR_DIRECT, "Me", null, ParticipantRole.MEMBER, 0L, isCurrentUser = true)),
        lastMessage = null,
        unreadCount = 0,
        isPinned = false,
        createdAt = 0,
        updatedAt = 0,
        type = type,
        status = ConversationStatus.ACTIVE,
        avatarUrl = null,
    )

    @Before
    fun setUp() = runTest {
        whenever(messages.getConversationById(DIRECT)).thenReturn(conversation(DIRECT, ConversationType.DIRECT))
        whenever(messages.getConversationById(GROUP)).thenReturn(conversation(GROUP, ConversationType.GROUP))
        whenever(messages.getConversationById(WHISTLE)).thenReturn(conversation(WHISTLE, ConversationType.WHISTLE))
        whenever(groups.getOurGroupDid(GROUP)).thenReturn(OUR_GROUP)
        whenever(sources.inspect(any())).thenReturn(PickedSource(PickedSourceKind.STILL_IMAGE, size = 10))
        whenever(messages.storeForSending(any())).thenAnswer { it.getArgument<List<Message>>(0) }
    }

    private suspend fun share(content: SharedContent, text: String = content.text.orEmpty(), targets: List<String> = listOf(DIRECT, GROUP)): ShareToChatsResult? {
        store.offer(content)
        return useCase(ShareToChatsParams(content, text, targets))
    }

    private fun waiting() = runBlocking { store.awaitingTarget.first() }

    @Test
    fun `should store every chat's message with the items and the text as its caption in one step`() = runTest {
        val result = share(SharedContent(media = listOf(PHOTO), documents = listOf(DOCUMENT), text = "shared"), text = " edited ")

        val sent = argumentCaptor<List<SendAttachmentsParams>>()
        verify(sendAttachments).toSeveral(sent.capture())
        assertEquals(listOf(DIRECT, GROUP), result?.targets)
        val items = listOf(OutgoingAttachment(PHOTO, AttachmentKind.IMAGE), OutgoingAttachment(DOCUMENT, AttachmentKind.FILE))
        assertEquals(
            listOf(SendAttachmentsParams(DIRECT, OUR_DIRECT, "edited", items), SendAttachmentsParams(GROUP, OUR_GROUP, "edited", items)),
            sent.firstValue,
        )
        assertNull("handed over", waiting())
        verify(messages, never()).storeForSending(any())
    }

    @Test
    fun `should store the message of every chat of a text before the first is sent, and go on when one fails`() = runTest {
        val stored = argumentCaptor<List<Message>>()
        whenever(messages.sendStored(any())).thenAnswer { throw IllegalStateException() }.thenReturn(null)

        assertNotNull(share(SharedContent(text = "a link")))

        inOrder(messages) {
            verify(messages).storeForSending(stored.capture())
            stored.firstValue.forEach { verify(messages).sendStored(it.id) }
        }
        assertEquals(listOf(DIRECT to OUR_DIRECT, GROUP to OUR_GROUP), stored.firstValue.map { it.conversationId to it.senderId })
        assertEquals(listOf("a link", "a link"), stored.firstValue.map { it.content })
        verifyNoInteractions(sendAttachments)
    }

    @Test
    fun `should send a text to one chat after another at the maximum level`() = runTest {
        val app = CoroutineScope(UnconfinedTestDispatcher(testScheduler))
        val spaced = ShareToChatsUseCase(messages, groups, ClassifyPickedAttachmentsUseCase(sources), sendAttachments, store, app, ChatSpacing({ true }, Random(1)))
        val content = SharedContent(text = "a link")
        store.offer(content)

        spaced(ShareToChatsParams(content, "a link", listOf(DIRECT, GROUP)))

        advanceTimeBy(AppConstants.Mailbox.CATCH_UP_GAP_MIN_MS - 1)
        verify(messages).sendStored(any())
        advanceTimeBy(AppConstants.Mailbox.CATCH_UP_GAP_MAX_MS)
        runCurrent()
        verify(messages, times(2)).sendStored(any())
    }

    @Test
    fun `should keep the share waiting when its messages could not be stored`() = runTest {
        whenever(sendAttachments.toSeveral(any())).thenAnswer { throw IllegalStateException("disk full") }
        whenever(messages.storeForSending(any())).thenAnswer { throw IllegalStateException("disk full") }

        listOf(SharedContent(media = listOf(PHOTO)), SharedContent(text = "a link")).forEach { content ->
            assertThrows(IllegalStateException::class.java) { runBlocking { share(content) } }

            assertEquals(content, waiting())
        }
        verify(messages, never()).sendStored(any())
    }

    @Test
    fun `should name a picked chat that no longer takes the share, as a forward does`() = runTest {
        whenever(messages.getConversationById(GROUP)).thenReturn(conversation(GROUP, ConversationType.GROUP).copy(status = ConversationStatus.CLOSED))

        val result = share(SharedContent(text = "a link"))

        assertEquals(ShareToChatsResult(listOf(DIRECT), listOf(GROUP)), result)
    }

    @Test
    fun `should refuse before anything is sent and keep the share`() = runTest {
        whenever(sources.inspect(DOCUMENT)).thenReturn(PickedSource(PickedSourceKind.OTHER, size = FeaturesLimits.MAX_PADDED_SIZE + 1))
        val photo = SharedContent(media = listOf(PHOTO))
        val long = "x".repeat(AppConstants.Validation.MAX_MESSAGE_LENGTH + 1)
        listOf(
            Triple(SharedContent(documents = listOf(DOCUMENT)), listOf(DIRECT, GROUP), ShareToChatsUseCase.FIELD_TOO_LARGE),
            Triple(photo.copy(text = long), listOf(DIRECT, GROUP), ShareToChatsUseCase.FIELD_TEXT),
            Triple(photo, listOf(WHISTLE), ShareToChatsUseCase.FIELD_TARGETS),
            Triple(photo, (0..ForwardRules.MAX_TARGETS).map { "c$it" }, ShareToChatsUseCase.FIELD_TARGETS),
        ).forEach { (content, targets, field) ->
            val refused = assertThrows(AppError.ValidationError::class.java) { runBlocking { share(content, targets = targets) } }

            assertEquals(field, refused.field)
            assertEquals(content, waiting())
        }
        verifyNoInteractions(sendAttachments)
        verify(messages, never()).storeForSending(any())
    }

    @Test
    fun `should keep the share waiting when the lock comes before it is handed over`() = runTest {
        whenever(messages.getConversationById(GROUP)).thenAnswer { throw KeyGateClosedException(KeyGate.Site.DATABASE_PASSPHRASE) }
        val content = SharedContent(text = "a link")

        assertThrows(KeyGateClosedException::class.java) { runBlocking { share(content) } }

        assertEquals(content, waiting())
        verify(messages, never()).storeForSending(any())
    }

    @Test
    fun `should send nothing for a share that no longer waits`() = runTest {
        val content = SharedContent(text = "a link")
        assertNotNull(share(content))

        assertNull(useCase(ShareToChatsParams(content, "a link", listOf(DIRECT, GROUP))))

        verify(messages).storeForSending(any())
    }
}
