package com.nyx.nyxchat.domain.attachment.usecase

import com.nyx.nyxchat.constants.AppConstants
import com.nyx.nyxchat.domain.attachment.model.AttachmentKind
import com.nyx.nyxchat.domain.attachment.model.AttachmentRefusal
import com.nyx.nyxchat.domain.attachment.model.OutgoingAttachment
import com.nyx.nyxchat.domain.attachment.model.OutgoingNames
import com.nyx.nyxchat.domain.attachment.model.PeerAttachmentSupport
import com.nyx.nyxchat.domain.attachment.model.VoiceNoteDraft
import com.nyx.nyxchat.domain.attachment.repository.AttachmentTransferRepository
import com.nyx.nyxchat.domain.attachment.repository.OutgoingAttachmentRepository
import com.nyx.nyxchat.domain.attachment.repository.WhistleAttachmentsRepository
import com.nyx.nyxchat.domain.model.AppError
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.model.Message
import com.nyx.nyxchat.domain.model.MessageStatus
import com.nyx.nyxchat.domain.model.MessageType
import com.nyx.nyxchat.domain.notification.usecase.RequestNotificationPermissionUseCase
import com.nyx.nyxchat.domain.repository.MessageRepository
import com.nyx.nyxchat.domain.whistle.ChatSpacing
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.eq
import org.mockito.kotlin.inOrder
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.whenever
import kotlin.random.Random

/**
 * [SendAttachmentsUseCase] (`docs/protocols/attachments.md`, "On the device" step 1): the rows go in through one repository
 * call, the message id goes to the transfer layer after them, and neither depends on the caller
 * staying alive. In a whistle thread the thread's record decides what may go, every
 * refusal names its [AttachmentRefusal], and a file's picked name stays off the descriptor.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SendAttachmentsUseCaseTest {

    private companion object {
        const val CONVERSATION_ID = "conversation-1"
        const val OUR_DID = "did:peer:2.Ez6LSour"
        const val SOURCE = "content://com.example.documents/document/42"
        const val PHOTO = "content://media/picker/0/com.android.providers.media.photopicker/media/7"
        const val CAMERA_VIDEO = "file:///data/user/0/com.nyx.nyxchat/no_backup/tmp/0f8fad5b-d9cb-469f-a165-70867728950e.mp4"
        const val ORG_MAX_BYTES = 104_857_600L
    }

    private val messageRepository: MessageRepository = mock()
    private val outgoing: OutgoingAttachmentRepository = mock()
    private val whistles: WhistleAttachmentsRepository = mock()
    private val transfers: AttachmentTransferRepository = mock()
    private val requestNotificationPermission: RequestNotificationPermissionUseCase = mock()

    private val useCase = SendAttachmentsUseCase(
        messageRepository = messageRepository,
        outgoingAttachments = outgoing,
        whistleAttachments = whistles,
        transfers = transfers,
        requestNotificationPermission = requestNotificationPermission,
        spacing = ChatSpacing.None,
        scope = CoroutineScope(Dispatchers.Unconfined),
    )

    @Before
    fun setUp() = runTest {
        whenever(messageRepository.getConversationById(any())).thenReturn(conversation(ConversationType.DIRECT))
        whenever(outgoing.createMessage(any(), any(), any())).thenAnswer { it.getArgument<Message>(0) }
        whenever(outgoing.createVoiceMessage(any(), any())).thenAnswer { it.getArgument<Message>(0) }
        whenever(requestNotificationPermission.invoke(any())).thenReturn(RequestNotificationPermissionUseCase.Result.NotNeeded)
    }

    @Test
    fun `should store the message SENDING with its caption and hand its id over after the rows`() = runTest {
        // When
        val sent = useCase(params(caption = "The second page"))

        // Then - one call writes the message and its items, then the transfer layer gets the id
        val message = argumentCaptor<Message>()
        val items = argumentCaptor<List<OutgoingAttachment>>()
        inOrder(outgoing, transfers) {
            verify(outgoing).createMessage(message.capture(), items.capture(), eq(OutgoingNames.PICKED))
            verify(transfers).enqueueSend(message.firstValue.id)
        }
        assertEquals(MessageStatus.SENDING, message.firstValue.status)
        assertEquals("The second page", message.firstValue.content)
        assertEquals(MessageType.FILE, message.firstValue.type)
        assertEquals(CONVERSATION_ID, message.firstValue.conversationId)
        assertEquals(OUR_DID, message.firstValue.senderId)
        assertEquals(listOf(OutgoingAttachment(SOURCE, AttachmentKind.FILE)), items.firstValue)
        assertEquals(message.firstValue, sent)
    }

    @Test
    fun `should store the messages of several chats in one step before any is handed over, and refuse a whistle thread`() = runTest {
        // Given
        whenever(outgoing.createMessages(any(), any(), any())).thenAnswer { it.getArgument<List<Message>>(0) }
        val two = listOf(params(), params().copy(conversationId = "other"))

        // When
        val sent = useCase.toSeveral(two)

        // Then
        assertEquals(listOf(CONVERSATION_ID, "other"), sent.map { it.conversationId })
        inOrder(outgoing, transfers) {
            verify(outgoing).createMessages(eq(sent), eq(two.first().items), eq(OutgoingNames.PICKED))
            sent.forEach { verify(transfers).enqueueSend(it.id) }
        }

        // ...and one whistle thread refuses all, storing nothing
        whenever(messageRepository.getConversationById("other")).thenReturn(conversation(ConversationType.WHISTLE))
        assertThrows(AppError.ValidationError::class.java) { runBlocking { useCase.toSeveral(two) } }
        verify(outgoing).createMessages(any(), any(), any())
    }

    @Test
    fun `should hand the messages of several chats over one gap apart at the maximum level, each held until its turn`() = runTest {
        whenever(outgoing.createMessages(any(), any(), any())).thenAnswer { it.getArgument<List<Message>>(0) }
        val app = CoroutineScope(UnconfinedTestDispatcher(testScheduler))
        val spaced = SendAttachmentsUseCase(messageRepository, outgoing, whistles, transfers, requestNotificationPermission, ChatSpacing({ true }, Random(1)), app)

        val sent = spaced.toSeveral(listOf(params(), params().copy(conversationId = "other")))

        inOrder(transfers, outgoing) {
            sent.forEach { verify(transfers).holdSend(it.id) }
            verify(outgoing).createMessages(any(), any(), any())
            verify(transfers).enqueueSend(sent.first().id)
        }
        advanceTimeBy(AppConstants.Mailbox.CATCH_UP_GAP_MIN_MS - 1)
        verify(transfers, never()).enqueueSend(sent.last().id)
        advanceTimeBy(AppConstants.Mailbox.CATCH_UP_GAP_MAX_MS)
        runCurrent()
        verify(transfers).enqueueSend(sent.last().id)
    }

    @Test
    fun `should hand a note-to-self message over without a permission request`() = runTest {
        // Given
        whenever(messageRepository.getConversationById(any())).thenReturn(Conversation.noteToSelf(id = CONVERSATION_ID))

        // When
        val sent = useCase(params(caption = "the plan", items = listOf(OutgoingAttachment(PHOTO, AttachmentKind.IMAGE), OutgoingAttachment(SOURCE, AttachmentKind.FILE))))

        // Then - the rows are the usual ones and the transfer layer keeps them; nothing reaches a peer
        verify(outgoing).createMessage(any(), any(), eq(OutgoingNames.PICKED))
        verify(transfers).enqueueSend(sent.id)
        verifyNoInteractions(requestNotificationPermission)
        verifyNoInteractions(whistles)
    }

    @Test
    fun `should store an empty content for no caption`() = runTest {
        // When
        useCase(params(caption = null))

        // Then
        val message = argumentCaptor<Message>()
        verify(outgoing).createMessage(message.capture(), any(), any())
        assertEquals("", message.firstValue.content)
    }

    @Test
    fun `should finish the rows and the hand-over when the caller is cancelled in between`() = runTest {
        // Given - the insert is slow, and the chat is closed while it runs
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val slow = object : OutgoingAttachmentRepository {
            override suspend fun createMessages(messages: List<Message>, items: List<OutgoingAttachment>, names: OutgoingNames): List<Message> = error("one message")

            override suspend fun createMessage(message: Message, items: List<OutgoingAttachment>, names: OutgoingNames): Message {
                started.complete(Unit)
                release.await()
                return message
            }

            override suspend fun paddedSizeOf(item: OutgoingAttachment): Long? = null

            override suspend fun createVoiceMessage(message: Message, draft: VoiceNoteDraft): Message = error("not a voice note")
        }
        val slowUseCase = SendAttachmentsUseCase(messageRepository, slow, whistles, transfers, requestNotificationPermission, ChatSpacing.None, this)
        val caller = launch { slowUseCase(params(caption = null)) }
        runCurrent()
        assertTrue(started.isCompleted)

        // When
        caller.cancel()
        release.complete(Unit)
        advanceUntilIdle()

        // Then - the message went to the transfer layer anyway
        verify(transfers).enqueueSend(any())
    }

    @Test
    fun `should ask for the notification permission's first-transfer request`() = runTest {
        // When
        useCase(params(caption = null))

        // Then
        verify(requestNotificationPermission).invoke(RequestNotificationPermissionUseCase.Params(RequestNotificationPermissionUseCase.Trigger.FIRST_TRANSFER))
    }

    @Test
    fun `should still send when the permission request fails`() = runTest {
        // Given
        whenever(requestNotificationPermission.invoke(any())).thenThrow(IllegalStateException("no activity"))

        // When
        val sent = useCase(params(caption = null))

        // Then
        assertEquals(MessageStatus.SENDING, sent.status)
        verify(transfers).enqueueSend(sent.id)
    }

    // scheduled

    @Test
    fun `should store a scheduled message SCHEDULED with its time, and ask the transfer layer to prepare it only`() = runTest {
        // When
        val at = System.currentTimeMillis() + 3_600_000
        val sent = useCase(params(caption = "later", scheduledAt = at))

        // Then - stored as SCHEDULED, at its time, and handed over for its preparation
        val message = argumentCaptor<Message>()
        verify(outgoing).createMessage(message.capture(), any(), any())
        assertEquals(MessageStatus.SCHEDULED, message.firstValue.status)
        assertEquals(at, message.firstValue.scheduledAt)
        assertEquals(at, message.firstValue.timestamp)
        verify(transfers).enqueueSend(sent.id)
    }

    @Test
    fun `should ask for no permission before a scheduled message goes`() = runTest {
        useCase(params(caption = null, scheduledAt = System.currentTimeMillis() + 3_600_000))

        // Then - a frame to the peer now would tell the mediator of the intent early
        verifyNoInteractions(requestNotificationPermission)
    }

    @Test
    fun `should refuse a time that is not ahead, storing nothing and handing nothing over`() = runTest {
        val refusal = assertThrows(AppError.ValidationError::class.java) {
            kotlinx.coroutines.runBlocking { useCase(params(caption = null, scheduledAt = System.currentTimeMillis() - 1)) }
        }

        assertEquals(SendAttachmentsUseCase.FIELD_TIME, refusal.field)
        verify(outgoing, never()).createMessage(any(), any(), any())
        verifyNoInteractions(transfers)
    }

    @Test
    fun `should refuse to schedule in a whistle thread and in the note to self`() = runTest {
        listOf(conversation(ConversationType.WHISTLE), Conversation.noteToSelf(id = CONVERSATION_ID)).forEach { chat ->
            whenever(messageRepository.getConversationById(any())).thenReturn(chat)

            val refusal = assertThrows(AppError::class.java) {
                kotlinx.coroutines.runBlocking { useCase(params(caption = null, scheduledAt = System.currentTimeMillis() + 3_600_000)) }
            }

            assertTrue(refusal is AppError.ValidationError)
        }
        verify(outgoing, never()).createMessage(any(), any(), any())
        verifyNoInteractions(transfers)
    }

    // view once

    @Test
    fun `should store a view-once photo and a view-once video as view-once messages`() = runTest {
        for (item in listOf(OutgoingAttachment(PHOTO, AttachmentKind.IMAGE), OutgoingAttachment(CAMERA_VIDEO, AttachmentKind.VIDEO))) {
            useCase(params(items = listOf(item), viewOnce = true))
        }

        val message = argumentCaptor<Message>()
        verify(outgoing, org.mockito.kotlin.times(2)).createMessage(message.capture(), any(), any())
        assertEquals(listOf(true, true), message.allValues.map { it.viewOnce })
        assertEquals(listOf(MessageType.IMAGE, MessageType.VIDEO), message.allValues.map { it.type })
    }

    @Test
    fun `should send an ordinary message as not view-once`() = runTest {
        useCase(params(items = listOf(OutgoingAttachment(PHOTO, AttachmentKind.IMAGE))))

        val message = argumentCaptor<Message>()
        verify(outgoing).createMessage(message.capture(), any(), any())
        assertEquals(false, message.firstValue.viewOnce)
    }

    @Test
    fun `should send a view-once photo into a group`() = runTest {
        whenever(messageRepository.getConversationById(any())).thenReturn(conversation(ConversationType.GROUP))

        useCase(params(items = listOf(OutgoingAttachment(PHOTO, AttachmentKind.IMAGE)), viewOnce = true))

        verify(outgoing).createMessage(any(), any(), any())
    }

    @Test
    fun `should refuse view once for what is not one photo or video without a caption in a chat with people, storing nothing`() = runTest {
        val photo = OutgoingAttachment(PHOTO, AttachmentKind.IMAGE)
        val refused = listOf(
            params(items = listOf(photo, photo), viewOnce = true),
            params(caption = "look", items = listOf(photo), viewOnce = true),
            params(items = listOf(OutgoingAttachment(SOURCE, AttachmentKind.FILE)), viewOnce = true),
            params(items = emptyList(), viewOnce = true),
        )
        for (each in refused) {
            val error = assertThrows(AppError.ValidationError::class.java) { kotlinx.coroutines.runBlocking { useCase(each) } }
            assertEquals(SendAttachmentsUseCase.FIELD_ITEMS, error.field)
        }

        for (type in listOf(ConversationType.WHISTLE, ConversationType.NOTE_TO_SELF)) {
            whenever(messageRepository.getConversationById(CONVERSATION_ID)).thenReturn(conversation(type))
            val error = assertThrows(AppError.ValidationError::class.java) { kotlinx.coroutines.runBlocking { useCase(params(items = listOf(photo), viewOnce = true)) } }
            assertEquals(SendAttachmentsUseCase.FIELD_ITEMS, error.field)
        }

        verify(outgoing, never()).createMessage(any(), any(), any())
        verifyNoInteractions(transfers)
    }

    @Test
    fun `should refuse a view-once voice note`() = runTest {
        val draft: com.nyx.nyxchat.domain.attachment.model.VoiceNoteDraft = mock()

        val error = assertThrows(AppError.ValidationError::class.java) {
            kotlinx.coroutines.runBlocking {
                useCase(SendAttachmentsParams(CONVERSATION_ID, OUR_DID, null, emptyList(), voiceNote = draft, viewOnce = true))
            }
        }

        assertEquals(SendAttachmentsUseCase.FIELD_ITEMS, error.field)
        verify(outgoing, never()).createVoiceMessage(any(), any())
    }

    @Test
    fun `should refuse a group of eleven items, no item, a picked voice note, a long caption, a closed or unknown conversation, storing nothing`() = runTest {
        val refused = listOf(
            params(items = List(11) { OutgoingAttachment("$SOURCE/$it", AttachmentKind.FILE) }) to SendAttachmentsUseCase.FIELD_ITEMS,
            params(items = emptyList()) to SendAttachmentsUseCase.FIELD_ITEMS,
            params(items = listOf(OutgoingAttachment(SOURCE, AttachmentKind.VOICE))) to SendAttachmentsUseCase.FIELD_ITEMS,
            params(items = listOf(OutgoingAttachment(SOURCE, AttachmentKind.VIDEO, sentAsFile = true))) to SendAttachmentsUseCase.FIELD_ITEMS,
            params(items = listOf(OutgoingAttachment(PHOTO, AttachmentKind.IMAGE, sentAsFile = true))) to SendAttachmentsUseCase.FIELD_ITEMS,
            params(caption = "x".repeat(1_001)) to SendAttachmentsUseCase.FIELD_CAPTION,
        )
        for ((each, field) in refused) {
            val error = assertThrows(AppError.ValidationError::class.java) { kotlinx.coroutines.runBlocking { useCase(each) } }
            assertEquals(field, error.field)
        }

        whenever(messageRepository.getConversationById(CONVERSATION_ID)).thenReturn(conversation(ConversationType.DIRECT, ConversationStatus.CLOSED))
        assertEquals(SendAttachmentsUseCase.FIELD_CONVERSATION, assertThrows(AppError.ValidationError::class.java) { kotlinx.coroutines.runBlocking { useCase(params()) } }.field)

        whenever(messageRepository.getConversationById(CONVERSATION_ID)).thenReturn(null)
        assertEquals(SendAttachmentsUseCase.FIELD_CONVERSATION, assertThrows(AppError.ValidationError::class.java) { kotlinx.coroutines.runBlocking { useCase(params()) } }.field)

        verify(outgoing, never()).createMessage(any(), any(), any())
        verifyNoInteractions(transfers)
    }

    @Test
    fun `should send a photo, and a photo sent as a file, into a direct conversation`() = runTest {
        // When
        useCase(params(items = listOf(OutgoingAttachment(PHOTO, AttachmentKind.IMAGE))))
        useCase(params(items = listOf(OutgoingAttachment(PHOTO, AttachmentKind.FILE, sentAsFile = true))))

        // Then
        val message = argumentCaptor<Message>()
        verify(outgoing, org.mockito.kotlin.times(2)).createMessage(message.capture(), any(), eq(OutgoingNames.PICKED))
        assertEquals(listOf(MessageType.IMAGE, MessageType.FILE), message.allValues.map { it.type })
    }

    @Test
    fun `should store a photo as an IMAGE message, with files beside it`() = runTest {
        // Given - the attach sheet decided the kinds before the rows exist
        val items = listOf(OutgoingAttachment("$SOURCE/photo", AttachmentKind.IMAGE), OutgoingAttachment(SOURCE, AttachmentKind.FILE))

        // When
        val sent = useCase(params(items = items))

        // Then - the message's type is the first item's kind
        val message = argumentCaptor<Message>()
        verify(outgoing).createMessage(message.capture(), eq(items), eq(OutgoingNames.PICKED))
        assertEquals(MessageType.IMAGE, message.firstValue.type)
        verify(transfers).enqueueSend(sent.id)
    }

    @Test
    fun `should store a picked or recorded video as a VIDEO message, with a photo beside it`() = runTest {
        // Given - a Photo Picker video, and one the in-app camera recorded into tmp/
        val items = listOf(OutgoingAttachment("$SOURCE/video", AttachmentKind.VIDEO), OutgoingAttachment(CAMERA_VIDEO, AttachmentKind.VIDEO), OutgoingAttachment(PHOTO, AttachmentKind.IMAGE))

        // When
        val sent = useCase(params(items = items))

        // Then - stored as picked, the preparer transcodes each one
        val message = argumentCaptor<Message>()
        verify(outgoing).createMessage(message.capture(), eq(items), eq(OutgoingNames.PICKED))
        assertEquals(MessageType.VIDEO, message.firstValue.type)
        verify(transfers).enqueueSend(sent.id)
    }

    @Test
    fun `should refuse a video in a whistle thread, which takes none`() = runTest {
        // Given - what a source's organisation takes at most: images, voice notes and documents
        givenWhistle(PeerAttachmentSupport.Supported(setOf(AttachmentKind.IMAGE, AttachmentKind.VOICE, AttachmentKind.FILE), ORG_MAX_BYTES))

        // Then
        assertEquals(AttachmentRefusal.KIND_NOT_ACCEPTED, refusalOf(params(items = listOf(OutgoingAttachment("$SOURCE/video", AttachmentKind.VIDEO)))))
        verifyNothingStored()
    }

    @Test
    fun `should send into a group`() = runTest {
        // Given
        whenever(messageRepository.getConversationById(eq(CONVERSATION_ID))).doReturn(conversation(ConversationType.GROUP))

        // When
        useCase(params())

        // Then
        verify(transfers).enqueueSend(any())
    }

    // voice notes

    @Test
    fun `should store a voice note as one AUDIO message through its own repository call, then hand it over`() = runTest {
        // Given - a draft the composer holds, already encrypted
        val draft = FakeVoiceNote()

        // When
        val sent = useCase(voiceParams(draft, caption = null))

        // Then - the draft goes to the repository whole, then the id to the transfer layer
        val message = argumentCaptor<Message>()
        inOrder(outgoing, transfers) {
            verify(outgoing).createVoiceMessage(message.capture(), eq(draft))
            verify(transfers).enqueueSend(message.firstValue.id)
        }
        assertEquals(MessageType.AUDIO, message.firstValue.type)
        assertEquals(MessageStatus.SENDING, message.firstValue.status)
        assertEquals("", message.firstValue.content)
        assertEquals(CONVERSATION_ID, message.firstValue.conversationId)
        assertEquals(message.firstValue, sent)
        assertEquals("the draft is the message's now, not discarded", 0, draft.discards)
        verify(outgoing, never()).createMessage(any(), any(), any())
    }

    @Test
    fun `should finish a voice note's rows and hand-over when the caller is cancelled in between`() = runTest {
        // Given - the insert is slow, and the chat is closed while it runs
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val slow = object : OutgoingAttachmentRepository {
            override suspend fun createMessages(messages: List<Message>, items: List<OutgoingAttachment>, names: OutgoingNames): List<Message> = error("one message")

            override suspend fun createMessage(message: Message, items: List<OutgoingAttachment>, names: OutgoingNames): Message = error("not a file")

            override suspend fun paddedSizeOf(item: OutgoingAttachment): Long? = null

            override suspend fun createVoiceMessage(message: Message, draft: VoiceNoteDraft): Message {
                started.complete(Unit)
                release.await()
                return message
            }
        }
        val slowUseCase = SendAttachmentsUseCase(messageRepository, slow, whistles, transfers, requestNotificationPermission, ChatSpacing.None, this)
        val caller = launch { slowUseCase(voiceParams(FakeVoiceNote())) }
        runCurrent()
        assertTrue(started.isCompleted)

        // When
        caller.cancel()
        release.complete(Unit)
        advanceUntilIdle()

        // Then
        verify(transfers).enqueueSend(any())
    }

    @Test
    fun `should refuse a voice note with picked items, in a whistle thread that takes no voice or with a long caption, storing nothing and keeping the draft`() = runTest {
        val draft = FakeVoiceNote()
        val refused = listOf(
            voiceParams(draft).copy(items = listOf(OutgoingAttachment(SOURCE, AttachmentKind.FILE))),
            voiceParams(draft, caption = "x".repeat(1_001)),
        )
        for (each in refused) {
            assertThrows(AppError.ValidationError::class.java) { kotlinx.coroutines.runBlocking { useCase(each) } }
        }

        givenWhistle(PeerAttachmentSupport.Supported(setOf(AttachmentKind.IMAGE), ORG_MAX_BYTES))
        assertEquals(AttachmentRefusal.KIND_NOT_ACCEPTED, refusalOf(voiceParams(draft)))

        verify(outgoing, never()).createVoiceMessage(any(), any())
        verifyNoInteractions(transfers)
        assertEquals("the composer still holds it", 0, draft.discards)
    }

    @Test
    fun `should pass on the repository's refusal of a draft that is gone, handing nothing over`() = runTest {
        // Given - discarded, by the composer or the app lock
        whenever(outgoing.createVoiceMessage(any(), any())).thenAnswer { throw AppError.ValidationError("Voice note is gone") }

        // When / Then
        assertThrows(AppError.ValidationError::class.java) { kotlinx.coroutines.runBlocking { useCase(voiceParams(FakeVoiceNote())) } }
        verifyNoInteractions(transfers)
    }

    // whistle threads

    @Test
    fun `should send into an active whistle thread what its record takes, under generic names`() = runTest {
        // Given - the organisation takes images, voice notes and files up to 100 MiB
        givenWhistle(PeerAttachmentSupport.Supported(setOf(AttachmentKind.IMAGE, AttachmentKind.VOICE, AttachmentKind.FILE), ORG_MAX_BYTES))
        whenever(outgoing.paddedSizeOf(any())).thenReturn(30_720L)
        val items = listOf(OutgoingAttachment(PHOTO, AttachmentKind.IMAGE), OutgoingAttachment(SOURCE, AttachmentKind.FILE, keepOriginalName = true))

        // When
        val sent = useCase(params(items = items))
        useCase(voiceParams(FakeVoiceNote()))

        // Then - the items as given, the names generic unless an item keeps its own
        verify(outgoing).createMessage(any(), eq(items), eq(OutgoingNames.GENERIC))
        verify(outgoing).createVoiceMessage(any(), any())
        verify(transfers).enqueueSend(sent.id)
    }

    @Test
    fun `should refuse anything in a whistle thread whose record lists no attachments, or that has none, or that is not active`() = runTest {
        // Unsupported, then nothing stored
        listOf(PeerAttachmentSupport.Unsupported, PeerAttachmentSupport.Unknown).forEach { support ->
            givenWhistle(support)
            assertEquals("$support", AttachmentRefusal.NOT_ACCEPTED, refusalOf(params()))
            assertEquals("$support", AttachmentRefusal.NOT_ACCEPTED, refusalOf(voiceParams(FakeVoiceNote())))
        }

        // A pending thread, whatever a record says
        givenWhistle(PeerAttachmentSupport.Supported(AttachmentKind.entries.toSet(), ORG_MAX_BYTES), ConversationStatus.PENDING)
        assertEquals(AttachmentRefusal.NOT_ACCEPTED, refusalOf(params()))

        verifyNothingStored()
    }

    @Test
    fun `should refuse in a whistle thread a kind it does not receive`() = runTest {
        // Given - images only
        givenWhistle(PeerAttachmentSupport.Supported(setOf(AttachmentKind.IMAGE), ORG_MAX_BYTES))

        // Then - a file, and a photo with a file
        assertEquals(AttachmentRefusal.KIND_NOT_ACCEPTED, refusalOf(params()))
        assertEquals(
            AttachmentRefusal.KIND_NOT_ACCEPTED,
            refusalOf(params(items = listOf(OutgoingAttachment(PHOTO, AttachmentKind.IMAGE), OutgoingAttachment(SOURCE, AttachmentKind.FILE)))),
        )
        verifyNothingStored()
    }

    @Test
    fun `should refuse in a whistle thread an item over its max_bytes, and take one at it`() = runTest {
        // Given - files up to 1 MiB
        givenWhistle(PeerAttachmentSupport.Supported(setOf(AttachmentKind.FILE, AttachmentKind.VOICE), 1_048_576L))

        // Then - a file one byte over, a voice note one byte over
        whenever(outgoing.paddedSizeOf(any())).thenReturn(1_048_577L)
        assertEquals(AttachmentRefusal.TOO_LARGE, refusalOf(params()))
        assertEquals(AttachmentRefusal.TOO_LARGE, refusalOf(voiceParams(FakeVoiceNote(paddedSize = 1_048_577L))))
        verifyNothingStored()

        // When - exactly at it, and a file whose size its provider does not name
        whenever(outgoing.paddedSizeOf(any())).thenReturn(1_048_576L)
        useCase(params())
        whenever(outgoing.paddedSizeOf(any())).thenReturn(null)
        useCase(params())
        useCase(voiceParams(FakeVoiceNote(paddedSize = 1_048_576L)))

        // Then
        verify(transfers, org.mockito.kotlin.times(3)).enqueueSend(any())
    }

    @Test
    fun `should refuse in a whistle thread a photo sent as a file, even where it takes files`() = runTest {
        // Given
        givenWhistle(PeerAttachmentSupport.Supported(setOf(AttachmentKind.IMAGE, AttachmentKind.FILE), ORG_MAX_BYTES))

        // Then
        assertEquals(AttachmentRefusal.PHOTO_AS_FILE, refusalOf(params(items = listOf(OutgoingAttachment(PHOTO, AttachmentKind.FILE, sentAsFile = true)))))
        verifyNothingStored()

        // When - the same bytes picked as a document go, with the document warning
        useCase(params(items = listOf(OutgoingAttachment(SOURCE, AttachmentKind.FILE))))

        // Then
        verify(transfers).enqueueSend(any())
    }

    @Test
    fun `should map every refusal back from the error it is thrown as`() {
        AttachmentRefusal.entries.forEach { refusal ->
            assertEquals(refusal, AttachmentRefusal.of(refusal.error()))
        }
        assertEquals(null, AttachmentRefusal.of(AppError.ValidationError("Caption is too long")))
        assertEquals(null, AttachmentRefusal.of(AppError.NetworkError()))
    }

    private suspend fun givenWhistle(support: PeerAttachmentSupport, status: ConversationStatus = ConversationStatus.ACTIVE) {
        whenever(messageRepository.getConversationById(CONVERSATION_ID)).thenReturn(conversation(ConversationType.WHISTLE, status))
        whenever(whistles.support(CONVERSATION_ID)).thenReturn(support)
    }

    /** The refusal [params] is thrown out with. */
    private fun refusalOf(params: SendAttachmentsParams): AttachmentRefusal? {
        val error = assertThrows(AppError.ValidationError::class.java) { kotlinx.coroutines.runBlocking { useCase(params) } }
        return AttachmentRefusal.of(error)
    }

    private suspend fun verifyNothingStored() {
        verify(outgoing, never()).createMessage(any(), any(), any())
        verify(outgoing, never()).createVoiceMessage(any(), any())
        verifyNoInteractions(transfers)
    }

    private fun voiceParams(draft: VoiceNoteDraft, caption: String? = null) = SendAttachmentsParams(conversationId = CONVERSATION_ID, senderId = OUR_DID, caption = caption, items = emptyList(), voiceNote = draft)

    /** A draft as the composer holds one; the data layer's keeps its file and key behind it. */
    private class FakeVoiceNote(override val paddedSize: Long = 30_720) : VoiceNoteDraft {
        var discards = 0
        override val durationMs: Long = 7_400
        override val playbackId: String = "draft-1"
        override val waveform: ByteArray get() = byteArrayOf(1, 2, 3)

        override fun discard() {
            discards++
        }
    }

    private fun params(
        caption: String? = null,
        items: List<OutgoingAttachment> = listOf(OutgoingAttachment(SOURCE, AttachmentKind.FILE)),
        viewOnce: Boolean = false,
        scheduledAt: Long? = null,
    ) = SendAttachmentsParams(conversationId = CONVERSATION_ID, senderId = OUR_DID, caption = caption, items = items, viewOnce = viewOnce, scheduledAt = scheduledAt)

    private fun conversation(type: ConversationType, status: ConversationStatus = ConversationStatus.ACTIVE) = Conversation(
        id = CONVERSATION_ID,
        name = null,
        participants = emptyList(),
        lastMessage = null,
        unreadCount = 0,
        isPinned = false,
        createdAt = 0,
        updatedAt = 0,
        type = type,
        status = status,
        avatarUrl = null,
    )
}
