package com.nyx.nyxchat.data.attachments.transfer

import androidx.room.Room
import com.nyx.nyxchat.data.attachments.AttachmentFileStore
import com.nyx.nyxchat.data.attachments.crypto.BlobCipher
import com.nyx.nyxchat.data.attachments.media.FakeVideoTranscoder
import com.nyx.nyxchat.data.attachments.media.ImageReencoder
import com.nyx.nyxchat.data.attachments.media.Thumbnailer
import com.nyx.nyxchat.data.local.database.TestAppDatabase
import com.nyx.nyxchat.data.local.database.entity.AttachmentEntity
import com.nyx.nyxchat.domain.attachment.model.AttachmentKind
import com.nyx.nyxchat.domain.attachment.model.TransferState
import com.nyx.nyxchat.domain.model.ConversationType
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.random.Random

/**
 * One picked source sent to several chats at once ("Share to"): the first preparation gives the other chats' rows a
 * copy of what it read, so the source is read once and its read grant is not needed after that
 * (`docs/protocols/attachments.md`, "On the device").
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class SharedSourceCopiesTest {

    private companion object {
        const val SOURCE = "content://com.example.documents/document/42"
        const val FIRST = "item-first"
        const val SECOND = "item-second"
        const val THIRD = "item-third"
    }

    @get:Rule
    val folder = TemporaryFolder()

    private lateinit var database: TestAppDatabase
    private lateinit var store: TransferStore
    private val sources = FakeAttachmentSources()
    private val cipher = BlobCipher()
    private lateinit var noBackupDir: File
    private val content = Random(7).nextBytes(70_000)

    @Before
    fun setUp() = runTest {
        database = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), TestAppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        store = TransferStore(database.attachmentDao(), database.messageDao(), database.transactionRunner())
        noBackupDir = folder.newFolder("no_backup")
        sources.add(SOURCE, content)
    }

    @After
    fun tearDown() {
        database.close()
    }

    private fun TestScope.files() = AttachmentFileStore({ emptyList() }, StandardTestDispatcher(testScheduler), { noBackupDir })

    private fun TestScope.preparer() = ItemPreparer(store, sources, files(), cipher, ImageReencoder(), Thumbnailer(), FakeVideoTranscoder(), { true }, FixedMediaQuality(), StandardTestDispatcher(testScheduler))

    /** A `PREPARING` item of [SOURCE] in a message of its own, in a chat of its own. */
    private suspend fun picked(id: String, type: ConversationType = ConversationType.DIRECT, kind: AttachmentKind = AttachmentKind.FILE): AttachmentEntity {
        database.conversationDao().insertConversation(testConversation(id = "chat-$id", type = type))
        database.messageDao().insertMessage(testMessage("message-$id", conversationId = "chat-$id"))
        val row = testItem(id, "message-$id", TransferState.PREPARING, size = content.size.toLong(), sourceUri = SOURCE)
            .copy(conversationId = "chat-$id", kind = kind.name)
        database.attachmentDao().insertAttachments(listOf(row))
        return row
    }

    private suspend fun stored(id: String) = database.attachmentDao().getAttachment(id)!!

    private fun filesOnDisk() = File(noBackupDir, "attachments").list().orEmpty().toSet()

    private fun decrypt(item: AttachmentEntity): ByteArray {
        val output = ByteArrayOutputStream()
        File(File(noBackupDir, "attachments"), item.localFile!!).inputStream().use { cipher.decrypt(it, output, item.blobKey!!, item.size, item.paddedSize, item.digest!!) }
        return output.toByteArray()
    }

    @Test
    fun `should prepare every chat of a share when the source can be read for the first alone`() = runTest {
        val rows = listOf(picked(FIRST), picked(SECOND), picked(THIRD, ConversationType.GROUP))

        assertTrue(preparer().prepare(rows[0]) is PrepareOutcome.Prepared)
        // The share's read grant ends with its task, and the first chat's message is deleted
        sources.granted.clear()
        val first = stored(FIRST)
        database.messageDao().deleteMessage(database.messageDao().getMessageById(first.messageId)!!)
        files().deleteFiles(TransferStore.filesOf(first))

        // The pass still holds the rows as it read them, with the URI
        listOf(rows[1], rows[2]).forEach { assertTrue(it.id, preparer().prepare(it) is PrepareOutcome.Prepared) }

        val prepared = listOf(stored(SECOND), stored(THIRD))
        prepared.forEach { assertArrayEquals(it.id, content, decrypt(it)) }
        val keys = (prepared + first).map { it.blobKey!!.toList() }
        assertEquals("a key of its own for each chat", 3, keys.distinct().size)
        assertEquals("and a file of its own, with no copy left over", prepared.map { it.localFile!! }.toSet(), filesOnDisk())
    }

    @Test
    fun `should give the others their copy when the first is deleted while it is read`() = runTest {
        val first = picked(FIRST)
        val second = picked(SECOND)
        sources.onOpen = { _, stream ->
            sources.onOpen = { _, same -> same }
            runBlocking { database.messageDao().deleteMessage(database.messageDao().getMessageById(first.messageId)!!) }
            stream
        }

        preparer().prepare(first)
        sources.granted.clear()

        assertTrue(preparer().prepare(second) is PrepareOutcome.Prepared)
        assertArrayEquals(content, decrypt(stored(SECOND)))
        assertEquals(setOf(stored(SECOND).localFile), filesOnDisk())
    }

    @Test
    fun `should leave the others reading the source when the first fails`() = runTest {
        val first = picked(FIRST)
        val second = picked(SECOND)
        sources.onOpen = { _, _ ->
            sources.onOpen = { _, same -> same }
            throw SecurityException("this read alone")
        }

        assertTrue(preparer().prepare(first) is PrepareOutcome.Failed)

        assertEquals(SOURCE, stored(SECOND).sourceUri)
        assertTrue(preparer().prepare(second) is PrepareOutcome.Prepared)
    }

    @Test
    fun `should let a source go when a preparation that waits for it is cancelled`() = runTest {
        val row = picked(FIRST)
        val release = CompletableDeferred<Unit>()
        val holder = launch { store.holdingSource(SOURCE) { release.await() } }
        val waiting = launch { preparer().prepare(row) }
        runCurrent()

        waiting.cancelAndJoin()
        release.complete(Unit)
        holder.join()

        assertTrue(preparer().prepare(row) is PrepareOutcome.Prepared)
        assertFalse("nothing keeps the picked source", store.isHoldingSource(SOURCE))
    }

    @Test
    fun `should copy neither for the other kind of item nor to or from a whistle thread`() = runTest {
        val first = picked(FIRST)
        picked(SECOND, kind = AttachmentKind.IMAGE)
        picked(THIRD, ConversationType.WHISTLE)

        preparer().prepare(first)

        assertEquals("a photo is re-encoded, a file is not", SOURCE, stored(SECOND).sourceUri)
        assertEquals("a whistle thread has its own geometry", SOURCE, stored(THIRD).sourceUri)
        assertEquals(setOf(stored(FIRST).localFile), filesOnDisk())
    }

    @Test
    fun `should read the source once when two chats are prepared side by side`() = runBlocking {
        val rows = listOf(picked(FIRST), picked(SECOND))
        val opens = AtomicInteger()
        val another = CountDownLatch(1)
        // The first read is held until another one starts, or for long enough for one to have
        sources.onOpen = { _, stream ->
            if (opens.incrementAndGet() == 1) another.await(2, TimeUnit.SECONDS) else another.countDown()
            stream
        }
        val files = AttachmentFileStore({ emptyList() }, Dispatchers.IO, { noBackupDir })

        // Two lanes at once, as at Maximum, each with a preparer of its own
        val outcomes = rows.map { row ->
            async(Dispatchers.IO) { ItemPreparer(store, sources, files, cipher, ImageReencoder(), Thumbnailer(), FakeVideoTranscoder(), { true }, FixedMediaQuality(), Dispatchers.IO).prepare(row) }
        }.awaitAll()

        outcomes.forEach { assertTrue("$it", it is PrepareOutcome.Prepared) }
        assertEquals(1, opens.get())
        val prepared = listOf(stored(FIRST), stored(SECOND))
        prepared.forEach { assertArrayEquals(it.id, content, decrypt(it)) }
        assertEquals(prepared.map { it.localFile!! }.toSet(), filesOnDisk())
    }
}
