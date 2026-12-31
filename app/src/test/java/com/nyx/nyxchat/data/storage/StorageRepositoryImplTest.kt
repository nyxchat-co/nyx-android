package com.nyx.nyxchat.data.storage

import androidx.room.Room
import com.nyx.nyxchat.constants.AppConstants
import com.nyx.nyxchat.data.attachments.AttachmentFileStore
import com.nyx.nyxchat.data.attachments.transfer.OutgoingAttachments
import com.nyx.nyxchat.data.attachments.transfer.ciphertextFile
import com.nyx.nyxchat.data.attachments.transfer.testItem
import com.nyx.nyxchat.data.attachments.transfer.transactionRunner
import com.nyx.nyxchat.data.local.database.TestAppDatabase
import com.nyx.nyxchat.data.local.database.dao.AttachmentDao
import com.nyx.nyxchat.data.local.database.entity.AttachmentEntity
import com.nyx.nyxchat.data.local.database.entity.ConversationEntity
import com.nyx.nyxchat.data.local.database.entity.MessageEntity
import com.nyx.nyxchat.data.local.database.entity.MessageRecipientEntity
import com.nyx.nyxchat.data.local.database.entity.MessageRecipientStatus
import com.nyx.nyxchat.data.navia.NaviaManager
import com.nyx.nyxchat.data.repository.MessageControlOps
import com.nyx.nyxchat.domain.attachment.model.TransferState
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.model.MessageStatus
import com.nyx.nyxchat.domain.model.ReplyKind
import com.nyx.nyxchat.domain.model.ReplyTo
import com.nyx.nyxchat.domain.model.ReplyToCodec
import com.nyx.nyxchat.domain.storage.AutoDeletePeriod
import com.nyx.nyxchat.domain.storage.MediaAge
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.mockito.AdditionalAnswers.delegatesTo
import org.mockito.kotlin.any
import org.mockito.kotlin.doSuspendableAnswer
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.spy
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Usage and deletion over an in-memory Room and temp directories: what each chat takes, what
 * "delete media older than" and "clear this chat" remove, and what auto-delete never touches.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class StorageRepositoryImplTest {
    @get:Rule
    val folder = TemporaryFolder()

    private lateinit var database: TestAppDatabase
    private lateinit var noBackupDir: File
    private lateinit var attachmentsDir: File
    private lateinit var dbFile: File
    private lateinit var cacheDir: File
    private lateinit var repository: StorageRepositoryImpl
    private val outgoing: OutgoingAttachments = mock()
    private val navia: NaviaManager = mock()
    private val compaction: DatabaseCompaction = mock()

    private val day = TimeUnit.DAYS.toMillis(1)
    private val now = 1_000 * day
    private val old = 10 * day
    private val recent = now - day

    @Before
    fun setUp() {
        database = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), TestAppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        noBackupDir = folder.newFolder("no_backup")
        attachmentsDir = File(noBackupDir, "attachments")
        dbFile = folder.newFile("nyx_encrypted.db").apply { writeBytes(ByteArray(1_000)) }
        cacheDir = folder.newFolder("cache")
        repository = repositoryOver(database.attachmentDao())
    }

    private fun repositoryOver(attachmentDao: AttachmentDao) = StorageRepositoryImpl(
        attachmentDao = attachmentDao,
        messageDao = database.messageDao(),
        conversationDao = database.conversationDao(),
        files = AttachmentFileStore({ emptyList() }, Dispatchers.Unconfined, { noBackupDir }),
        footprint = StorageFootprint({ listOf(dbFile) }, { listOf(cacheDir) }),
        transaction = database.transactionRunner(),
        outgoing = { outgoing },
        navia = { navia },
        compaction = compaction,
        clock = { now },
        ioDispatcher = Dispatchers.Unconfined,
    )

    @After
    fun tearDown() {
        database.close()
    }

    private suspend fun conversation(id: String, name: String, status: ConversationStatus = ConversationStatus.ACTIVE, type: ConversationType = ConversationType.GROUP) {
        database.conversationDao().insertConversation(
            ConversationEntity(id = id, displayName = name, participants = "[]", timestamp = 0, type = type.name, status = status.name, unreadCount = 4),
        )
    }

    private suspend fun message(
        id: String,
        conversationId: String,
        timestamp: Long = old,
        status: MessageStatus = MessageStatus.DELIVERED,
        type: String = "FILE",
        replyQuote: String? = null,
        wireId: String = id,
    ) {
        database.messageDao().insertMessage(
            MessageEntity(id = id, wireId = wireId, conversationId = conversationId, senderId = "did:peer:2.Ez6LSpeer", content = "", timestamp = timestamp, status = status.name, type = type, replyQuote = replyQuote),
        )
    }

    private suspend fun item(
        id: String,
        messageId: String,
        state: TransferState = TransferState.AVAILABLE,
        length: Long = 100,
        peerDeleteState: String? = null,
        peerFetchState: String? = null,
        uploadedAt: Long? = null,
        withBlob: Boolean = true,
        index: Int = 0,
    ): File {
        val file = ciphertextFile(attachmentsDir, "$id.nyxb", length)
        database.attachmentDao().insertAttachments(
            listOf(
                testItem(id, messageId, state, localFile = file.name, blobId = "blob-$id".takeIf { withBlob }, blobKey = ByteArray(32) { 1 }.takeIf { withBlob }, digest = ByteArray(32) { 2 }.takeIf { withBlob }, uploadedAt = uploadedAt, index = index)
                    .copy(peerDeleteState = peerDeleteState, peerFetchState = peerFetchState),
            ),
        )
        return file
    }

    private suspend fun attachment(id: String): AttachmentEntity? = database.attachmentDao().getAttachment(id)

    private suspend fun messageExists(id: String): Boolean = database.messageDao().getMessageById(id) != null

    // Usage

    @Test
    fun `totals split the database, the attachment files and the cache`() = runTest {
        ciphertextFile(attachmentsDir, "a.nyxb", 300)
        ciphertextFile(attachmentsDir, "b.nyxb", 200)
        ciphertextFile(attachmentsDir, "b.nyxb.part", 50)
        ciphertextFile(cacheDir, "image_cache/x", 40)
        ciphertextFile(noBackupDir, "tmp/v.mp4", 10)

        val totals = repository.totals()

        assertEquals(1_000L, totals.messagesBytes)
        assertEquals(550L, totals.mediaBytes)
        assertEquals(50L, totals.cacheBytes)
        assertEquals(1_600L, totals.totalBytes)
    }

    @Test
    fun `chats are sorted by media size and carry their message count`() = runTest {
        conversation("small", "Small")
        conversation("big", "Big")
        conversation("empty", "Empty")
        message("s1", "small")
        item("si", "s1", length = 300)
        message("b1", "big")
        message("b2", "big")
        message("b3", "big")
        item("bi", "b1", length = 700)

        val chats = repository.chatUsages()

        assertEquals(listOf("Big", "Small"), chats.map { it.name })
        assertEquals(3, chats[0].messageCount)
        assertEquals(700L, chats[0].mediaBytes)
        assertEquals(1, chats[1].messageCount)
        assertEquals(300L, chats[1].mediaBytes)
        assertEquals(700L, repository.chatUsage("big")?.mediaBytes)
        assertNull(repository.chatUsage("missing"))
    }

    @Test
    fun `a hidden chat is not in the per-chat list, and a visible one still is`() = runTest {
        conversation("shown", "Shown")
        conversation("secret", "Secret")
        database.conversationDao().setHidden(listOf("secret"), true)
        message("s1", "shown")
        item("si", "s1", length = 300)
        message("h1", "secret")
        item("hi", "h1", length = 900)

        val chats = repository.chatUsages()

        assertEquals(listOf("Shown"), chats.map { it.name })
    }

    // Delete media older than

    @Test
    fun `deleting old media removes the files, keeps the rows and ends a received item past the mediator's retention expired`() = runTest {
        conversation("c", "Chat")
        message("old", "c", timestamp = old)
        message("new", "c", timestamp = recent)
        val oldFile = item("old-item", "old", length = 120)
        val newFile = item("new-item", "new", length = 80)

        val removal = repository.removeMedia(MediaAge.DAYS_30.cutoff(now))

        assertEquals(1, removal.items)
        assertEquals(120L, removal.bytes)
        assertFalse(oldFile.exists())
        assertTrue(newFile.exists())
        // Both messages stay
        assertTrue(messageExists("old"))
        assertTrue(messageExists("new"))
        // Older than the 30 days the mediator keeps a blob: nothing to fetch, so "no longer available"
        val removed = attachment("old-item")!!
        assertEquals(TransferState.EXPIRED.name, removed.transferState)
        assertNull(removed.localFile)
        assertNotNull(removed.blobKey)
        assertEquals("blob-old-item", removed.blobId)
        assertEquals(TransferState.AVAILABLE.name, attachment("new-item")!!.transferState)
    }

    @Test
    fun `a received item the mediator still holds goes back to REMOTE, and our own settles expired`() = runTest {
        conversation("c", "Chat")
        message("received", "c", timestamp = recent)
        message("sent", "c", timestamp = recent, status = MessageStatus.SENT)
        item("received-item", "received")
        item("sent-item", "sent", state = TransferState.UPLOADED)

        val removal = repository.removeMedia(MediaAge.ALL.cutoff(now))

        assertEquals(2, removal.items)
        assertEquals(TransferState.REMOTE.name, attachment("received-item")!!.transferState)
        assertNull(attachment("received-item")!!.localFile)
        assertNotNull(attachment("received-item")!!.blobKey)
        // Ours is not downloaded again by anyone from here: expired, never a blank REMOTE tile
        assertEquals(TransferState.EXPIRED.name, attachment("sent-item")!!.transferState)
        assertNull(attachment("sent-item")!!.localFile)
        assertEquals(0L, repository.totals().mediaBytes)
    }

    @Test
    fun `a received item whose blob is exactly as old as the retention is expired`() = runTest {
        conversation("c", "Chat")
        message("edge", "c", timestamp = now - AppConstants.Attachments.BLOB_RETENTION_MS)
        item("edge-item", "edge")

        repository.removeMedia(MediaAge.ALL.cutoff(now))

        assertEquals(TransferState.EXPIRED.name, attachment("edge-item")!!.transferState)
    }

    @Test
    fun `only finished items are removed, whatever the other transfer states are`() = runTest {
        conversation("c", "Chat")
        val kept = TransferState.entries.filter { it != TransferState.AVAILABLE && it != TransferState.UPLOADED }
        kept.forEach { state ->
            message("m-$state", "c", timestamp = recent)
            item("i-$state", "m-$state", state = state)
        }

        val removal = repository.removeMedia(MediaAge.ALL.cutoff(now))

        assertEquals(0, removal.items)
        kept.forEach { state ->
            assertEquals(state.name, attachment("i-$state")!!.transferState)
            assertNotNull(attachment("i-$state")!!.localFile)
        }
    }

    @Test
    fun `media of a group message with a recipient copy still owed stays`() = runTest {
        conversation("c", "Chat")
        message("g", "c", timestamp = recent, status = MessageStatus.SENT)
        val owed = item("gi", "g", state = TransferState.UPLOADED)
        database.messageDao().insertRecipients(listOf(MessageRecipientEntity("g", "did:peer:2.Ez6LSa", MessageRecipientStatus.FAILED.name, 0)))

        val removal = repository.removeMedia(MediaAge.ALL.cutoff(now))

        assertEquals(0, removal.items)
        assertTrue(owed.exists())
    }

    @Test
    fun `deleting media of one chat leaves the other chats alone`() = runTest {
        conversation("a", "A")
        conversation("b", "B")
        message("ma", "a")
        message("mb", "b")
        item("ia", "ma")
        val other = item("ib", "mb")

        val removal = repository.removeMedia(MediaAge.ALL.cutoff(now), conversationId = "a")

        assertEquals(1, removal.items)
        assertTrue(other.exists())
        assertEquals(TransferState.AVAILABLE.name, attachment("ib")!!.transferState)
    }

    @Test
    fun `media of a message still sending or failed, or owed a whistle delete, stays`() = runTest {
        conversation("c", "Chat")
        message("sending", "c", status = MessageStatus.SENDING)
        message("failed", "c", status = MessageStatus.FAILED)
        message("owed", "c")
        val sending = item("i1", "sending", state = TransferState.UPLOADED)
        val failed = item("i2", "failed", state = TransferState.UPLOADED)
        val owed = item("i3", "owed", peerDeleteState = "PENDING")

        val removal = repository.removeMedia(MediaAge.ALL.cutoff(now))

        assertEquals(0, removal.items)
        assertTrue(sending.exists() && failed.exists() && owed.exists())
    }

    @Test
    fun `a whistle source's own item keeps its protection from a clear until the organisation reported on it`() = runTest {
        conversation("w", "Whistle", type = ConversationType.WHISTLE)
        message("unreported", "w", status = MessageStatus.SENT)
        val unreported = item("u", "unreported", state = TransferState.UPLOADED, uploadedAt = recent)
        message("done", "w", status = MessageStatus.SENT)
        val done = item("d", "done", state = TransferState.UPLOADED, peerDeleteState = "DONE", peerFetchState = "FETCHED", uploadedAt = recent)

        val removal = repository.removeMedia(MediaAge.ALL.cutoff(now))

        // The unfetched blob keeps its UPLOADED state and its file, so a clear keeps the message
        assertEquals(1, removal.items)
        assertTrue(unreported.exists())
        assertEquals(TransferState.UPLOADED.name, attachment("u")!!.transferState)
        assertFalse(done.exists())
        repository.clearChat("w")
        assertTrue(messageExists("unreported"))
    }

    @Test
    fun `media removal takes a whistle source's item once the organisation refused it`() = runTest {
        conversation("w", "Whistle", type = ConversationType.WHISTLE)
        message("refused", "w", status = MessageStatus.SENT)
        val refused = item("r", "refused", state = TransferState.UPLOADED, peerFetchState = "REFUSED", uploadedAt = recent)

        val removal = repository.removeMedia(MediaAge.ALL.cutoff(now))

        assertEquals(1, removal.items)
        assertFalse(refused.exists())
        assertEquals(TransferState.EXPIRED.name, attachment("r")!!.transferState)
    }

    // Clear this chat

    @Test
    fun `clearing a chat deletes its messages and media and keeps the conversation`() = runTest {
        conversation("a", "A")
        conversation("b", "B")
        message("a1", "a")
        message("a2", "a", timestamp = recent)
        message("b1", "b")
        val fileA = item("ia", "a1", length = 90)
        val fileB = item("ib", "b1")

        val cleared = repository.clearChat("a")

        assertEquals(2, cleared.messages)
        assertEquals(90L, cleared.mediaBytes)
        assertFalse(messageExists("a1") || messageExists("a2"))
        assertNull(attachment("ia"))
        assertFalse(fileA.exists())
        // The conversation stays, with nothing unread; the other chat is untouched
        assertEquals(0, database.conversationDao().getConversationById("a")!!.unreadCount)
        assertNotNull(database.conversationDao().getConversationById("a"))
        assertTrue(messageExists("b1"))
        assertTrue(fileB.exists())
        assertEquals(4, database.conversationDao().getConversationById("b")!!.unreadCount)
    }

    @Test
    fun `clearing a chat tombstones its messages but not its lines, and auto-delete the received ones only`() = runTest {
        conversation("a", "A")
        message("own", "a")
        message("line", "a", type = "SYSTEM")
        message("local-1", "a", wireId = "wire-1")
        message("local-2", "a", wireId = "wire-2", timestamp = recent)
        repository.clearChat("a")
        message("local-3", "a", wireId = "wire-3")
        message("own-old", "a")
        repository.autoDelete(AutoDeletePeriod.DAYS_30.cutoff(now)!!)

        val dao = database.messageDao()
        val peer = "did:peer:2.Ez6LSpeer"
        assertTrue(dao.isTombstoned(peer, "wire-1", now))
        assertTrue(dao.isTombstoned(peer, "wire-2", now))
        assertTrue(dao.isTombstoned(peer, "wire-3", now))
        assertTrue(dao.isTombstoned(peer, "own", now))
        assertFalse(dao.isTombstoned(peer, "line", now))
        assertFalse(dao.isTombstoned(peer, "own-old", now))
    }

    @Test
    fun `clearing a chat leaves a message still sending`() = runTest {
        conversation("a", "A")
        message("done", "a")
        message("sending", "a", status = MessageStatus.SENDING)
        val inFlight = item("i", "sending", state = TransferState.ENCRYPTED)

        repository.clearChat("a")

        assertFalse(messageExists("done"))
        assertTrue(messageExists("sending"))
        assertTrue(inFlight.exists())
    }

    @Test
    fun `clearing a chat leaves a message with a recipient copy still owed`() = runTest {
        conversation("a", "A")
        message("owed", "a", status = MessageStatus.SENT)
        database.messageDao().insertRecipients(listOf(MessageRecipientEntity("owed", "did:peer:2.Ez6LSa", MessageRecipientStatus.FAILED.name, 0)))
        message("done", "a")

        repository.clearChat("a")

        assertTrue(messageExists("owed"))
        assertFalse(messageExists("done"))
    }

    @Test
    fun `clearing a chat leaves an item whose whistle blob delete is pending`() = runTest {
        conversation("w", "Whistle", type = ConversationType.WHISTLE)
        message("owed", "w", status = MessageStatus.SENT)
        val file = item("oi", "owed", state = TransferState.UPLOADED, peerDeleteState = "PENDING")

        repository.clearChat("w")

        assertTrue(messageExists("owed"))
        assertTrue(file.exists())
    }

    @Test
    fun `clearing a whistle keeps our own items the organisation can still fetch`() = runTest {
        conversation("w", "Whistle", type = ConversationType.WHISTLE)
        message("unreported", "w", status = MessageStatus.SENT)
        item("u", "unreported", state = TransferState.UPLOADED, uploadedAt = recent)
        message("none", "w", status = MessageStatus.SENT)
        item("n", "none", state = TransferState.UPLOADED, peerFetchState = "NONE", uploadedAt = recent)
        message("done", "w", status = MessageStatus.SENT)
        item("d", "done", state = TransferState.UPLOADED, peerDeleteState = "DONE", peerFetchState = "FETCHED", uploadedAt = recent)
        message("refused", "w", status = MessageStatus.SENT)
        item("r", "refused", state = TransferState.UPLOADED, peerFetchState = "REFUSED", uploadedAt = recent)
        message("old", "w", status = MessageStatus.SENT)
        item("o", "old", state = TransferState.UPLOADED, uploadedAt = now - AppConstants.Attachments.BLOB_RETENTION_MS - day)

        repository.clearChat("w")

        assertTrue(messageExists("unreported"))
        assertTrue(messageExists("none"))
        assertFalse(messageExists("done"))
        // No fetch can follow a refusal or the mediator's retention
        assertFalse(messageExists("refused"))
        assertFalse(messageExists("old"))
    }

    @Test
    fun `clearing a chat cancels a failed message with items, so its uploaded blobs are deleted`() = runTest {
        conversation("a", "A")
        message("failed", "a", status = MessageStatus.FAILED)
        item("fi", "failed", state = TransferState.FAILED)
        message("failed-text", "a", status = MessageStatus.FAILED, type = "TEXT")
        whenever(outgoing.cancel("failed")).thenReturn(true)

        val cleared = repository.clearChat("a")

        verify(outgoing).cancel("failed")
        // The text message is a row delete, the failed one went through cancel (a mock here, so its row stays)
        assertFalse(messageExists("failed-text"))
        assertEquals(2, cleared.messages)
    }

    @Test
    fun `clearing a chat deletes the copy a sent item is encrypted again from`() = runTest {
        conversation("a", "A")
        message("m", "a", status = MessageStatus.SENT)
        val copy = ciphertextFile(attachmentsDir, "copy.nyxb", 40)
        database.attachmentDao().insertAttachments(listOf(testItem("ci", "m", TransferState.UPLOADED).copy(sourceUri = copy.name)))

        repository.clearChat("a")

        assertFalse(copy.exists())
    }

    // Auto-delete

    @Test
    fun `auto-delete takes old media first, then old messages, and respects every exclusion`() = runTest {
        conversation("c", "Chat")
        conversation("pending-whistle", "Whistle", status = ConversationStatus.PENDING, type = ConversationType.WHISTLE)
        // Taken
        message("plain-old", "c")
        message("media-old", "c")
        val mediaFile = item("media-item", "media-old", length = 60)
        // Kept: newer than the cutoff
        message("recent", "c", timestamp = recent)
        // Kept: never sent and not delivered
        message("sending", "c", status = MessageStatus.SENDING)
        message("failed", "c", status = MessageStatus.FAILED)
        // Kept: system state the chat shows
        message("system", "c", type = "SYSTEM")
        // Kept: a whistle waiting to be accepted
        message("whistle", "pending-whistle")
        // Kept: a whistle blob the mediator is still owed a delete of
        message("owed", "c")
        val owedFile = item("owed-item", "owed", peerDeleteState = "PENDING")
        // Kept: an item still downloading
        message("downloading", "c")
        val downloadingFile = item("downloading-item", "downloading", state = TransferState.DOWNLOADING)

        val result = repository.autoDelete(AutoDeletePeriod.DAYS_30.cutoff(now)!!)

        assertEquals(1, result.media.items)
        assertEquals(60L, result.media.bytes)
        assertEquals(2, result.messages)
        assertFalse(messageExists("plain-old"))
        assertFalse(messageExists("media-old"))
        assertFalse(mediaFile.exists())
        assertNull(attachment("media-item"))
        listOf("recent", "sending", "failed", "system", "whistle", "owed", "downloading").forEach {
            assertTrue("$it must stay", messageExists(it))
        }
        assertTrue(owedFile.exists() && downloadingFile.exists())
        // Never the conversation itself, and its unread count only comes down
        assertNotNull(database.conversationDao().getConversationById("c"))
        assertNotNull(database.conversationDao().getConversationById("pending-whistle"))
    }

    @Test
    fun `auto-delete keeps a message with a recipient copy still owed`() = runTest {
        conversation("c", "Chat")
        message("owed", "c", status = MessageStatus.SENT)
        database.messageDao().insertRecipients(listOf(MessageRecipientEntity("owed", "did:peer:2.Ez6LSa", MessageRecipientStatus.SENDING.name, 0)))

        repository.autoDelete(AutoDeletePeriod.DAYS_30.cutoff(now)!!)

        assertTrue(messageExists("owed"))
    }

    @Test
    fun `auto-delete keeps a whistle source's own item the organisation can still fetch`() = runTest {
        conversation("w", "Whistle", type = ConversationType.WHISTLE)
        message("unreported", "w", status = MessageStatus.SENT)
        val unreported = item("u", "unreported", state = TransferState.UPLOADED, uploadedAt = recent)
        message("done", "w", status = MessageStatus.SENT)
        val done = item("d", "done", state = TransferState.UPLOADED, peerDeleteState = "DONE", peerFetchState = "FETCHED", uploadedAt = recent)

        val result = repository.autoDelete(AutoDeletePeriod.DAYS_30.cutoff(now)!!)

        // The unfetched blob keeps its message, its row and its file; the finished one goes
        assertEquals(1, result.messages)
        assertTrue(messageExists("unreported"))
        assertTrue(unreported.exists())
        assertEquals(TransferState.UPLOADED.name, attachment("u")!!.transferState)
        assertFalse(messageExists("done"))
        assertFalse(done.exists())
    }

    @Test
    fun `auto-delete takes a whistle source's item the organisation refused, expired or found corrupt`() = runTest {
        conversation("w", "Whistle", type = ConversationType.WHISTLE)
        val files = listOf("REFUSED", "EXPIRED", "CORRUPT").map { report ->
            message(report, "w", status = MessageStatus.SENT)
            item(report, report, state = TransferState.UPLOADED, peerFetchState = report, uploadedAt = recent)
        }

        val result = repository.autoDelete(AutoDeletePeriod.DAYS_30.cutoff(now)!!)

        // No fetch and no blob delete can follow, so nothing keeps the message or the file on the phone
        assertEquals(3, result.messages)
        assertFalse(messageExists("REFUSED") || messageExists("EXPIRED") || messageExists("CORRUPT"))
        assertTrue(files.none { it.exists() })
    }

    @Test
    fun `auto-delete takes a whistle source's unreported item once the mediator no longer keeps its blob`() = runTest {
        conversation("w", "Whistle", type = ConversationType.WHISTLE)
        message("stale", "w", status = MessageStatus.SENT)
        val stale = item("s", "stale", state = TransferState.UPLOADED, uploadedAt = now - AppConstants.Attachments.BLOB_RETENTION_MS - day)
        message("unstamped", "w", status = MessageStatus.SENT)
        val unstamped = item("n", "unstamped", state = TransferState.UPLOADED)

        val result = repository.autoDelete(AutoDeletePeriod.DAYS_30.cutoff(now)!!)

        // Without an upload time the message's own time stands for it
        assertEquals(2, result.messages)
        assertFalse(messageExists("stale") || messageExists("unstamped"))
        assertFalse(stale.exists() || unstamped.exists())
    }

    @Test
    fun `auto-delete still takes our own uploaded item of an ordinary chat`() = runTest {
        conversation("c", "Chat")
        message("mine", "c", status = MessageStatus.SENT)
        val file = item("m", "mine", state = TransferState.UPLOADED, peerDeleteState = null)

        repository.autoDelete(AutoDeletePeriod.DAYS_30.cutoff(now)!!)

        assertFalse(messageExists("mine"))
        assertFalse(file.exists())
    }

    @Test
    fun `auto-delete clamps the unread count to what is left`() = runTest {
        conversation("c", "Chat")
        // A received message carries the sender's id, which is not the local one
        message("old-unread", "c", wireId = "wire-old")
        message("new-unread", "c", timestamp = recent, wireId = "wire-new")

        repository.autoDelete(AutoDeletePeriod.DAYS_30.cutoff(now)!!)

        // Two non-READ messages were there, one is left: 4 unread was stale, 1 is the most it can be
        assertEquals(1, database.conversationDao().getConversationById("c")!!.unreadCount)
    }

    // Freeing space

    @Test
    fun `a failure half way through removing media still deletes the files of the rows already moved`() = runTest {
        conversation("c", "Chat")
        message("m", "c")
        val first = item("i1", "m")
        val second = item("i2", "m", index = 1)
        val real = database.attachmentDao()
        var calls = 0
        val failing = mock<AttachmentDao>(defaultAnswer = delegatesTo(real))
        doSuspendableAnswer {
            if (++calls == 2) throw IllegalStateException("disk")
            real.markMediaRemoved(it.getArgument(0), it.getArgument(1), it.getArgument(2), it.getArgument(3), it.getArgument(4))
        }.whenever(failing).markMediaRemoved(any(), any(), any(), any(), any())

        runCatching { repositoryOver(failing).removeMedia(MediaAge.ALL.cutoff(now)) }

        val moved = listOf("i1" to first, "i2" to second).filter { (id, _) -> attachment(id)!!.localFile == null }
        assertEquals(1, moved.size)
        assertFalse(moved.single().second.exists())
        assertEquals(1, listOf(first, second).count { it.exists() })
    }

    @Test
    fun `a pass that deleted something compacts the database, and one that deleted nothing does not`() = runTest {
        conversation("c", "Chat")
        repository.clearChat("c")
        verify(compaction, never()).compact()

        message("m", "c")
        repository.clearChat("c")
        verify(compaction).compact()
    }

    @Test
    fun `a group copy waiting for a session is owed, so clear, auto-delete and media removal keep it`() = runTest {
        conversation("a", "A")
        message("waiting", "a", status = MessageStatus.SENT)
        val file = item("wi", "waiting", state = TransferState.UPLOADED)
        database.messageDao().insertRecipients(listOf(MessageRecipientEntity("waiting", "did:peer:2.Ez6LSa", MessageRecipientStatus.AWAITING_SESSION.name, 0)))

        repository.clearChat("a")
        repository.autoDelete(now)
        val removal = repository.removeMedia(MediaAge.ALL.cutoff(now))

        assertTrue(messageExists("waiting"))
        assertEquals(0, removal.items)
        assertTrue(file.exists())
    }

    @Test
    fun `media with no blob, a note to self item, is deleted and ends expired`() = runTest {
        conversation("n", "Note", type = ConversationType.NOTE_TO_SELF)
        message("m", "n")
        val file = item("ni", "m", withBlob = false)

        val removal = repository.removeMedia(MediaAge.ALL.cutoff(now))

        assertEquals(1, removal.items)
        assertFalse(file.exists())
        assertEquals(TransferState.EXPIRED.name, attachment("ni")!!.transferState)
        assertNull(attachment("ni")!!.blobId)
    }

    @Test
    fun `clear and auto-delete turn the quote of a deleted message into original not found and drop its packed copy`() = runTest {
        val peer = "did:peer:2.Ez6LSpeer"
        val actions = mapOf<String, suspend (String) -> Unit>(
            "clear" to { chat -> repository.clearChat(chat) },
            "auto" to { _ -> repository.autoDelete(MediaAge.DAYS_30.cutoff(now)) },
        )
        for ((name, run) in actions) {
            val chat = "chat-$name"
            conversation(chat, name)
            message("gone-$name", chat, timestamp = old)
            message("kept-$name", chat, timestamp = recent)
            // Newer than the cutoff, so auto-delete keeps it; the clear takes it too and then the row is not there to read
            val quoteOfGone = ReplyToCodec.encode(ReplyTo("gone-$name", peer, ReplyKind.TEXT, "hello"))
            val quoteOfKept = ReplyToCodec.encode(ReplyTo("kept-$name", peer, ReplyKind.TEXT, "stay"))
            message("reply-$name", chat, timestamp = recent, status = MessageStatus.SENDING, replyQuote = quoteOfGone)
            message("other-$name", chat, timestamp = recent, status = MessageStatus.SENDING, replyQuote = quoteOfKept)

            run(chat)

            assertFalse(messageExists("gone-$name"))
            assertNull(ReplyToCodec.decode(database.messageDao().getMessageById("reply-$name")!!.replyQuote)!!.text)
            if (name == "auto") assertEquals(quoteOfKept, database.messageDao().getMessageById("other-$name")!!.replyQuote)
            verify(navia).removeIfOpen(MessageControlOps.PACKED_CATEGORY, "gone-$name")
        }
    }

    @Test
    fun `a received message has no packed copy to remove, and the quotes are read once per chat`() = runTest {
        conversation("c", "Chat")
        database.messageDao().insertMessage(
            MessageEntity(id = "local", wireId = "wire", conversationId = "c", senderId = "did:peer:2.Ez6LSpeer", content = "", timestamp = old, status = MessageStatus.DELIVERED.name, type = "FILE"),
        )
        val quote = ReplyToCodec.encode(ReplyTo("wire", "did:peer:2.Ez6LSpeer", ReplyKind.TEXT, "hello"))
        message("reply", "c", timestamp = recent, status = MessageStatus.SENDING, replyQuote = quote)
        val spy = spy(database.messageDao())
        val counting = StorageRepositoryImpl(
            attachmentDao = database.attachmentDao(),
            messageDao = spy,
            conversationDao = database.conversationDao(),
            files = AttachmentFileStore({ emptyList() }, Dispatchers.Unconfined, { noBackupDir }),
            footprint = StorageFootprint({ listOf(dbFile) }, { listOf(cacheDir) }),
            transaction = database.transactionRunner(),
            outgoing = { outgoing },
            navia = { navia },
            compaction = compaction,
            clock = { now },
            ioDispatcher = Dispatchers.Unconfined,
        )

        counting.clearChat("c")

        verify(navia, never()).removeIfOpen(any(), any())
        verify(spy, never()).getQuotingRows(any(), any())
        verify(spy).getQuotingRowsOf("c")
        assertNull(ReplyToCodec.decode(database.messageDao().getMessageById("reply")!!.replyQuote)!!.text)
    }
}
