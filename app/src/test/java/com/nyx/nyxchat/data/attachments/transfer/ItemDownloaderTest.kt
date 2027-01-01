package com.nyx.nyxchat.data.attachments.transfer

import androidx.room.Room
import com.nyx.nyxchat.data.attachments.AttachmentFileStore
import com.nyx.nyxchat.data.attachments.control.BlobControlFailure
import com.nyx.nyxchat.data.attachments.crypto.NyxBlob
import com.nyx.nyxchat.data.local.database.TestAppDatabase
import com.nyx.nyxchat.data.local.database.entity.AttachmentEntity
import com.nyx.nyxchat.domain.attachment.model.TransferState
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.websocket.model.ControlResult
import com.nyx.nyxchat.domain.websocket.model.NackCode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import kotlin.random.Random

/**
 * The download of one received item (`docs/protocols/attachments.md`, "On the device"), against fakes of the
 * grant requests and the GETs: a grant, then a GET from the `.part` offset, verified chunk by chunk
 * as the bytes land and checked whole at the end, then the rename and `AVAILABLE`. Every way the
 * object can be wrong ends `CORRUPT` with its file gone; a blob the mediator no longer has ends
 * `EXPIRED`; a blob this device already holds is never asked for again. A grant is kept for the
 * item's next attempt while it lasts, within a budget per run, and a device that does not
 * take the bytes is never mistaken for a verified object.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class ItemDownloaderTest {

    private companion object {
        const val MESSAGE_ID = "received-1"
        const val ITEM_ID = "item-1"
        const val LOCAL_FILE = "downloaded.nyxb"
    }

    @get:Rule
    val folder = TemporaryFolder()

    private lateinit var database: TestAppDatabase
    private lateinit var store: DownloadStore
    private lateinit var noBackupDir: File
    private val grants = FakeBlobGrants()
    private val downloads = FakeBlobDownloads()
    private var usable = true

    /** The elapsed-time clock grants are kept by. */
    private var now = 1_000_000L

    /** How the downloader opens the `.part`: lets a test make the device fail. */
    private var openPart: (File, Boolean) -> FileOutputStream = ::FileOutputStream

    /** Three chunks of content, so chunk order and the final flag matter. */
    private val sealed = sealObject(Random(42).nextBytes(150_000))

    @Before
    fun setUp() = runTest {
        database = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), TestAppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        store = DownloadStore(database.attachmentDao(), database.messageDao(), database.conversationDao(), database.transactionRunner())
        noBackupDir = folder.newFolder("no_backup")
        database.conversationDao().insertConversation(testConversation())
        database.messageDao().insertMessage(testReceivedMessage(MESSAGE_ID))
    }

    @After
    fun tearDown() {
        database.close()
    }

    private fun TestScope.downloader(whistleLanes: WhistleBlobLanes = NoWhistleBlobLanes) = ItemDownloader(
        store = store,
        grants = grants,
        downloads = downloads,
        files = AttachmentFileStore({ emptyList() }, StandardTestDispatcher(testScheduler), { noBackupDir }),
        session = { usable },
        ioDispatcher = StandardTestDispatcher(testScheduler),
        openPart = { file, append -> openPart(file, append) },
        clock = { now },
        whistleLanes = whistleLanes,
    )

    /**
     * A device with room for [limit] bytes of the file: a write past it writes what fits and fails,
     * as `ENOSPC` does, or, when [silently], drops the rest with no error.
     */
    private fun deviceFullAt(limit: Long, silently: Boolean = false): (File, Boolean) -> FileOutputStream = { file, append ->
        val start = if (append) file.length() else 0L
        object : FileOutputStream(file, append) {
            private var length = start

            override fun write(b: ByteArray, off: Int, len: Int) {
                val room = (limit - length).coerceIn(0, len.toLong()).toInt()
                if (room > 0) super.write(b, off, room)
                length += room
                if (room < len && !silently) throw IOException("No space left on device")
            }

            override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)
        }
    }

    private suspend fun downloading(item: AttachmentEntity = testReceivedItem(ITEM_ID, MESSAGE_ID, TransferState.DOWNLOADING, sealed, localFile = LOCAL_FILE)): AttachmentEntity {
        database.attachmentDao().insertAttachments(listOf(item))
        return item
    }

    private suspend fun stored(id: String = ITEM_ID) = database.attachmentDao().getAttachment(id)!!

    private fun finalFile(name: String = LOCAL_FILE) = File(noBackupDir, "attachments/$name")

    private fun partFile(name: String = LOCAL_FILE) = File(noBackupDir, "attachments/$name.part")

    private fun assertNoFiles(name: String = LOCAL_FILE) {
        assertFalse("the final file is left", finalFile(name).exists())
        assertFalse("the .part is left", partFile(name).exists())
    }

    // the happy path

    @Test
    fun `should record what the object's first bytes are once it is AVAILABLE`() = runTest {
        // Given - a PDF by its first bytes, claimed as one
        val pdf = sealObject("%PDF-1.7\n".toByteArray(Charsets.US_ASCII) + Random(3).nextBytes(20_000))
        downloading(testReceivedItem(ITEM_ID, MESSAGE_ID, TransferState.DOWNLOADING, pdf, localFile = LOCAL_FILE))
        grants.grantDownload(pdf.ciphertextSize)
        downloads.serve(pdf.bytes)

        // When
        val outcome = downloader().download(ITEM_ID)

        // Then - the sniffed type is in the row for the bubble to hold against the claim
        assertEquals(DownloadOutcome.Settled(TransferState.AVAILABLE), outcome)
        assertEquals("application/pdf", stored().sniffedType)
    }

    @Test
    fun `should ask for a grant, GET the object, verify it, rename it and become AVAILABLE`() = runTest {
        // Given
        downloading()
        grants.grantDownload(sealed.ciphertextSize)
        downloads.serve(sealed.bytes)

        // When
        val outcome = downloader().download(ITEM_ID)

        // Then - one grant for this blob at its ct_size over the relay, one GET from the start
        assertEquals(DownloadOutcome.Settled(TransferState.AVAILABLE), outcome)
        assertEquals(listOf(Triple(TEST_BLOB_ID, sealed.ciphertextSize, listOf(BlobTransport.RELAY))), grants.downloadRequests)
        assertEquals(listOf(0L), downloads.offsets)
        val item = stored()
        assertEquals(TransferState.AVAILABLE.name, item.transferState)
        assertEquals(sealed.ciphertextSize, item.transferredBytes)
        assertEquals(LOCAL_FILE, item.localFile)
        assertArrayEquals("the ciphertext is kept exactly as it came", sealed.bytes, finalFile().readBytes())
        assertFalse(partFile().exists())
    }

    @Test
    fun `should name a file in the row before it writes one`() = runTest {
        // Given - an item that has never had a file
        downloading(testReceivedItem(ITEM_ID, MESSAGE_ID, TransferState.DOWNLOADING, sealed, localFile = null))
        grants.grantDownload(sealed.ciphertextSize)
        var namedFirst: String? = null
        downloads.onGet = { namedFirst = stored().localFile }
        downloads.serve(sealed.bytes)

        // When
        downloader().download(ITEM_ID)

        // Then - named by a random local id, never by the blob id
        val name = stored().localFile!!
        assertEquals(name, namedFirst)
        assertTrue(name.endsWith(".nyxb"))
        assertFalse(TEST_BLOB_ID in name)
        assertArrayEquals(sealed.bytes, finalFile(name).readBytes())
    }

    @Test
    fun `should resume from the part an earlier attempt stored, with a ranged GET from its end`() = runTest {
        // Given - an earlier attempt stored part of the object, cut inside the second chunk
        downloading()
        val cut = 100_003
        partFile().apply { parentFile!!.mkdirs() }.writeBytes(sealed.bytes.copyOf(cut))
        grants.grantDownload(sealed.ciphertextSize)
        downloads.serve(sealed.bytes)

        // When
        val outcome = downloader().download(ITEM_ID)

        // Then
        assertEquals(DownloadOutcome.Settled(TransferState.AVAILABLE), outcome)
        assertEquals(listOf(cut.toLong()), downloads.offsets)
        assertArrayEquals(sealed.bytes, finalFile().readBytes())
    }

    @Test
    fun `should keep what landed when the connection drops, and resume from there next time`() = runTest {
        // Given
        downloading()
        val downloader = downloader()
        grants.grantDownload(sealed.ciphertextSize)
        downloads.serveThenFail(sealed.bytes.copyOf(70_000), BlobHttpFailure.Network)

        // When - the first attempt is cut off
        val first = downloader.download(ITEM_ID)

        // Then - tried again later, with what landed kept
        assertTrue(first is DownloadOutcome.Retry)
        assertEquals(TransferState.DOWNLOADING.name, stored().transferState)
        assertEquals(70_000L, partFile().length())

        // When - the next attempt, once the grant has run out
        now += 101_000
        grants.grantDownload(sealed.ciphertextSize)
        downloads.serve(sealed.bytes)
        val second = downloader.download(ITEM_ID)

        // Then - a fresh grant, and the rest from where it stopped
        assertEquals(DownloadOutcome.Settled(TransferState.AVAILABLE), second)
        assertEquals(listOf(0L, 70_000L), downloads.offsets)
        assertEquals(2, grants.downloadRequests.size)
        assertArrayEquals(sealed.bytes, finalFile().readBytes())
    }

    // grants kept

    @Test
    fun `should use the grant again for the next attempt while its URL can still be started`() = runTest {
        // Given - the first attempt cut off with the grant seconds old
        downloading()
        val downloader = downloader()
        grants.grantDownload(sealed.ciphertextSize)
        downloads.serveThenFail(sealed.bytes.copyOf(70_000), BlobHttpFailure.Timeout)
        assertTrue(downloader.download(ITEM_ID) is DownloadOutcome.Retry)

        // When - the next attempt, 99 s after the grant
        now += 99_000
        downloads.serve(sealed.bytes)
        val second = downloader.download(ITEM_ID)

        // Then - no second grant, and no second charge of ct_size
        assertEquals(DownloadOutcome.Settled(TransferState.AVAILABLE), second)
        assertEquals(1, grants.downloadRequests.size)
        assertEquals(listOf(0L, 70_000L), downloads.offsets)
        assertArrayEquals(sealed.bytes, finalFile().readBytes())
    }

    @Test
    fun `should use a relay token again within its 30 minutes and its bytes allowance, and ask anew past either`() = runTest {
        // Given - a relay grant, and an attempt cut off
        downloading()
        val downloader = downloader()
        grants.grantRelayDownload(sealed.ciphertextSize)
        downloads.serveThenFail(sealed.bytes.copyOf(70_000), BlobHttpFailure.Network)
        assertTrue(downloader.download(ITEM_ID) is DownloadOutcome.Retry)

        // When - 20 minutes later
        now += 20 * 60_000
        downloads.serveThenFail(sealed.bytes.copyOfRange(70_000, 100_000), BlobHttpFailure.Network)
        assertTrue(downloader.download(ITEM_ID) is DownloadOutcome.Retry)

        // Then - the same token
        assertEquals(1, grants.downloadRequests.size)

        // When - past its 30 minutes
        now += 11 * 60_000
        grants.grantRelayDownload(sealed.ciphertextSize)
        downloads.serve(sealed.bytes)
        val done = downloader.download(ITEM_ID)

        // Then
        assertEquals(DownloadOutcome.Settled(TransferState.AVAILABLE), done)
        assertEquals(2, grants.downloadRequests.size)
        assertEquals(listOf(0L, 70_000L, 100_000L), downloads.offsets)
    }

    @Test
    fun `should ask anew once a relay token's bytes allowance would not hold the rest`() = runTest {
        // Given - a 5 MiB object, and a token that served most of it twice, the part lost each time
        val large = sealObject(Random(3).nextBytes(5 * 1024 * 1024))
        downloading(testReceivedItem(ITEM_ID, MESSAGE_ID, TransferState.DOWNLOADING, large, localFile = LOCAL_FILE))
        val downloader = downloader()
        grants.grantRelayDownload(large.ciphertextSize)
        repeat(2) {
            downloads.serveThenFail(large.bytes.copyOf(4_500_000), BlobHttpFailure.Network)
            assertTrue(downloader.download(ITEM_ID) is DownloadOutcome.Retry)
            partFile().delete()
        }
        assertEquals("the token covered the second attempt", 1, grants.downloadRequests.size)

        // When - 9 000 000 bytes served, and the whole object to go: past ct_size + 8 MiB
        grants.grantRelayDownload(large.ciphertextSize)
        downloads.serve(large.bytes)
        val done = downloader.download(ITEM_ID)

        // Then
        assertEquals(DownloadOutcome.Settled(TransferState.AVAILABLE), done)
        assertEquals(2, grants.downloadRequests.size)
        assertArrayEquals(large.bytes, finalFile().readBytes())
    }

    @Test
    fun `should ask for no more than 12 grants in one run, then stop for a tap, which starts a new run`() = runTest {
        // Given - every attempt cut off, each after its grant's start window
        downloading()
        val downloader = downloader()
        repeat(12) {
            grants.grantDownload(sealed.ciphertextSize)
            downloads.serveThenFail(ByteArray(0), BlobHttpFailure.Network)
            assertTrue(downloader.download(ITEM_ID) is DownloadOutcome.Retry)
            now += 101_000
        }

        // When - a 13th attempt
        val stopped = downloader.download(ITEM_ID)

        // Then - stopped with no 13th grant, REMOTE again for a tap
        assertEquals(DownloadOutcome.Stopped, stopped)
        assertEquals(12, grants.downloadRequests.size)
        assertEquals(TransferState.REMOTE.name, stored().transferState)

        // When - a tap
        database.attachmentDao().updateAttachment(stored().copy(transferState = TransferState.DOWNLOADING.name))
        grants.grantDownload(sealed.ciphertextSize)
        downloads.serve(sealed.bytes)
        val tapped = downloader.download(ITEM_ID)

        // Then
        assertEquals(DownloadOutcome.Settled(TransferState.AVAILABLE), tapped)
        assertEquals(13, grants.downloadRequests.size)
    }

    // the device

    @Test
    fun `should not become AVAILABLE when the part's last flush fails, and resume from what the file holds`() = runTest {
        // Given - the device fills while the last, buffered, piece is flushed
        downloading()
        val downloader = downloader()
        openPart = deviceFullAt(131_072)
        grants.grantDownload(sealed.ciphertextSize)
        downloads.serve(sealed.bytes)

        // When
        val first = downloader.download(ITEM_ID)

        // Then - tried again, with the progress stored no further than the file
        assertTrue(first is DownloadOutcome.Retry)
        assertEquals(TransferState.DOWNLOADING.name, stored().transferState)
        assertEquals(131_072L, partFile().length())
        assertTrue(stored().transferredBytes <= partFile().length())
        assertFalse(finalFile().exists())

        // When - there is room again
        openPart = ::FileOutputStream
        downloads.serve(sealed.bytes)
        val second = downloader.download(ITEM_ID)

        // Then - the rest from the file's end, and the object exactly as it came
        assertEquals(DownloadOutcome.Settled(TransferState.AVAILABLE), second)
        assertEquals(listOf(0L, 131_072L), downloads.offsets)
        assertArrayEquals(sealed.bytes, finalFile().readBytes())
    }

    @Test
    fun `should keep the part a prefix of what was checked when a write fails mid-GET`() = runTest {
        // Given - the device fills inside the second piece
        downloading()
        val downloader = downloader()
        openPart = deviceFullAt(100_000)
        grants.grantDownload(sealed.ciphertextSize)
        downloads.serve(sealed.bytes)

        // When
        val first = downloader.download(ITEM_ID)

        // Then
        assertTrue(first is DownloadOutcome.Retry)
        assertEquals(100_000L, partFile().length())
        assertTrue(stored().transferredBytes <= partFile().length())

        // When
        openPart = ::FileOutputStream
        downloads.serve(sealed.bytes)

        // Then
        assertEquals(DownloadOutcome.Settled(TransferState.AVAILABLE), downloader.download(ITEM_ID))
        assertEquals(listOf(0L, 100_000L), downloads.offsets)
        assertArrayEquals(sealed.bytes, finalFile().readBytes())
    }

    @Test
    fun `should not become AVAILABLE when the part is shorter than what was checked`() = runTest {
        // Given - a device that drops bytes with no error
        downloading()
        openPart = deviceFullAt(140_000, silently = true)
        grants.grantDownload(sealed.ciphertextSize)
        downloads.serve(sealed.bytes)

        // When
        val outcome = downloader().download(ITEM_ID)

        // Then
        assertTrue(outcome is DownloadOutcome.Retry)
        assertEquals(TransferState.DOWNLOADING.name, stored().transferState)
        assertFalse(finalFile().exists())
    }

    @Test
    fun `should not make a held copy AVAILABLE when its file came out short`() = runTest {
        // Given - a verified copy of the blob held, and a device that drops bytes with no error
        database.messageDao().insertMessage(testReceivedMessage("earlier"))
        database.attachmentDao().insertAttachments(listOf(testReceivedItem("held", "earlier", TransferState.AVAILABLE, sealed, localFile = "held.nyxb")))
        finalFile("held.nyxb").apply { parentFile!!.mkdirs() }.writeBytes(sealed.bytes)
        downloading()
        openPart = deviceFullAt(140_000, silently = true)

        // When
        val outcome = downloader().download(ITEM_ID)

        // Then - the device, not the object: tried again, never CORRUPT
        assertTrue(outcome is DownloadOutcome.Retry)
        assertEquals(TransferState.DOWNLOADING.name, stored().transferState)
        assertFalse(finalFile().exists())
    }

    @Test
    fun `should follow a short partial response with the next range`() = runTest {
        // Given - the host serves the rest in two ranges
        downloading()
        partFile().apply { parentFile!!.mkdirs() }.writeBytes(sealed.bytes.copyOf(10))
        grants.grantDownload(sealed.ciphertextSize)
        downloads.serve(sealed.bytes, limit = 80_000)
        downloads.serve(sealed.bytes)

        // When
        val outcome = downloader().download(ITEM_ID)

        // Then
        assertEquals(DownloadOutcome.Settled(TransferState.AVAILABLE), outcome)
        assertEquals(listOf(10L, 80_010L), downloads.offsets)
    }

    /** The lane of every whistle thread: its own grants and GETs, apart from the main account's [grants] and [downloads]. */
    private fun lanes(lane: BlobLane?) = object : WhistleBlobLanes {
        override suspend fun laneOf(conversationId: String): BlobLane? = lane?.takeIf { conversationId == "whistle-1" }
    }

    @Test
    fun `should ask a whistle thread's blob on its own lane over the relay only, and the main lane nothing`() = runTest {
        // Given an item of a whistle thread, as a tap on an organisation's image leaves it
        database.conversationDao().insertConversation(testConversation(id = "whistle-1", type = ConversationType.WHISTLE))
        database.messageDao().insertMessage(testReceivedMessage("org-message", conversationId = "whistle-1"))
        downloading(testReceivedItem(ITEM_ID, "org-message", TransferState.DOWNLOADING, sealed, localFile = LOCAL_FILE).copy(conversationId = "whistle-1"))
        val whistleGrants = FakeBlobGrants().apply { grantRelayDownload(sealed.ciphertextSize) }
        val whistleDownloads = FakeBlobDownloads().apply { serve(sealed.bytes) }

        // When
        val outcome = downloader(lanes(BlobLane(whistleGrants, FakeBlobUploads(), whistleDownloads))).download(ITEM_ID)

        // Then the grant and the bytes went by the whistle lane, relay only
        assertEquals(DownloadOutcome.Settled(TransferState.AVAILABLE), outcome)
        assertEquals(listOf(BlobTransport.RELAY), whistleGrants.downloadRequests.single().third)
        assertTrue("The whistle lane fetched nothing", whistleDownloads.offsets.isNotEmpty())
        assertTrue("The main account's grants were asked", grants.downloadRequests.isEmpty())
        assertEquals(emptyList<Long>(), downloads.offsets)
    }

    @Test
    fun `should ask a mailbox chat's blob on its own lane, and the main lane nothing`() = runTest {
        // Given - an item of a normal chat that the lanes name as on a mailbox
        downloading(testReceivedItem(ITEM_ID, MESSAGE_ID, TransferState.DOWNLOADING, sealed, localFile = LOCAL_FILE))
        val mailboxGrants = FakeBlobGrants().apply { grantRelayDownload(sealed.ciphertextSize) }
        val mailboxDownloads = FakeBlobDownloads().apply { serve(sealed.bytes) }
        val lane = BlobLane(mailboxGrants, FakeBlobUploads(), mailboxDownloads)

        // When
        val outcome = downloader(object : WhistleBlobLanes {
            override suspend fun laneOf(conversationId: String): BlobLane? = lane.takeIf { conversationId == TEST_CONVERSATION_ID }
        }).download(ITEM_ID)

        // Then - the grant and the bytes went by the mailbox lane, relay only
        assertEquals(DownloadOutcome.Settled(TransferState.AVAILABLE), outcome)
        assertEquals(listOf(BlobTransport.RELAY), mailboxGrants.downloadRequests.single().third)
        assertTrue("The mailbox lane fetched nothing", mailboxDownloads.offsets.isNotEmpty())
        assertTrue("The main account's grants were asked", grants.downloadRequests.isEmpty())
        assertEquals(emptyList<Long>(), downloads.offsets)
    }

    @Test
    fun `should ask no grant and fetch nothing for a whistle thread's item that has no lane`() = runTest {
        // Given an item of a whistle thread whose account cannot be named
        database.conversationDao().insertConversation(testConversation(id = "whistle-1", type = ConversationType.WHISTLE))
        database.messageDao().insertMessage(testReceivedMessage("org-message", conversationId = "whistle-1"))
        downloading(testReceivedItem(ITEM_ID, "org-message", TransferState.DOWNLOADING, sealed, localFile = LOCAL_FILE).copy(conversationId = "whistle-1"))
        grants.grantRelayDownload(sealed.ciphertextSize)
        downloads.serve(sealed.bytes)

        // When
        val outcome = downloader(lanes(null)).download(ITEM_ID)

        // Then nothing leaves the main socket or the phone; the item waits for a tap
        assertEquals(DownloadOutcome.Stopped, outcome)
        assertTrue("A grant was asked for", grants.downloadRequests.isEmpty())
        assertEquals(emptyList<Long>(), downloads.offsets)
        assertEquals(TransferState.REMOTE.name, stored().transferState)
    }

    @Test
    fun `should stop a whistle download that holds a grant when the lane refuses its bytes, and ask for no new grant`() = runTest {
        // Given - an attempt that got its grant and was cut off, so the grant is held for the next one
        database.conversationDao().insertConversation(testConversation(id = "whistle-1", type = ConversationType.WHISTLE))
        database.messageDao().insertMessage(testReceivedMessage("org-message", conversationId = "whistle-1"))
        downloading(testReceivedItem(ITEM_ID, "org-message", TransferState.DOWNLOADING, sealed, localFile = LOCAL_FILE).copy(conversationId = "whistle-1"))
        val whistleGrants = FakeBlobGrants().apply { grantRelayDownload(sealed.ciphertextSize) }
        val whistleDownloads = FakeBlobDownloads().apply {
            fail(BlobHttpFailure.Network)
            fail(BlobHttpFailure.Refused)
        }
        val downloader = downloader(lanes(BlobLane(whistleGrants, FakeBlobUploads(), whistleDownloads)))
        assertTrue(downloader.download(ITEM_ID) is DownloadOutcome.Retry)

        // When - the whistle is closed, so the lane's GET is refused
        val outcome = downloader.download(ITEM_ID)

        // Then - the held grant was tried once and the item waits for a tap; nothing asked for a new grant, on either lane
        assertEquals(DownloadOutcome.Stopped, outcome)
        assertEquals(1, whistleGrants.downloadRequests.size)
        assertEquals(2, whistleDownloads.offsets.size)
        assertTrue("The main account's grants were asked", grants.downloadRequests.isEmpty())
        assertEquals(emptyList<Long>(), downloads.offsets)
        assertEquals(TransferState.REMOTE.name, stored().transferState)
    }

    @Test
    fun `should download a tapped organisation image of its one size class on the whistle lane only`() = runTest {
        // Given - an image the gateway padded to exactly 2 097 152 (docs/protocols/attachments.md), which the source tapped
        val image = sealObject(com.nyx.nyxchat.data.attachments.crypto.TestJpeg.header(64, 48) + Random(5).nextBytes(100_000), paddedSize = 2_097_152)
        database.conversationDao().insertConversation(testConversation(id = "whistle-1", type = ConversationType.WHISTLE))
        database.messageDao().insertMessage(testReceivedMessage("org-message", conversationId = "whistle-1"))
        downloading(testReceivedItem(ITEM_ID, "org-message", TransferState.DOWNLOADING, image, kind = "IMAGE", localFile = LOCAL_FILE).copy(conversationId = "whistle-1"))
        val whistleGrants = FakeBlobGrants().apply { grantRelayDownload(image.ciphertextSize) }
        val whistleDownloads = FakeBlobDownloads().apply { serve(image.bytes) }

        // When
        val outcome = downloader(lanes(BlobLane(whistleGrants, FakeBlobUploads(), whistleDownloads))).download(ITEM_ID)

        // Then
        assertEquals(listOf(BlobTransport.RELAY), whistleGrants.downloadRequests.single().third)
        assertEquals(DownloadOutcome.Settled(TransferState.AVAILABLE), outcome)
        assertTrue("The main account's grants were asked", grants.downloadRequests.isEmpty())
    }

    @Test
    fun `should list the downloads of each lane apart`() = runTest {
        // Given - a direct item and a whistle thread's item, both downloading
        database.conversationDao().insertConversation(testConversation(id = "whistle-1", type = ConversationType.WHISTLE))
        database.messageDao().insertMessage(testReceivedMessage("org-message", conversationId = "whistle-1"))
        downloading()
        database.attachmentDao().insertAttachments(listOf(testReceivedItem("whistle-item", "org-message", TransferState.DOWNLOADING, sealed, localFile = "w.nyxb").copy(conversationId = "whistle-1")))

        // Then
        assertEquals(listOf(ITEM_ID), store.downloading().map { it.id })
        assertEquals(listOf("whistle-item"), store.downloading(TransferLane.WHISTLE).map { it.id })
        assertEquals(setOf(ITEM_ID, "whistle-item"), store.downloading(null).map { it.id }.toSet())
    }

    // lifetimes

    @Test
    fun `should make an item whose blob is gone EXPIRED, with nothing fetched and nothing reported`() = runTest {
        // Given - and an earlier attempt's part
        downloading()
        partFile().apply { parentFile!!.mkdirs() }.writeBytes(sealed.bytes.copyOf(100))
        grants.failDownload(BlobControlFailure.Refused(NackCode.GONE, null))

        // When
        val outcome = downloader().download(ITEM_ID)

        // Then
        assertEquals(DownloadOutcome.Settled(TransferState.EXPIRED), outcome)
        assertEquals(TransferState.EXPIRED.name, stored().transferState)
        assertEquals(emptyList<Long>(), downloads.offsets)
        assertNoFiles()
    }

    // verification

    @Test
    fun `should make a truncated object CORRUPT and delete its file`() = runTest {
        // Given - the host's whole answer ends 100 bytes short
        downloading()
        grants.grantDownload(sealed.ciphertextSize)
        downloads.serve(sealed.bytes.copyOf(sealed.bytes.size - 100))

        // When / Then
        assertCorrupt(downloader().download(ITEM_ID))
    }

    @Test
    fun `should make an object the host says is shorter than its ct_size CORRUPT`() = runTest {
        // Given - a resume past the object's real end
        downloading()
        partFile().apply { parentFile!!.mkdirs() }.writeBytes(sealed.bytes.copyOf(10))
        grants.grantDownload(sealed.ciphertextSize)
        downloads.fail(BlobHttpFailure.Status(416, null))

        // When / Then
        assertCorrupt(downloader().download(ITEM_ID))
    }

    @Test
    fun `should make an extended object CORRUPT the moment it passes ct_size`() = runTest {
        // Given
        downloading()
        grants.grantDownload(sealed.ciphertextSize)
        downloads.serveBytes(sealed.bytes + ByteArray(16))

        // When / Then
        assertCorrupt(downloader().download(ITEM_ID))
    }

    @Test
    fun `should make an object the client cut off as too long CORRUPT`() = runTest {
        // Given - over-length by its Content-Length, refused before a byte was read
        downloading()
        grants.grantDownload(sealed.ciphertextSize)
        downloads.fail(BlobHttpFailure.TooLarge)

        // When / Then
        assertCorrupt(downloader().download(ITEM_ID))
    }

    @Test
    fun `should make an object with reordered chunks CORRUPT before its last chunk lands`() = runTest {
        // Given - chunks 0 and 1 swapped
        downloading()
        val first = NyxBlob.chunkOffset(0).toInt()
        val second = NyxBlob.chunkOffset(1).toInt()
        val chunk = NyxBlob.CIPHERTEXT_CHUNK_SIZE
        val reordered = sealed.bytes.copyOf().also {
            sealed.bytes.copyInto(it, first, second, second + chunk)
            sealed.bytes.copyInto(it, second, first, first + chunk)
        }
        grants.grantDownload(sealed.ciphertextSize)
        downloads.serveBytes(reordered)

        // When / Then
        assertCorrupt(downloader().download(ITEM_ID))
    }

    @Test
    fun `should make an object with a flipped header byte CORRUPT`() = runTest {
        // Given
        downloading()
        grants.grantDownload(sealed.ciphertextSize)
        downloads.serveBytes(sealed.bytes.copyOf().also { it[50] = (it[50].toInt() xor 1).toByte() })

        // When / Then
        assertCorrupt(downloader().download(ITEM_ID))
    }

    @Test
    fun `should make an object whose digest is not the descriptor's CORRUPT`() = runTest {
        // Given
        downloading(testReceivedItem(ITEM_ID, MESSAGE_ID, TransferState.DOWNLOADING, sealed, localFile = LOCAL_FILE, digest = ByteArray(32) { 1 }))
        grants.grantDownload(sealed.ciphertextSize)
        downloads.serve(sealed.bytes)

        // When / Then
        assertCorrupt(downloader().download(ITEM_ID))
    }

    @Test
    fun `should make an object with non-zero padding CORRUPT`() = runTest {
        // Given - the descriptor claims 100 bytes fewer than the content sealed, so they read as padding
        downloading(testReceivedItem(ITEM_ID, MESSAGE_ID, TransferState.DOWNLOADING, sealed, localFile = LOCAL_FILE, size = sealed.size - 100))
        grants.grantDownload(sealed.ciphertextSize)
        downloads.serve(sealed.bytes)

        // When / Then
        assertCorrupt(downloader().download(ITEM_ID))
    }

    @Test
    fun `should make a stored part that fails verification CORRUPT without asking for a grant`() = runTest {
        // Given - what an earlier attempt stored was tampered with on disk
        downloading()
        partFile().apply { parentFile!!.mkdirs() }.writeBytes(sealed.bytes.copyOf(100).also { it[0] = 0 })

        // When / Then
        assertCorrupt(downloader().download(ITEM_ID))
        assertEquals(0, grants.downloadRequests.size)
    }

    private suspend fun assertCorrupt(outcome: DownloadOutcome) {
        assertEquals(DownloadOutcome.Settled(TransferState.CORRUPT), outcome)
        assertEquals(TransferState.CORRUPT.name, stored().transferState)
        assertNoFiles()
    }

    // what is never asked for

    @Test
    fun `should reuse a verified copy of the same blob this device holds, with no grant`() = runTest {
        // Given - the same object, AVAILABLE under another message
        database.messageDao().insertMessage(testReceivedMessage("earlier"))
        database.attachmentDao().insertAttachments(listOf(testReceivedItem("held", "earlier", TransferState.AVAILABLE, sealed, localFile = "held.nyxb")))
        finalFile("held.nyxb").apply { parentFile!!.mkdirs() }.writeBytes(sealed.bytes)
        downloading()

        // When
        val outcome = downloader().download(ITEM_ID)

        // Then - a copy of its own, so deleting either message leaves the other's file
        assertEquals(DownloadOutcome.Settled(TransferState.AVAILABLE), outcome)
        assertEquals(0, grants.downloadRequests.size)
        assertArrayEquals(sealed.bytes, finalFile().readBytes())
        assertTrue(finalFile("held.nyxb").exists())
    }

    @Test
    fun `should make an item CORRUPT when the copy it would reuse fails under its own descriptor`() = runTest {
        // Given - the same blob id held, but this descriptor names another key
        database.messageDao().insertMessage(testReceivedMessage("earlier"))
        database.attachmentDao().insertAttachments(listOf(testReceivedItem("held", "earlier", TransferState.AVAILABLE, sealed, localFile = "held.nyxb")))
        finalFile("held.nyxb").apply { parentFile!!.mkdirs() }.writeBytes(sealed.bytes)
        downloading(testReceivedItem(ITEM_ID, MESSAGE_ID, TransferState.DOWNLOADING, sealed, localFile = LOCAL_FILE, key = ByteArray(32) { 3 }))

        // When / Then
        assertCorrupt(downloader().download(ITEM_ID))
        assertEquals(0, grants.downloadRequests.size)
        assertTrue("the held copy stays", finalFile("held.nyxb").exists())
    }

    @Test
    fun `should give an item the state of a blob this device found EXPIRED, or CORRUPT under the same descriptor, with no grant`() = runTest {
        listOf(TransferState.EXPIRED, TransferState.CORRUPT).forEachIndexed { index, state ->
            // Given
            val blobId = "AAAAAAAAAAAAAAAAAAAAA${"ABC"[index]}"
            database.messageDao().insertMessage(testReceivedMessage("earlier-$index"))
            database.attachmentDao().insertAttachments(listOf(testReceivedItem("held-$index", "earlier-$index", state, sealed, blobId = blobId)))
            downloading(testReceivedItem("item-$index", MESSAGE_ID, TransferState.DOWNLOADING, sealed, index = index, blobId = blobId, localFile = "f$index.nyxb"))

            // When
            val outcome = downloader().download("item-$index")

            // Then
            assertEquals(DownloadOutcome.Settled(state), outcome)
            assertEquals(state.name, stored("item-$index").transferState)
        }
        assertEquals(0, grants.downloadRequests.size)
    }

    @Test
    fun `should pass EXPIRED on by blob id whatever the other descriptor's key`() = runTest {
        // Given - gone is the mediator's answer for the blob id
        database.messageDao().insertMessage(testReceivedMessage("earlier"))
        database.attachmentDao().insertAttachments(listOf(testReceivedItem("held", "earlier", TransferState.EXPIRED, sealed, key = ByteArray(32) { 5 })))
        downloading()

        // When / Then
        assertEquals(DownloadOutcome.Settled(TransferState.EXPIRED), downloader().download(ITEM_ID))
        assertEquals(0, grants.downloadRequests.size)
    }

    @Test
    fun `should fetch a blob another descriptor found CORRUPT under a key of its own`() = runTest {
        // Given - a peer named this blob id with a random key, and that row failed its commitment
        database.messageDao().insertMessage(testReceivedMessage("hostile"))
        database.attachmentDao().insertAttachments(listOf(testReceivedItem("held", "hostile", TransferState.CORRUPT, sealed, key = ByteArray(32) { 5 })))
        downloading()
        grants.grantDownload(sealed.ciphertextSize)
        downloads.serve(sealed.bytes)

        // When
        val outcome = downloader().download(ITEM_ID)

        // Then - the blob is fine under this item's own key
        assertEquals(DownloadOutcome.Settled(TransferState.AVAILABLE), outcome)
        assertEquals(1, grants.downloadRequests.size)
        assertArrayEquals(sealed.bytes, finalFile().readBytes())
    }

    @Test
    fun `should fetch a blob another descriptor found CORRUPT under another digest or size`() = runTest {
        listOf<(String) -> AttachmentEntity>(
            { blobId -> testReceivedItem("held-0", "earlier-0", TransferState.CORRUPT, sealed, blobId = blobId, digest = ByteArray(32) { 1 }) },
            { blobId -> testReceivedItem("held-1", "earlier-1", TransferState.CORRUPT, sealed, blobId = blobId, size = sealed.size - 100) },
        ).forEachIndexed { index, held ->
            // Given - a blob of each case's own
            val blobId = "AAAAAAAAAAAAAAAAAAAAA$index"
            database.messageDao().insertMessage(testReceivedMessage("earlier-$index"))
            database.attachmentDao().insertAttachments(listOf(held(blobId)))
            downloading(testReceivedItem("item-$index", MESSAGE_ID, TransferState.DOWNLOADING, sealed, index = index, blobId = blobId, localFile = "f$index.nyxb"))
            grants.grantDownload(sealed.ciphertextSize)
            downloads.serve(sealed.bytes)

            // When / Then
            assertEquals(DownloadOutcome.Settled(TransferState.AVAILABLE), downloader().download("item-$index"))
        }
        assertEquals(2, grants.downloadRequests.size)
    }

    @Test
    fun `should fetch a blob another descriptor of it was REFUSED for`() = runTest {
        // Given - REFUSED is the receiver's policy for that descriptor, which fetched nothing
        database.messageDao().insertMessage(testReceivedMessage("earlier"))
        database.attachmentDao().insertAttachments(listOf(testReceivedItem("held", "earlier", TransferState.REFUSED, sealed)))
        downloading()
        grants.grantDownload(sealed.ciphertextSize)
        downloads.serve(sealed.bytes)

        // When / Then
        assertEquals(DownloadOutcome.Settled(TransferState.AVAILABLE), downloader().download(ITEM_ID))
        assertEquals(1, grants.downloadRequests.size)
    }

    @Test
    fun `should leave a row that is not DOWNLOADING alone`() = runTest {
        // Given
        downloading(testReceivedItem(ITEM_ID, MESSAGE_ID, TransferState.REMOTE, sealed))

        // When
        val outcome = downloader().download(ITEM_ID)

        // Then
        assertEquals(DownloadOutcome.Gone, outcome)
        assertEquals(TransferState.REMOTE.name, stored().transferState)
        assertEquals(0, grants.downloadRequests.size)
    }

    // refusals

    @Test
    fun `should not count a grant request that was never written against the run`() = runTest {
        // Given - thirteen attempts on a link that is down
        downloading()
        val downloader = downloader()
        repeat(13) {
            grants.failDownload(BlobControlFailure.NotSent(ControlResult.NotSent.Reason.NOT_CONNECTED))

            // When
            val outcome = downloader.download(ITEM_ID)

            // Then - each waits, and none stops the run
            assertEquals(DownloadOutcome.WaitForConnection, outcome)
        }
        assertEquals(13, grants.downloadRequests.size)
        assertEquals(TransferState.DOWNLOADING.name, stored().transferState)
    }

    @Test
    fun `should wait for the next connection while blob 1 is missing, whether or not for good`() = runTest {
        listOf(false, true).forEach { permanent ->
            // Given
            if (permanent) database.attachmentDao().updateAttachment(stored().copy(transferState = TransferState.DOWNLOADING.name)) else downloading()
            grants.failDownload(BlobControlFailure.FeatureMissing(permanent))

            // When
            val outcome = downloader().download(ITEM_ID)

            // Then - still to download; a receiver has no FAILED
            assertEquals(DownloadOutcome.WaitForConnection, outcome)
            assertEquals(TransferState.DOWNLOADING.name, stored().transferState)
        }
        assertEquals(emptyList<Long>(), downloads.offsets)
    }

    @Test
    fun `should try again later after a transient refusal, after the wait it names`() = runTest {
        // Given
        downloading()
        grants.failDownload(BlobControlFailure.Refused(NackCode.RATE_LIMITED, 30))

        // When / Then
        assertEquals(DownloadOutcome.Retry(30_000), downloader().download(ITEM_ID))
        assertEquals(TransferState.DOWNLOADING.name, stored().transferState)
    }

    @Test
    fun `should stop and leave the item to a tap after a refusal for good`() = runTest {
        // Given - with an earlier attempt's part, which a later tap resumes from
        downloading()
        partFile().apply { parentFile!!.mkdirs() }.writeBytes(sealed.bytes.copyOf(100))
        grants.failDownload(BlobControlFailure.Refused(NackCode.RATE_LIMITED, 3_600))

        // When
        val outcome = downloader().download(ITEM_ID)

        // Then
        assertEquals(DownloadOutcome.Stopped, outcome)
        assertEquals(TransferState.REMOTE.name, stored().transferState)
        assertEquals(100L, partFile().length())
    }

    @Test
    fun `should ask for a fresh grant when the host refuses the one it has`() = runTest {
        // Given - a signed URL past its start window
        downloading()
        grants.grantDownload(sealed.ciphertextSize)
        downloads.fail(BlobHttpFailure.Status(403, null))
        grants.grantDownload(sealed.ciphertextSize)
        downloads.serve(sealed.bytes)

        // When
        val outcome = downloader().download(ITEM_ID)

        // Then
        assertEquals(DownloadOutcome.Settled(TransferState.AVAILABLE), outcome)
        assertEquals(2, grants.downloadRequests.size)
    }

    @Test
    fun `should ask for a fresh grant when the route changed and the other relay answers 401 to the one it holds`() = runTest {
        // Given - a grant issued while the route was the clearnet; the person turned Tor on, so the
        // GET goes to the onion relay, which has never heard of the token and answers 401
        downloading()
        grants.grantDownload(sealed.ciphertextSize)
        downloads.fail(BlobHttpFailure.Status(401, null))
        grants.grantDownload(sealed.ciphertextSize)
        downloads.serve(sealed.bytes)

        // When
        val outcome = downloader().download(ITEM_ID)

        // Then - the item is not failed: a grant of the new route is asked for and the bytes come
        assertEquals(DownloadOutcome.Settled(TransferState.AVAILABLE), outcome)
        assertEquals(2, grants.downloadRequests.size)
    }

    @Test
    fun `should ask for nothing once the session is not usable`() = runTest {
        // Given
        downloading()
        usable = false

        // When
        val stopped = runCatching { downloader().download(ITEM_ID) }.exceptionOrNull()

        // Then - stopped, with the item kept to resume after the PIN
        assertTrue(stopped is CancellationException)
        assertEquals(0, grants.downloadRequests.size)
        assertEquals(TransferState.DOWNLOADING.name, stored().transferState)
    }

    @Test
    fun `should leave an item whose message was deleted meanwhile as gone`() = runTest {
        // Given - the message goes while the GET runs
        downloading()
        grants.grantDownload(sealed.ciphertextSize)
        downloads.onGet = { database.messageDao().getMessageById(MESSAGE_ID)?.let { database.messageDao().deleteMessage(it) } }
        downloads.serve(sealed.bytes)

        // When
        val outcome = downloader().download(ITEM_ID)

        // Then - nothing left behind for a row that is gone
        assertEquals(DownloadOutcome.Gone, outcome)
        assertNull(database.attachmentDao().getAttachment(ITEM_ID))
        assertNoFiles()
    }
}
