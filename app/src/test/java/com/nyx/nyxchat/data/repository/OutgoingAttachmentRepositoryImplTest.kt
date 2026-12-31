package com.nyx.nyxchat.data.repository

import com.nyx.nyxchat.data.attachments.SourceDescription
import com.nyx.nyxchat.data.attachments.media.VoiceDraft
import com.nyx.nyxchat.data.attachments.transfer.FakeAttachmentSources
import com.nyx.nyxchat.data.local.database.dao.AttachmentDao
import com.nyx.nyxchat.data.local.database.dao.ConversationDao
import com.nyx.nyxchat.data.local.database.dao.MessageDao
import com.nyx.nyxchat.data.local.database.entity.AttachmentEntity
import com.nyx.nyxchat.data.local.database.entity.AttachmentPreviewEntity
import com.nyx.nyxchat.data.local.database.entity.MessageEntity
import com.nyx.nyxchat.data.local.database.transaction.DatabaseTransactionRunner
import com.nyx.nyxchat.domain.attachment.model.AttachmentKind
import com.nyx.nyxchat.domain.attachment.model.OutgoingAttachment
import com.nyx.nyxchat.domain.attachment.model.OutgoingNames
import com.nyx.nyxchat.domain.attachment.model.TransferState
import com.nyx.nyxchat.domain.attachment.model.VoiceNoteDraft
import com.nyx.nyxchat.domain.model.AppError
import com.nyx.nyxchat.domain.model.Message
import com.nyx.nyxchat.domain.model.MessageStatus
import com.nyx.nyxchat.domain.model.MessageType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.doSuspendableAnswer
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import java.io.File
import java.io.IOException

/**
 * [OutgoingAttachmentRepositoryImpl] (`docs/protocols/attachments.md`, "On the device" step 1): the message row and one
 * `PREPARING` row per item, with its source, written in one transaction after the providers were
 * asked about each source; for a voice note, the message row, its one `ENCRYPTED`
 * item with the draft's key and file, and the waveform, in one transaction.
 */
class OutgoingAttachmentRepositoryImplTest {

    @get:Rule
    val folder = TemporaryFolder()

    private companion object {
        const val CONVERSATION_ID = "conversation-1"
        const val FIRST = "content://com.example.documents/document/1"
        const val SECOND = "content://com.example.documents/document/2"
        const val PHOTO = "content://media/picker/0/com.android.providers.media.photopicker/media/7"
        const val UNSIZED = "content://com.example.documents/document/3"
        const val VOICE_FILE = "3f0c6b1e-voice.nyxb"
        val VOICE_KEY = ByteArray(32) { (it + 1).toByte() }
        val VOICE_DIGEST = ByteArray(32) { (it + 100).toByte() }
    }

    private val events = mutableListOf<String>()
    private val messageDao: MessageDao = mock()
    private val conversationDao: ConversationDao = mock()
    private val attachmentDao: AttachmentDao = mock()
    private val sources = FakeAttachmentSources()
    private var storedMessage: MessageEntity? = null
    private var storedItems: List<AttachmentEntity> = emptyList()
    private var storedPreview: AttachmentPreviewEntity? = null

    /** The key of each item as it was inserted: the repository zeroes its copy afterwards. */
    private var insertedKeys: List<ByteArray?> = emptyList()

    /** Makes the item insert fail, as a full disk does. */
    private var failItems = false

    private val transaction = object : DatabaseTransactionRunner {
        override suspend fun <R> invoke(block: suspend () -> R): R {
            events += "begin"
            return block().also { events += "commit" }
        }
    }

    private val repository = OutgoingAttachmentRepositoryImpl(messageDao, conversationDao, attachmentDao, transaction, sources, Dispatchers.Unconfined)

    @Before
    fun setUp() = runTest {
        whenever(messageDao.insertMessage(any())).doSuspendableAnswer {
            events += "message"
            storedMessage = it.getArgument(0)
        }
        whenever(conversationDao.updateTimestamp(any(), any(), any())).doSuspendableAnswer {
            events += "timestamp"
        }
        whenever(attachmentDao.insertAttachments(anyOrNull())).doSuspendableAnswer {
            if (failItems) throw IOException("disk full")
            events += "items"
            storedItems = it.getArgument(0)
            insertedKeys = storedItems.map { item -> item.blobKey?.copyOf() }
        }
        whenever(attachmentDao.insertPreview(any())).doSuspendableAnswer {
            events += "preview"
            storedPreview = it.getArgument(0)
        }
        sources.add(FIRST, ByteArray(30_000), mediaType = "application/pdf", name = "Q3 report.pdf")
        sources.add(SECOND, ByteArray(10), mediaType = "Text/Plain; charset=utf-8", name = null)
    }

    @Test
    fun `should write the message SENDING and its items PREPARING in one transaction`() = runTest {
        // When
        val stored = repository.createMessage(message(), listOf(OutgoingAttachment(FIRST, AttachmentKind.FILE), OutgoingAttachment(SECOND, AttachmentKind.FILE)), OutgoingNames.PICKED)

        // Then - every write inside one transaction
        assertEquals(listOf("begin", "message", "timestamp", "items", "commit"), events)
        assertEquals(MessageStatus.SENDING, stored.status)
        assertEquals(MessageStatus.SENDING.name, storedMessage!!.status)
        assertEquals("caption", storedMessage!!.content)
        assertEquals(MessageType.FILE.name, storedMessage!!.type)

        // ...and the items, in order, each with its source and what the provider said
        assertEquals(listOf(0, 1), storedItems.map { it.itemIndex })
        assertEquals(setOf("m-1"), storedItems.map { it.messageId }.toSet())
        assertEquals("each item carries its message's conversation and time", setOf(storedMessage!!.conversationId), storedItems.map { it.conversationId }.toSet())
        assertEquals(setOf(storedMessage!!.timestamp), storedItems.map { it.messageTimestamp }.toSet())
        assertEquals(listOf(TransferState.PREPARING.name, TransferState.PREPARING.name), storedItems.map { it.transferState })
        assertEquals(listOf(FIRST, SECOND), storedItems.map { it.sourceUri })
        assertEquals("Q3 report.pdf", storedItems[0].filename)
        assertNull(storedItems[1].filename)
        assertEquals("application/pdf", storedItems[0].mediaType)
        assertEquals("a parameter is dropped and the type lowercased", "text/plain", storedItems[1].mediaType)
        assertEquals(30_000L, storedItems[0].size)
        assertEquals(listOf(FIRST, SECOND), sources.kept)
    }

    @Test
    fun `should write every chat's message and items in the one transaction`() = runTest {
        // When
        repository.createMessages(listOf(message(), message().copy(id = "m-2", conversationId = "other")), listOf(OutgoingAttachment(FIRST, AttachmentKind.FILE)), OutgoingNames.PICKED)

        // Then
        assertEquals(listOf("begin", "message", "timestamp", "items", "message", "timestamp", "items", "commit"), events)
        assertEquals("other", storedItems.single().conversationId)
        assertEquals("m-2", storedItems.single().messageId)
    }

    @Test
    fun `should claim octet-stream when the provider names no type a file may claim`() = runTest {
        // Given
        sources.descriptions[FIRST] = SourceDescription("x", null, 1)
        sources.descriptions[SECOND] = SourceDescription("y", "not a type", 1)

        // When
        repository.createMessage(message(), listOf(OutgoingAttachment(FIRST, AttachmentKind.FILE), OutgoingAttachment(SECOND, AttachmentKind.FILE)), OutgoingNames.PICKED)

        // Then
        assertEquals(listOf("application/octet-stream", "application/octet-stream"), storedItems.map { it.mediaType })
    }

    @Test
    fun `should keep the rows when the provider offers no lasting grant`() = runTest {
        // Given - a GET_CONTENT pick
        sources.persistable = false

        // When
        repository.createMessage(message(), listOf(OutgoingAttachment(FIRST, AttachmentKind.FILE)), OutgoingNames.PICKED)

        // Then - the item is prepared in this process, or fails as gone
        assertEquals(listOf(FIRST), storedItems.map { it.sourceUri })
    }

    // names

    @Test
    fun `should store no picked name in a whistle thread unless the user kept a file's, and none for a photo anywhere`() = runTest {
        // Given - a photo the provider names too
        sources.add(PHOTO, ByteArray(500), mediaType = "image/jpeg", name = "IMG_20261006_093012.jpg")
        val items = listOf(
            OutgoingAttachment(FIRST, AttachmentKind.FILE),
            OutgoingAttachment(SECOND, AttachmentKind.FILE, keepOriginalName = true),
            OutgoingAttachment(PHOTO, AttachmentKind.IMAGE, keepOriginalName = true),
        )
        sources.descriptions[SECOND] = SourceDescription("Kept name.txt", "text/plain", 10)

        // When - in a whistle thread
        repository.createMessage(message(), items, OutgoingNames.GENERIC)

        // Then - only the file the user kept the name of has one; the descriptor names the rest
        assertEquals(listOf(null, "Kept name.txt", null), storedItems.map { it.filename })

        // When - in a direct conversation
        repository.createMessage(message(), items, OutgoingNames.PICKED)

        // Then - every file keeps its picked name, the photo none
        assertEquals(listOf("Q3 report.pdf", "Kept name.txt", null), storedItems.map { it.filename })
    }

    @Test
    fun `should store the shown size of a picked photo or video, so its bubble has its shape while preparing`() = runTest {
        // Given - a portrait photo, a video, and a file the source also reports a size for
        sources.add(PHOTO, ByteArray(500), mediaType = "image/jpeg")
        sources.add(SECOND, ByteArray(500), mediaType = "video/mp4")
        sources.shownSizes[PHOTO] = 3024 to 4032
        sources.shownSizes[SECOND] = 1080 to 1920
        sources.shownSizes[FIRST] = 10 to 10

        // When
        repository.createMessage(
            message(),
            listOf(OutgoingAttachment(PHOTO, AttachmentKind.IMAGE), OutgoingAttachment(SECOND, AttachmentKind.VIDEO), OutgoingAttachment(FIRST, AttachmentKind.FILE)),
            OutgoingNames.PICKED,
        )

        // Then - the pictures carry theirs, the file none; the preparer overwrites them later
        assertEquals(listOf(3024, 1080, null), storedItems.map { it.width })
        assertEquals(listOf(4032, 1920, null), storedItems.map { it.height })
    }

    @Test
    fun `should store no size when the source does not say`() = runTest {
        sources.add(PHOTO, ByteArray(500), mediaType = "image/jpeg")

        repository.createMessage(message(), listOf(OutgoingAttachment(PHOTO, AttachmentKind.IMAGE)), OutgoingNames.PICKED)

        assertNull(storedItems.single().width)
        assertNull(storedItems.single().height)
    }

    @Test
    fun `should give a file's padded size from its provider's size, and none for a photo or an unsized file`() = runTest {
        // Given
        sources.add(PHOTO, ByteArray(500_000), mediaType = "image/jpeg")
        sources.add(UNSIZED, ByteArray(10), reportSize = false)

        // Then - 30 000 is under the 64 KiB floor
        assertEquals(65_536L, repository.paddedSizeOf(OutgoingAttachment(FIRST, AttachmentKind.FILE)))
        assertEquals(null, repository.paddedSizeOf(OutgoingAttachment(PHOTO, AttachmentKind.IMAGE)))
        assertEquals(null, repository.paddedSizeOf(OutgoingAttachment(UNSIZED, AttachmentKind.FILE)))
    }

    // voice notes

    @Test
    fun `should write the message SENDING, its ENCRYPTED voice item and the waveform in one transaction`() = runTest {
        // Given - a draft the recorder finalised
        val draft = voiceDraft()

        // When
        val stored = repository.createVoiceMessage(message(type = MessageType.AUDIO), draft)

        // Then - every write inside one transaction
        assertEquals(listOf("begin", "message", "timestamp", "items", "preview", "commit"), events)
        assertEquals(MessageStatus.SENDING, stored.status)
        assertEquals(MessageType.AUDIO.name, storedMessage!!.type)
        assertEquals("caption", storedMessage!!.content)

        // ...one item, encrypted already: what the draft holds, and no source to prepare from
        val item = storedItems.single()
        assertEquals("m-1", item.messageId)
        assertEquals(storedMessage!!.conversationId, item.conversationId)
        assertEquals(storedMessage!!.timestamp, item.messageTimestamp)
        assertEquals(0, item.itemIndex)
        assertEquals(AttachmentKind.VOICE.name, item.kind)
        assertEquals("audio/mp4", item.mediaType)
        assertEquals(TransferState.ENCRYPTED.name, item.transferState)
        assertEquals(VOICE_FILE, item.localFile)
        assertEquals(20_000L, item.size)
        assertEquals(20_480L, item.paddedSize)
        assertEquals(7_400L, item.durationMs)
        assertArrayEquals(VOICE_KEY, insertedKeys.single())
        assertArrayEquals(VOICE_DIGEST, item.digest)
        assertNull(item.sourceUri)
        assertNull(item.filename)
        assertNull(item.blobId)

        // ...and the waveform in its preview
        assertEquals(item.id, storedPreview!!.attachmentId)
        assertArrayEquals(byteArrayOf(4, 80, 160.toByte()), storedPreview!!.waveform)
        assertNull(storedPreview!!.thumb)
    }

    @Test
    fun `should leave the file to the row and no key in the draft once stored`() = runTest {
        // Given
        val key = VOICE_KEY.copyOf()
        val draft = voiceDraft(key)

        // When
        repository.createVoiceMessage(message(type = MessageType.AUDIO), draft)

        // Then - the draft can neither be sent again nor delete the row's file
        assertNull(draft.take())
        draft.discard()
        assertTrue(File(folder.root, VOICE_FILE).isFile)
        assertTrue("the draft's key is zeroed", key.all { it.toInt() == 0 })
        assertTrue("so is the copy handed to the row", storedItems.single().blobKey!!.all { it.toInt() == 0 })
    }

    @Test
    fun `should store nothing for a draft that was sent or discarded, whose file is gone, or that is not this device's`() = runTest {
        val sent = voiceDraft().also {
            it.take()
            it.sent()
        }
        val discarded = voiceDraft().also { it.discard() }
        val fileGone = voiceDraft().also { File(folder.root, VOICE_FILE).delete() }
        val foreign = object : VoiceNoteDraft {
            override val durationMs = 1L
            override val waveform = byteArrayOf(1)
            override val paddedSize = 1L
            override val playbackId = "draft-foreign"
            override fun discard() = Unit
        }

        for (draft in listOf(sent, discarded, fileGone, foreign)) {
            assertThrows(AppError.ValidationError::class.java) { kotlinx.coroutines.runBlocking { repository.createVoiceMessage(message(type = MessageType.AUDIO), draft) } }
        }
        assertEquals(emptyList<String>(), events)
    }

    @Test
    fun `should give the draft back when the rows are not stored`() = runTest {
        // Given - the insert fails
        failItems = true
        val draft = voiceDraft()

        // When
        assertThrows(IOException::class.java) { kotlinx.coroutines.runBlocking { repository.createVoiceMessage(message(type = MessageType.AUDIO), draft) } }

        // Then - it is the composer's again, file and key
        assertNotNull(draft.take())
        assertTrue(File(folder.root, VOICE_FILE).isFile)
    }

    private fun voiceDraft(key: ByteArray = VOICE_KEY.copyOf()): VoiceDraft {
        val file = File(folder.root, VOICE_FILE).apply { writeBytes(ByteArray(64)) }
        return VoiceDraft(VOICE_FILE, file, key, size = 20_000, paddedSize = 20_480, digest = VOICE_DIGEST, durationMs = 7_400, waveform = byteArrayOf(4, 80, 160.toByte()))
    }

    private fun message(type: MessageType = MessageType.FILE) = Message(
        id = "m-1",
        conversationId = CONVERSATION_ID,
        senderId = "did:peer:2.Ez6LSour",
        content = "caption",
        timestamp = 5_000,
        status = MessageStatus.SENDING,
        type = type,
    )
}
