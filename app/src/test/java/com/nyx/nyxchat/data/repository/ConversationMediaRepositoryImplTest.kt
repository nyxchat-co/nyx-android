package com.nyx.nyxchat.data.repository

import androidx.room.Room
import com.nyx.nyxchat.data.local.database.TestAppDatabase
import com.nyx.nyxchat.data.local.database.entity.AttachmentEntity
import com.nyx.nyxchat.data.local.database.entity.ConversationEntity
import com.nyx.nyxchat.data.local.database.entity.MessageEntity
import com.nyx.nyxchat.domain.attachment.model.AttachmentKind
import com.nyx.nyxchat.domain.attachment.model.TransferState
import com.nyx.nyxchat.domain.model.LinkPreview
import com.nyx.nyxchat.domain.model.LinkPreviewCodec
import com.nyx.nyxchat.domain.model.MessageStatus
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * The media screen's lists over a real database: each read asks for one row more than its window,
 * so a window that is full says whether older rows exist without handing that row on, and a row
 * reaches the domain as the chat's bubble reads it.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class ConversationMediaRepositoryImplTest {

    private lateinit var database: TestAppDatabase
    private lateinit var repository: ConversationMediaRepositoryImpl

    @Before
    fun setup() = runTest {
        database = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), TestAppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        repository = ConversationMediaRepositoryImpl(database.attachmentDao())
        database.conversationDao().insertConversation(
            ConversationEntity(id = CONVERSATION_ID, displayName = "Ana", participants = "[]", timestamp = 1_000, type = "DIRECT"),
        )
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun `should say a full window has older rows and hand on only the window`() = runTest {
        // Given
        (1..3).forEach { n -> send("m$n", timestamp = n * 1_000L, items = listOf(item("i$n"))) }

        // When
        val page = repository.observeMedia(CONVERSATION_ID, NOW, limit = 2).first()

        // Then
        assertEquals(listOf("i3", "i2"), page.items.map { it.attachment.id })
        assertTrue(page.hasMore)
    }

    @Test
    fun `should say a window that is not full is all there is, and one that is exactly full too`() = runTest {
        // Given
        (1..2).forEach { n -> send("m$n", timestamp = n * 1_000L, items = listOf(item("i$n"))) }

        // When / Then
        assertFalse(repository.observeMedia(CONVERSATION_ID, NOW, limit = 3).first().hasMore)
        assertFalse(repository.observeMedia(CONVERSATION_ID, NOW, limit = 2).first().hasMore)
        assertTrue(repository.observeMedia(CONVERSATION_ID, NOW, limit = 1).first().hasMore)
    }

    @Test
    fun `should count a window of files and of link messages the same way`() = runTest {
        // Given
        (1..3).forEach { n -> send("m$n", timestamp = n * 1_000L, content = "https://example.com/$n", items = listOf(item("f$n", kind = "FILE", mediaType = "application/pdf"))) }

        // When
        val files = repository.observeFiles(CONVERSATION_ID, NOW, limit = 2).first()
        val links = repository.observeLinkMessages(CONVERSATION_ID, NOW, limit = 2).first()

        // Then
        assertEquals(listOf("f3", "f2"), files.items.map { it.attachment.id })
        assertTrue(files.hasMore)
        assertEquals(listOf("m3", "m2"), links.items.map { it.messageId })
        assertTrue(links.hasMore)
    }

    @Test
    fun `should read an item as the bubble does, with its message's time, sender and status`() = runTest {
        // Given
        send("m", timestamp = 5_000, status = "DELIVERED", sender = "did:key:zBob", expiresAt = NOW + 10, items = listOf(item("i", kind = "VIDEO", mediaType = "video/mp4", transferState = "REMOTE")))

        // When
        val entry = repository.observeMedia(CONVERSATION_ID, NOW, limit = 10).first().items.single()

        // Then
        assertEquals(AttachmentKind.VIDEO, entry.attachment.kind)
        assertEquals(TransferState.REMOTE, entry.attachment.transferState)
        assertEquals("m", entry.messageId)
        assertEquals("did:key:zBob", entry.senderId)
        assertEquals(MessageStatus.DELIVERED, entry.messageStatus)
        assertEquals(5_000, entry.timestamp)
        assertEquals(NOW + 10, entry.expiresAt)
    }

    @Test
    fun `should read a stored link preview and none for a message without one or with a broken one`() = runTest {
        // Given
        val stored = LinkPreviewCodec.encodeStored(LinkPreview(url = "https://example.com/a", title = "Title", description = "About", thumb = null, hasThumb = true))
        send("with", timestamp = 3_000, content = "https://example.com/a", linkPreview = stored)
        send("without", timestamp = 2_000, content = "https://example.com/b")
        send("broken", timestamp = 1_000, content = "https://example.com/c", linkPreview = "{not json")

        // When
        val byId = repository.observeLinkMessages(CONVERSATION_ID, NOW, limit = 10).first().items.associateBy { it.messageId }

        // Then
        val preview = byId.getValue("with").preview
        assertEquals("Title", preview?.title)
        assertEquals("About", preview?.description)
        assertTrue(preview?.hasThumb == true)
        assertNull(byId.getValue("without").preview)
        assertNull(byId.getValue("broken").preview)
    }

    private suspend fun send(
        id: String,
        timestamp: Long = 1_000,
        status: String = "SENT",
        sender: String = "did:key:zAna",
        content: String = "",
        expiresAt: Long? = null,
        linkPreview: String? = null,
        items: List<AttachmentEntity> = emptyList(),
    ) {
        database.messageDao().insertMessage(
            MessageEntity(
                id = id,
                wireId = id,
                conversationId = CONVERSATION_ID,
                senderId = sender,
                content = content,
                timestamp = timestamp,
                status = status,
                type = "TEXT",
                linkPreview = linkPreview,
                expiresAt = expiresAt,
            ),
        )
        if (items.isNotEmpty()) database.attachmentDao().insertAttachments(items.mapIndexed { index, item -> item.copy(messageId = id, conversationId = CONVERSATION_ID, messageTimestamp = timestamp, itemIndex = index) })
    }

    private fun item(
        id: String,
        kind: String = "IMAGE",
        mediaType: String = "image/jpeg",
        transferState: String = "AVAILABLE",
    ) = AttachmentEntity(
        id = id,
        messageId = "set by send",
        conversationId = "set by send",
        messageTimestamp = 0,
        itemIndex = 0,
        kind = kind,
        mediaType = mediaType,
        size = 1_000,
        paddedSize = 1_024,
        transferState = transferState,
    )

    private companion object {
        const val CONVERSATION_ID = "conversation-1"
        const val NOW = 1_000_000L
    }
}
