package com.nyx.nyxchat.data.local.database.mapper

import com.nyx.nyxchat.data.local.database.entity.AttachmentSummary
import com.nyx.nyxchat.data.local.database.entity.MessageEntity
import com.nyx.nyxchat.data.local.database.entity.MessageWithAttachments
import com.nyx.nyxchat.domain.attachment.model.Attachment
import com.nyx.nyxchat.domain.attachment.model.AttachmentKind
import com.nyx.nyxchat.domain.attachment.model.TransferState
import com.nyx.nyxchat.domain.model.Message
import com.nyx.nyxchat.domain.model.MessageRef
import com.nyx.nyxchat.domain.model.MessageStatus
import com.nyx.nyxchat.domain.model.MessageType
import com.nyx.nyxchat.domain.model.ReplyKind
import com.nyx.nyxchat.domain.model.ReplyTo
import com.nyx.nyxchat.domain.model.ReplyToCodec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

// The mapper writes a reply's quote with org.json, which Robolectric supplies
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class MessageMapperTest {

    @Test
    fun toDomainModel_convertsEntityToDomainModelCorrectly() {
        // Given
        val messageEntity = MessageEntity(
            id = "msg_123",
            wireId = "msg_123",
            conversationId = "conv_456",
            senderId = "user_789",
            content = "Hello, World!",
            timestamp = 1234567890L,
            status = "SENT",
            type = "TEXT",
            attachmentReferences = null,
            replyToMessageId = null,
        )

        // When
        val domainMessage = MessageMapper.toDomainModel(messageEntity)

        // Then
        assertEquals("msg_123", domainMessage.id)
        assertEquals("conv_456", domainMessage.conversationId)
        assertEquals("user_789", domainMessage.senderId)
        assertEquals("Hello, World!", domainMessage.content)
        assertEquals(1234567890L, domainMessage.timestamp)
        assertEquals(MessageStatus.SENT, domainMessage.status)
        assertEquals(MessageType.TEXT, domainMessage.type)
        assertTrue(domainMessage.attachments.isEmpty())
        assertNull(domainMessage.replyTo)
    }

    @Test
    fun toEntity_convertsDomainModelToEntityCorrectly() {
        // Given
        val domainMessage = Message(
            id = "msg_123",
            conversationId = "conv_456",
            senderId = "user_789",
            content = "Hello, World!",
            timestamp = 1234567890L,
            status = MessageStatus.DELIVERED,
            type = MessageType.TEXT,
            attachments = emptyList(),
            replyTo = ReplyTo(id = "reply_to_msg", senderId = "did:key:zAna", kind = ReplyKind.IMAGE, text = "look"),
        )

        // When
        val messageEntity = MessageMapper.toEntity(domainMessage)

        // Then
        assertEquals("msg_123", messageEntity.id)
        assertEquals("conv_456", messageEntity.conversationId)
        assertEquals("user_789", messageEntity.senderId)
        assertEquals("Hello, World!", messageEntity.content)
        assertEquals(1234567890L, messageEntity.timestamp)
        assertEquals("DELIVERED", messageEntity.status)
        assertEquals("TEXT", messageEntity.type)
        assertNull(messageEntity.attachmentReferences)
        assertEquals("reply_to_msg", messageEntity.replyToMessageId)
        assertEquals(
            ReplyTo(id = "reply_to_msg", senderId = "did:key:zAna", kind = ReplyKind.IMAGE, text = "look"),
            ReplyToCodec.decode(messageEntity.replyQuote),
        )
    }

    @Test
    fun aRowWithOnlyTheReplyIdStillReadsAsAReplyWithNothingButTheId() {
        val message = MessageMapper.toDomainModel(createTestMessageEntity(replyToMessageId = "legacy-1"))

        assertEquals(ReplyTo(id = "legacy-1", senderId = "", kind = ReplyKind.TEXT), message.replyTo)
    }

    @Test
    fun aReplyRoundTripsThroughTheEntityAndAPlainMessageKeepsBothColumnsEmpty() {
        val reply = ReplyTo(id = "m-1", senderId = "did:key:zBob", kind = ReplyKind.VOICE)

        val entity = MessageMapper.toEntity(createTestDomainMessage(replyTo = reply))

        assertEquals(reply, MessageMapper.toDomainModel(entity).replyTo)
        val plain = MessageMapper.toEntity(createTestDomainMessage())
        assertNull(plain.replyToMessageId)
        assertNull(plain.replyQuote)
    }

    @Test
    fun toDomainModel_handlesAllMessageStatuses() {
        val statuses = listOf("SENDING", "SENT", "DELIVERED", "READ", "FAILED")

        statuses.forEach { statusString ->
            // Given
            val messageEntity = createTestMessageEntity(status = statusString)

            // When
            val domainMessage = MessageMapper.toDomainModel(messageEntity)

            // Then
            assertEquals(MessageStatus.valueOf(statusString), domainMessage.status)
        }
    }

    @Test
    fun toDomainModel_handlesAllMessageTypes() {
        val types = listOf("TEXT", "IMAGE", "VIDEO", "AUDIO", "FILE", "LOCATION", "SYSTEM")

        types.forEach { typeString ->
            // Given
            val messageEntity = createTestMessageEntity(type = typeString)

            // When
            val domainMessage = MessageMapper.toDomainModel(messageEntity)

            // Then
            assertEquals(MessageType.valueOf(typeString), domainMessage.type)
        }
    }

    @Test
    fun toDomainModel_takesTheAttachmentsFromTheirRowsInItemOrder() {
        // Given
        val entity = createTestMessageEntity()
        val rows = listOf(
            createTestAttachmentSummary(id = "att_1", itemIndex = 1, kind = "FILE", filename = "report.pdf"),
            createTestAttachmentSummary(id = "att_0", itemIndex = 0),
        )

        // When
        val domainMessage = MessageMapper.toDomainModel(entity, rows)

        // Then
        assertEquals(listOf("att_0", "att_1"), domainMessage.attachments.map { it.id })
        assertEquals(AttachmentKind.IMAGE, domainMessage.attachments[0].kind)
        assertEquals(AttachmentKind.FILE, domainMessage.attachments[1].kind)
        assertEquals("report.pdf", domainMessage.attachments[1].filename)
    }

    @Test
    fun toDomainModel_ignoresTheUnusedAttachmentReferencesColumn() {
        // Given a row carrying the JSON shape the column was declared for
        val attachmentReferencesJson = """[{"id":"att_1","type":"IMAGE","fileName":"photo.jpg"}]"""
        val messageEntity = createTestMessageEntity(attachmentReferences = attachmentReferencesJson)

        // When
        val domainMessage = MessageMapper.toDomainModel(messageEntity)

        // Then no attachment is made up from it: attachments come from their own rows only
        assertTrue(domainMessage.attachments.isEmpty())
    }

    @Test
    fun toEntity_writesNoAttachmentReferencesForAMessageWithAttachments() {
        // Given
        val domainMessage = createTestDomainMessage(attachments = listOf(createTestAttachment()))

        // When
        val messageEntity = MessageMapper.toEntity(domainMessage)

        // Then
        assertNull(messageEntity.attachmentReferences)
    }

    @Test
    fun roundTripConversion_keepsTheAttachmentsStoredInTheirRows() {
        // Given a message with one attachment, and the row that stores that attachment
        val original = createTestDomainMessage(attachments = listOf(createTestAttachment()))
        val row = createTestAttachmentSummary(id = "att_0", itemIndex = 0)

        // When
        val converted = MessageMapper.toDomainModel(MessageWithAttachments(MessageMapper.toEntity(original), listOf(row)))

        // Then
        assertEquals(original, converted)
    }

    @Test
    fun toDomainModels_convertsMultipleEntitiesCorrectly() {
        // Given
        val entities = listOf(
            createTestMessageEntity(id = "msg_1", content = "Message 1"),
            createTestMessageEntity(id = "msg_2", content = "Message 2"),
            createTestMessageEntity(id = "msg_3", content = "Message 3"),
        )

        // When
        val domainMessages = MessageMapper.toDomainModels(entities)

        // Then
        assertEquals(3, domainMessages.size)
        assertEquals("msg_1", domainMessages[0].id)
        assertEquals("Message 1", domainMessages[0].content)
        assertEquals("msg_2", domainMessages[1].id)
        assertEquals("Message 2", domainMessages[1].content)
        assertEquals("msg_3", domainMessages[2].id)
        assertEquals("Message 3", domainMessages[2].content)
    }

    @Test
    fun toEntities_convertsMultipleDomainModelsCorrectly() {
        // Given
        val domainMessages = listOf(
            createTestDomainMessage(id = "msg_1", content = "Message 1"),
            createTestDomainMessage(id = "msg_2", content = "Message 2"),
            createTestDomainMessage(id = "msg_3", content = "Message 3"),
        )

        // When
        val entities = MessageMapper.toEntities(domainMessages)

        // Then
        assertEquals(3, entities.size)
        assertEquals("msg_1", entities[0].id)
        assertEquals("Message 1", entities[0].content)
        assertEquals("msg_2", entities[1].id)
        assertEquals("Message 2", entities[1].content)
        assertEquals("msg_3", entities[2].id)
        assertEquals("Message 3", entities[2].content)
    }

    @Test
    fun roundTripConversion_maintainsDataIntegrity() {
        // Given
        val originalMessage = createTestDomainMessage()

        // When - Convert to entity and back
        val entity = MessageMapper.toEntity(originalMessage)
        val convertedMessage = MessageMapper.toDomainModel(entity)

        // Then
        assertEquals(originalMessage.id, convertedMessage.id)
        assertEquals(originalMessage.conversationId, convertedMessage.conversationId)
        assertEquals(originalMessage.senderId, convertedMessage.senderId)
        assertEquals(originalMessage.content, convertedMessage.content)
        assertEquals(originalMessage.timestamp, convertedMessage.timestamp)
        assertEquals(originalMessage.status, convertedMessage.status)
        assertEquals(originalMessage.type, convertedMessage.type)
        assertEquals(originalMessage.replyTo, convertedMessage.replyTo)
    }

    @Test
    fun wireId_roundTripsThroughEntityAndDomain_apartFromTheLocalId() {
        val entity = createTestMessageEntity(id = "local-1").copy(wireId = "wire-1")

        val domain = MessageMapper.toDomainModel(entity)
        assertEquals("local-1", domain.id)
        assertEquals("wire-1", domain.wireId)
        assertEquals(MessageRef(entity.wireSenderId, "wire-1"), domain.ref)

        val back = MessageMapper.toEntity(domain)
        assertEquals("local-1", back.id)
        assertEquals("wire-1", back.wireId)
    }

    @Test
    fun wireSenderId_roundTripsApartFromTheSenderId() {
        val entity = createTestMessageEntity(id = "local-1").copy(senderId = "did:new", wireSenderId = "did:old")

        val domain = MessageMapper.toDomainModel(entity)
        assertEquals("did:new", domain.senderId)
        assertEquals("did:old", domain.wireSenderId)
        assertEquals(MessageRef("did:old", domain.wireId), domain.ref)

        val back = MessageMapper.toEntity(domain)
        assertEquals("did:new", back.senderId)
        assertEquals("did:old", back.wireSenderId)
    }

    @Test
    fun aMessageBuiltWithoutAWireSenderId_travelsUnderItsSender() {
        val message = Message.createTextMessage(conversationId = "conv", senderId = "did:key:zMe", content = "hi")

        assertEquals("did:key:zMe", message.wireSenderId)
        assertEquals("did:key:zMe", MessageMapper.toEntity(message).wireSenderId)
    }

    @Test
    fun anOwnMessageBuiltWithoutAWireId_carriesItsIdAsTheWireId() {
        val message = Message.createTextMessage(conversationId = "conv", senderId = "did:key:zMe", content = "hi")

        assertEquals(message.id, message.wireId)
        assertEquals(message.id, MessageMapper.toEntity(message).wireId)
    }

    // Helper methods
    private fun createTestMessageEntity(
        id: String = "msg_test",
        conversationId: String = "conv_test",
        senderId: String = "sender_test",
        content: String = "Test content",
        timestamp: Long = 1234567890L,
        status: String = "SENT",
        type: String = "TEXT",
        attachmentReferences: String? = null,
        replyToMessageId: String? = null,
    ): MessageEntity = MessageEntity(
        id = id,
        wireId = id,
        conversationId = conversationId,
        senderId = senderId,
        content = content,
        timestamp = timestamp,
        status = status,
        type = type,
        attachmentReferences = attachmentReferences,
        replyToMessageId = replyToMessageId,
    )

    private fun createTestAttachmentSummary(
        id: String,
        itemIndex: Int,
        kind: String = "IMAGE",
        filename: String? = null,
    ): AttachmentSummary = AttachmentSummary(
        id = id,
        messageId = "msg_test",
        itemIndex = itemIndex,
        kind = kind,
        mediaType = "image/jpeg",
        sniffedType = "image/jpeg",
        filename = filename,
        size = 1_000,
        width = 640,
        height = 480,
        durationMs = null,
        transferState = "AVAILABLE",
        transferredBytes = 0,
        peerFetchState = null,
    )

    private fun createTestAttachment(): Attachment = Attachment(
        id = "att_0",
        index = 0,
        kind = AttachmentKind.IMAGE,
        mediaType = "image/jpeg",
        sniffedType = "image/jpeg",
        filename = null,
        size = 1_000,
        width = 640,
        height = 480,
        durationMs = null,
        transferState = TransferState.AVAILABLE,
        transferredBytes = 0,
        peerFetchState = null,
        // The row's sniffed JPEG is what it claims
        matchesClaim = true,
    )

    private fun createTestDomainMessage(
        id: String = "msg_test",
        conversationId: String = "conv_test",
        senderId: String = "sender_test",
        content: String = "Test content",
        timestamp: Long = 1234567890L,
        status: MessageStatus = MessageStatus.SENT,
        type: MessageType = MessageType.TEXT,
        attachments: List<Attachment> = emptyList(),
        replyTo: ReplyTo? = null,
    ): Message = Message(
        id = id,
        conversationId = conversationId,
        senderId = senderId,
        content = content,
        timestamp = timestamp,
        status = status,
        type = type,
        attachments = attachments,
        replyTo = replyTo,
    )
}
