package com.nyx.nyxchat.data.attachments.export

import android.net.Uri
import com.nyx.nyxchat.TestNyxChatApplication
import com.nyx.nyxchat.data.attachments.crypto.BlobCipher
import com.nyx.nyxchat.data.attachments.crypto.BlobFixture
import com.nyx.nyxchat.data.attachments.crypto.NyxBlob
import com.nyx.nyxchat.data.attachments.view.AttachmentViewException
import com.nyx.nyxchat.data.attachments.view.AttachmentViewStore
import com.nyx.nyxchat.data.attachments.view.FakeViewStore
import com.nyx.nyxchat.data.attachments.view.jpegContent
import com.nyx.nyxchat.data.attachments.view.mp4Content
import com.nyx.nyxchat.data.attachments.view.randomContent
import com.nyx.nyxchat.data.local.database.entity.AttachmentEntity
import com.nyx.nyxchat.domain.attachment.model.AttachmentKind
import com.nyx.nyxchat.domain.attachment.model.ExportAction
import com.nyx.nyxchat.domain.attachment.model.ExportOptions
import com.nyx.nyxchat.domain.attachment.model.ExportWarning
import com.nyx.nyxchat.domain.attachment.model.SaveDocument
import com.nyx.nyxchat.domain.attachment.model.TransferState
import com.nyx.nyxchat.domain.model.ConversationType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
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
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.time.Instant
import java.time.ZoneOffset
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger

/**
 * [AttachmentExporter] (`docs/protocols/attachments.md`, "On the device"): "Open with" and "Share" decrypt an item,
 * through the real cipher and under the session check, into a randomly named copy in
 * `cacheDir/export/` and hand out its `content://` URI with the claimed type and the sanitised
 * name; "Save to device" streams the same plaintext into the user's document, with no copy at all,
 * and the options name and type that document by what the bytes are, from the sniffed type the
 * row holds or from the bytes when it holds none. What the policy does not offer, a locked session
 * and a lock in the middle leave nothing behind.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class)
class AttachmentExporterTest {

    @get:Rule
    val folder = TemporaryFolder()

    private lateinit var fake: FakeViewStore
    private lateinit var cacheDir: File
    private val conversations = mutableMapOf<String, ConversationType>()

    /** The messages that are view once. */
    private val viewOnceMessages = mutableSetOf<String>()

    /** The session checks the exporter's store answers true, then false once [lockAfterChecks] have passed. */
    private val sessionChecks = AtomicInteger()
    private var lockAfterChecks = Int.MAX_VALUE

    /** The documents the user created, as the content resolver would open them. */
    private val documents = mutableMapOf<Uri, ByteArrayOutputStream>()
    private val discarded = mutableListOf<Uri>()

    /** The wall clock the directory reads file times by: the real one, as the files' are. */
    private val now = System.currentTimeMillis()

    @Before
    fun setUp() {
        fake = FakeViewStore(folder.newFolder("no_backup"))
        cacheDir = folder.newFolder("cache")
    }

    private val exportDir get() = File(cacheDir, "export")

    private val store by lazy {
        AttachmentViewStore(
            readItem = { id -> fake.rows[id] },
            readThumbnail = { null },
            fileStore = { fake.files },
            session = { fake.usable && sessionChecks.incrementAndGet() <= lockAfterChecks },
        )
    }

    private fun TestScope.directory() = ExportDirectory({ cacheDir }, backgroundScope, StandardTestDispatcher(testScheduler), { now }, { testScheduler.currentTime })

    private fun exporter(directory: ExportDirectory) = AttachmentExporter(
        store = store,
        conversationOf = { messageId -> conversations[messageId]?.let { ExportMessage(it, viewOnce = messageId in viewOnceMessages) } },
        cipher = BlobCipher(),
        directory = directory,
        uriFor = { file -> Uri.parse("content://$AUTHORITY/export/${file.parentFile!!.name}/${file.name}") },
        shareName = { row, _, extension -> ShareFileName.of(row.filename, extension, "Nyx file", Instant.EPOCH, ZoneOffset.UTC, Locale.ROOT, "yyyy-MM-dd HH:mm") },
        kindWord = { kind -> "Nyx ${kind.name.lowercase(Locale.ROOT)}" },
        openDocument = { uri -> documents[uri] },
        discardDocument = { uri -> discarded += uri },
        ioDispatcher = Dispatchers.Unconfined,
    )

    /** Stores [id] as a received item of a [conversation] conversation. */
    private fun received(
        id: String,
        content: ByteArray,
        kind: AttachmentKind = AttachmentKind.FILE,
        mediaType: String = PDF,
        filename: String? = "Quarterly report.pdf",
        conversation: ConversationType = ConversationType.DIRECT,
        state: TransferState = TransferState.AVAILABLE,
        viewOnce: Boolean = false,
    ) {
        fake.putItem(id, content, state = state, kind = kind, mediaType = mediaType, filename = filename)
        conversations["message-$id"] = conversation
        if (viewOnce) viewOnceMessages += "message-$id"
    }

    // open with and share

    @Test
    fun `should decrypt a PDF into a randomly named copy in export and hand out its URI, claimed type and sanitised name`() = runTest {
        // Given - three chunks of content
        val content = pdfContent(150_000)
        received(ITEM, content, filename = "Quarterly‮report.pdf")
        val exporter = exporter(directory())

        // When
        val exported = exporter.export(ITEM, ExportAction.OPEN_WITH)!!

        // Then - one copy, named at random, holding the plaintext
        val folder = exportDir.listFiles().orEmpty().single()
        assertTrue(folder.name, RANDOM_NAME.matches(folder.name))
        val copy = folder.listFiles().orEmpty().single()
        assertEquals("Quarterlyreport.pdf", copy.name)
        assertArrayEquals(content, copy.readBytes())
        assertEquals(Uri.parse("content://$AUTHORITY/export/${folder.name}/${copy.name}"), exported.uri)
        assertEquals(PDF, exported.claimedType)
        assertEquals("Quarterlyreport.pdf", exported.displayName)
    }

    @Test
    fun `should share an image as its claimed type, from a copy named by that type`() = runTest {
        val content = jpegContent(20_000)
        received(ITEM, content, kind = AttachmentKind.IMAGE, mediaType = "image/jpeg", filename = null, conversation = ConversationType.GROUP)

        val exported = exporter(directory()).export(ITEM, ExportAction.SHARE)!!

        val copy = exportDir.listFiles().orEmpty().single().listFiles().orEmpty().single()
        assertEquals("Nyx file 1970-01-01 00.00.jpg", copy.name)
        assertArrayEquals(content, copy.readBytes())
        assertEquals("image/jpeg", exported.claimedType)
        assertEquals("file", exported.displayName)
    }

    @Test
    fun `should export nothing that the policy does not offer`() = runTest {
        // Given - a PDF in a whistle thread, a PDF still downloading, a PDF whose bytes are text, and an APK
        received("whistle", pdfContent(2_000), conversation = ConversationType.WHISTLE)
        received("downloading", pdfContent(2_000), state = TransferState.DOWNLOADING)
        received("mismatch", "plain words".toByteArray())
        received("apk", zipNamed("AndroidManifest.xml"), mediaType = "application/vnd.android.package-archive", filename = "app.apk")
        received("image", jpegContent(2_000), kind = AttachmentKind.IMAGE, mediaType = "image/jpeg", filename = null)
        val exporter = exporter(directory())

        // When / Then
        listOf("whistle", "downloading", "mismatch", "apk").forEach { id ->
            assertNull("$id open with", exporter.export(id, ExportAction.OPEN_WITH))
            assertNull("$id share", exporter.export(id, ExportAction.SHARE))
        }
        assertNull("an image opens with nothing", exporter.export("image", ExportAction.OPEN_WITH))
        assertEquals(emptyList<String>(), exportDir.list().orEmpty().toList())
    }

    @Test
    fun `should refuse to export save as a hand-off`() = runTest {
        received(ITEM, pdfContent(2_000))

        val failure = runCatching { exporter(directory()).export(ITEM, ExportAction.SAVE) }.exceptionOrNull()

        assertTrue(failure is IllegalArgumentException)
        assertEquals(emptyList<String>(), exportDir.list().orEmpty().toList())
    }

    @Test
    fun `should decrypt nothing while the session is locked`() = runTest {
        received(ITEM, pdfContent(2_000))
        fake.usable = false

        assertEquals(AttachmentViewException.Reason.SESSION_CLOSED, failure { exporter(directory()).export(ITEM, ExportAction.OPEN_WITH) })
        assertEquals(AttachmentViewException.Reason.SESSION_CLOSED, failure { exporter(directory()).options(ITEM) })
        assertEquals(emptyList<String>(), exportDir.list().orEmpty().toList())
    }

    @Test
    fun `should delete the copy when the lock comes in the middle of it`() = runTest {
        // Given - three chunks; the lock after the row and the first chunk
        received(ITEM, pdfContent(3 * NyxBlob.CHUNK_SIZE))
        lockAfterChecks = 2

        // When
        val reason = failure { exporter(directory()).export(ITEM, ExportAction.OPEN_WITH) }

        // Then
        assertEquals(AttachmentViewException.Reason.SESSION_CLOSED, reason)
        assertEquals(emptyList<String>(), exportDir.list().orEmpty().toList())
    }

    @Test
    fun `should delete the copy when the lock comes after its last chunk`() = runTest {
        // Given - one chunk; the lock after the row and that chunk
        received(ITEM, pdfContent(2_000))
        lockAfterChecks = 2

        // When
        val reason = failure { exporter(directory()).export(ITEM, ExportAction.OPEN_WITH) }

        // Then
        assertEquals(AttachmentViewException.Reason.SESSION_CLOSED, reason)
        assertEquals(emptyList<String>(), exportDir.list().orEmpty().toList())
    }

    @Test
    fun `should delete the copy of a chunk that does not open`() = runTest {
        // Given - the second chunk altered on disk
        received(ITEM, pdfContent(150_000))
        RandomAccessFile(fake.files.fileFor(fake.fileName(ITEM)), "rw").use { file ->
            val at = NyxBlob.chunkOffset(1) + 10
            file.seek(at)
            val byte = file.read()
            file.seek(at)
            file.write(byte xor 0x01)
        }

        assertEquals(AttachmentViewException.Reason.CORRUPT, failure { exporter(directory()).export(ITEM, ExportAction.SHARE) })
        assertEquals(emptyList<String>(), exportDir.list().orEmpty().toList())
    }

    @Test
    fun `should delete a copy when the other app returns, and 10 minutes after it was written`() = runTest {
        // Given
        received("a", pdfContent(2_000))
        received("b", pdfContent(3_000))
        val exporter = exporter(directory())
        val first = exporter.export("a", ExportAction.OPEN_WITH)!!
        val second = exporter.export("b", ExportAction.SHARE)!!
        assertEquals(2, exportDir.list()!!.size)

        // When - the first target returns
        exporter.finished(first.uri)

        // Then
        assertEquals(listOf(second.uri.pathSegments[1]), exportDir.list()!!.toList())

        // When - 10 minutes pass
        advanceTimeBy(ExportDirectory.TTL_MS + 1)
        runCurrent()

        // Then
        assertEquals(emptyList<String>(), exportDir.list().orEmpty().toList())
    }

    @Test
    fun `should expire what a timer missed before it writes a new copy`() = runTest {
        // Given - a copy left 11 minutes ago by a process that died
        val leftover = File(exportDir, "0e5b7a52-0d3c-4a43-a0a6-6b5f7d0a3c11.pdf").apply {
            parentFile!!.mkdirs()
            writeBytes(ByteArray(10))
            setLastModified(now - 11 * 60_000L)
        }
        received(ITEM, pdfContent(2_000))

        // When
        exporter(directory()).export(ITEM, ExportAction.OPEN_WITH)

        // Then
        assertFalse(leftover.exists())
        assertEquals(1, exportDir.list()!!.size)
    }

    // a video in the default player

    @Test
    fun `should decrypt a video into a copy the default player opens, deleted when the player returns`() = runTest {
        // Given - a received MP4 of three chunks
        val content = mp4Content(150_000)
        received(ITEM, content, kind = AttachmentKind.VIDEO, mediaType = "video/mp4", filename = null)
        val directory = directory()
        val exporter = exporter(directory)

        // When
        val exported = exporter.export(ITEM, ExportAction.OPEN_WITH)!!

        // Then - a copy named by a random id and .mp4, served by its URI, as the claimed type
        val copy = exportDir.listFiles().orEmpty().single().listFiles().orEmpty().single()
        assertEquals("Nyx file 1970-01-01 00.00.mp4", copy.name)
        assertArrayEquals(content, copy.readBytes())
        assertEquals("video/mp4", exported.claimedType)
        assertTrue(directory.isServable(exported.uri))

        // When - the player returns
        exporter.finished(exported.uri)

        // Then - the copy is gone, and so is its grant
        assertEquals(emptyList<String>(), exportDir.list().orEmpty().toList())
        assertFalse(directory.isServable(exported.uri))
    }

    @Test
    fun `should leave no video copy when the lock comes while it is decrypted`() = runTest {
        received(ITEM, mp4Content(3 * NyxBlob.CHUNK_SIZE), kind = AttachmentKind.VIDEO, mediaType = "video/mp4", filename = null)
        lockAfterChecks = 3

        assertEquals(AttachmentViewException.Reason.SESSION_CLOSED, failure { exporter(directory()).export(ITEM, ExportAction.OPEN_WITH) })

        assertEquals(emptyList<String>(), exportDir.list().orEmpty().toList())
    }

    @Test
    fun `should offer open with for a video only when its bytes are the MP4 it claims`() = runTest {
        received("mp4", mp4Content(20_000), kind = AttachmentKind.VIDEO, mediaType = "video/mp4", filename = null)
        received("mov", mp4Content(20_000, brand = "qt  "), kind = AttachmentKind.VIDEO, mediaType = "video/mp4", filename = null)
        val exporter = exporter(directory())

        assertEquals(ALL, exporter.options("mp4").actions)
        assertEquals(setOf(ExportAction.SAVE), exporter.options("mov").actions)
        assertNull(exporter.export("mov", ExportAction.OPEN_WITH))
        assertEquals(emptyList<String>(), exportDir.list().orEmpty().toList())
    }

    // download of a sent file

    @Test
    fun `should save a file this device sent, from its encryption on, as a file it received`() = runTest {
        listOf(TransferState.ENCRYPTED, TransferState.UPLOADING, TransferState.UPLOADED).forEach { state ->
            // Given - a file we sent, in the state it is in
            val id = "sent-$state"
            val content = pdfContent(150_000)
            received(id, content, state = state, filename = "Quarterly report.pdf")
            val exporter = exporter(directory())

            // When
            val options = exporter.options(id)
            val output = ByteArrayOutputStream()
            val saved = exporter.writeTo(id, output)
            val stream = ClosingStream()
            documents[DOCUMENT] = stream
            val savedToDocument = exporter.writeTo(id, DOCUMENT)

            // Then - offered as a download, and written to the place the user picked, with nothing else on disk
            assertEquals("$state", SaveDocument("Quarterly report.pdf", "application/pdf"), options.save)
            assertTrue("$state", saved && savedToDocument)
            assertArrayEquals("$state", content, output.toByteArray())
            assertArrayEquals("$state", content, stream.toByteArray())
            assertTrue(stream.closed)
            assertFalse(exportDir.exists())
            documents.remove(DOCUMENT)
        }
    }

    @Test
    fun `should save a sent file of any type, though it never goes to another app`() = runTest {
        // Given - an archive we sent
        val content = zipNamed("notes.txt")
        received(ITEM, content, state = TransferState.UPLOADED, mediaType = "application/zip", filename = "photos.zip")
        val exporter = exporter(directory())

        // When
        val options = exporter.options(ITEM)
        val output = ByteArrayOutputStream()

        // Then
        assertEquals(setOf(ExportAction.SAVE), options.actions)
        assertTrue(exporter.writeTo(ITEM, output))
        assertArrayEquals(content, output.toByteArray())
        assertNull(exporter.export(ITEM, ExportAction.OPEN_WITH))
    }

    @Test
    fun `should save nothing of a sent file that failed or is not prepared, nor in a whistle thread`() = runTest {
        received("failed", pdfContent(2_000), state = TransferState.FAILED)
        received("preparing", pdfContent(2_000), state = TransferState.PREPARING)
        received("whistle", pdfContent(2_000), state = TransferState.UPLOADED, conversation = ConversationType.WHISTLE)
        val exporter = exporter(directory())

        listOf("failed", "preparing", "whistle").forEach { id ->
            assertEquals(id, ExportOptions.NONE, exporter.options(id))
            assertFalse(id, exporter.writeTo(id, ByteArrayOutputStream()))
        }
    }

    // view once

    @Test
    fun `should offer, export and save nothing of a view-once item, received or sent, without decrypting it`() = runTest {
        listOf(TransferState.AVAILABLE, TransferState.ENCRYPTED, TransferState.UPLOADING, TransferState.UPLOADED).forEach { state ->
            // Given - a view-once video in that state, whose file is gone: any decryption would fail
            val id = "once-$state"
            received(id, mp4Content(20_000), kind = AttachmentKind.VIDEO, mediaType = "video/mp4", filename = null, state = state, viewOnce = true)
            fake.files.fileFor(fake.fileName(id)).delete()
            val exporter = exporter(directory())
            val stream = ClosingStream()
            documents[DOCUMENT] = stream

            // When / Then
            assertEquals("$state", ExportOptions.NONE, exporter.options(id))
            ExportAction.entries.filter { it != ExportAction.SAVE }.forEach { action -> assertNull("$state $action", exporter.export(id, action)) }
            assertFalse("$state", exporter.writeTo(id, ByteArrayOutputStream()))
            assertFalse("$state", exporter.writeTo(id, DOCUMENT))
            assertEquals("$state", 0, stream.size())
            documents.remove(DOCUMENT)
        }
        assertFalse(exportDir.exists())
    }

    @Test
    fun `should refuse a view-once item even when its message row says it is still unopened`() = runTest {
        // Given - a received view-once photo with its file intact
        received(ITEM, jpegContent(20_000), kind = AttachmentKind.IMAGE, mediaType = "image/jpeg", filename = null, viewOnce = true)
        val output = ByteArrayOutputStream()

        // Then - the bytes are there to export, and still nothing is
        assertFalse(exporter(directory()).writeTo(ITEM, output))
        assertEquals(0, output.size())
        assertNull(exporter(directory()).export(ITEM, ExportAction.SHARE))
    }

    // save to device

    @Test
    fun `should stream the fixture's plaintext into the output stream, with nothing on disk`() = runTest {
        // Given - the committed nyx-blob-1 vector of 1 000 bytes, as a received file
        val case = BlobFixture.positive("size_1000")
        fake.files.fileFor(fake.fileName(ITEM)).apply {
            parentFile!!.mkdirs()
            writeBytes(case.objectBytes!!)
        }
        fake.rows[ITEM] = fixtureRow(case)
        conversations["message-$ITEM"] = ConversationType.DIRECT
        val output = ByteArrayOutputStream()

        // When
        val saved = exporter(directory()).writeTo(ITEM, output)

        // Then
        assertTrue(saved)
        assertArrayEquals(case.plaintext, output.toByteArray())
        assertFalse(exportDir.exists())
        assertEquals(emptyList<String>(), cacheDir.list().orEmpty().toList())
    }

    @Test
    fun `should save into the document the user created, closing it`() = runTest {
        // Given
        val content = randomContent(150_000)
        received(ITEM, content, mediaType = "application/zip", filename = "photos.zip")
        val stream = ClosingStream()
        documents[DOCUMENT] = stream

        // When
        val saved = exporter(directory()).writeTo(ITEM, DOCUMENT)

        // Then - an archive is saved, though it never goes to another app
        assertTrue(saved)
        assertArrayEquals(content, stream.toByteArray())
        assertTrue(stream.closed)
        assertEquals(emptyList<Uri>(), discarded)
        assertFalse(exportDir.exists())
    }

    @Test
    fun `should save nothing in a whistle thread, and discard the document`() = runTest {
        received(ITEM, pdfContent(2_000), conversation = ConversationType.WHISTLE)
        documents[DOCUMENT] = ClosingStream()
        val output = ByteArrayOutputStream()

        assertFalse(exporter(directory()).writeTo(ITEM, output))
        assertFalse(exporter(directory()).writeTo(ITEM, DOCUMENT))

        assertEquals(0, output.size())
        assertEquals(0, documents.getValue(DOCUMENT).size())
        assertEquals(listOf(DOCUMENT), discarded)
    }

    @Test
    fun `should discard the document when the lock stops the save`() = runTest {
        // Given - three chunks; the lock after the row and the first chunk
        received(ITEM, pdfContent(3 * NyxBlob.CHUNK_SIZE))
        documents[DOCUMENT] = ClosingStream()
        lockAfterChecks = 2

        // When
        val reason = failure { exporter(directory()).writeTo(ITEM, DOCUMENT) }

        // Then
        assertEquals(AttachmentViewException.Reason.SESSION_CLOSED, reason)
        assertEquals(listOf(DOCUMENT), discarded)
    }

    @Test
    fun `should fail a save whose document cannot be opened`() = runTest {
        received(ITEM, pdfContent(2_000))

        val failure = runCatching { exporter(directory()).writeTo(ITEM, DOCUMENT) }.exceptionOrNull()

        assertTrue(failure is IOException)
        assertEquals(listOf(DOCUMENT), discarded)
    }

    // options

    @Test
    fun `should offer by the decrypted bytes`() = runTest {
        received("pdf", pdfContent(2_000))
        received("text", "Plain words, nothing else.".toByteArray(), mediaType = "text/plain", filename = "notes.txt")
        received("disguised", pdfContent(2_000), mediaType = "text/plain", filename = "notes.txt")
        val exporter = exporter(directory())

        assertEquals(ExportOptions(ALL, ExportWarning.OTHER_APP, SaveDocument("Quarterly report.pdf", PDF)), exporter.options("pdf"))
        assertEquals(ExportOptions(ALL, ExportWarning.OTHER_APP, SaveDocument("notes.txt", "text/plain")), exporter.options("text"))
        // Text that is a PDF: saved as the PDF it is, and to no other app
        assertEquals(ExportOptions(setOf(ExportAction.SAVE), ExportWarning.NONE, SaveDocument("notes.pdf", PDF)), exporter.options("disguised"))
    }

    @Test
    fun `should offer a save named and typed by the decrypted bytes, not by the name or the claim`() = runTest {
        // Given - a ZIP and an HTML page, both named and claimed as PDFs, and a double extension
        received("zip", zipNamed("notes.txt"), filename = "report.pdf")
        received("html", "<html><body>Pay here</body></html>".toByteArray(), filename = "invoice.pdf")
        received("double", zipNamed("notes.txt"), mediaType = "application/zip", filename = "report.pdf.exe")
        val exporter = exporter(directory())

        // Then - each lands as what it is, or as bin, and none goes to another app
        assertEquals(ExportOptions(setOf(ExportAction.SAVE), ExportWarning.NONE, SaveDocument("report.zip", "application/zip")), exporter.options("zip"))
        assertEquals(ExportOptions(setOf(ExportAction.SAVE), ExportWarning.NONE, SaveDocument("invoice.bin", OCTET)), exporter.options("html"))
        assertEquals(ExportOptions(setOf(ExportAction.SAVE), ExportWarning.NONE, SaveDocument("report.zip", "application/zip")), exporter.options("double"))
    }

    @Test
    fun `should offer a save of unnamed media as its kind's word, nothing changed where the bytes fit`() = runTest {
        // Given - a photo, and a voice note whose MP4 brand confirms the audio type it claims
        received("photo", jpegContent(2_000), kind = AttachmentKind.IMAGE, mediaType = "image/jpeg", filename = null)
        received("voice", mp4Content(2_000), kind = AttachmentKind.VOICE, mediaType = "audio/mp4", filename = null)
        val exporter = exporter(directory())

        val shareAndSave = setOf(ExportAction.SAVE, ExportAction.SHARE)
        assertEquals(ExportOptions(shareAndSave, ExportWarning.NONE, SaveDocument("Nyx image.jpg", "image/jpeg")), exporter.options("photo"))
        assertEquals(ExportOptions(shareAndSave, ExportWarning.NONE, SaveDocument("Nyx voice.m4a", "audio/mp4")), exporter.options("voice"))
    }

    @Test
    fun `should name a save by the sniffed type its row holds, without decrypting it`() = runTest {
        // Given - an archive, which goes to no other app, sniffed as a ZIP when it was downloaded
        received(ITEM, zipNamed("notes.txt"), mediaType = "application/zip", filename = "photos.pdf")
        fake.rows[ITEM] = fake.rows.getValue(ITEM).copy(sniffedType = "application/zip")
        // Any decryption would fail: the file is gone
        fake.files.fileFor(fake.fileName(ITEM)).delete()

        // When
        val options = exporter(directory()).options(ITEM)

        // Then
        assertEquals(ExportOptions(setOf(ExportAction.SAVE), ExportWarning.NONE, SaveDocument("photos.zip", "application/zip")), options)
    }

    @Test
    fun `should sniff the bytes for a save when its row holds no sniffed type this build knows`() = runTest {
        // Given - an archive claim whose bytes are a PDF: no sniffed type stored, and one from a later build
        received("none", pdfContent(2_000), mediaType = "application/zip", filename = "photos.zip")
        received("later", pdfContent(2_000), mediaType = "application/zip", filename = "photos.zip")
        fake.rows["later"] = fake.rows.getValue("later").copy(sniffedType = "application/x-later")
        received("gone", pdfContent(2_000), mediaType = "application/zip", filename = "photos.zip")
        fake.files.fileFor(fake.fileName("gone")).delete()
        val exporter = exporter(directory())

        // Then - the bytes decide, and an item whose bytes do not open offers nothing
        val saveOnly = ExportOptions(setOf(ExportAction.SAVE), ExportWarning.NONE, SaveDocument("photos.pdf", PDF))
        assertEquals(saveOnly, exporter.options("none"))
        assertEquals(saveOnly, exporter.options("later"))
        assertEquals(AttachmentViewException.Reason.MISSING, failure { exporter.options("gone") })
    }

    @Test
    fun `should hand off with the claimed type and the name as sent, while the save takes what the bytes are`() = runTest {
        // Given - a PDF that offers everything, whose name borrows an extension before its own
        received(ITEM, pdfContent(2_000), filename = "report.exe.pdf")
        val exporter = exporter(directory())

        // When
        val options = exporter.options(ITEM)
        val exported = exporter.export(ITEM, ExportAction.SHARE)!!

        // Then - Open with and Share are as they were; only the save's name changes
        assertEquals(ExportOptions(ALL, ExportWarning.OTHER_APP, SaveDocument("report.pdf", PDF)), options)
        assertEquals(PDF, exported.claimedType)
        assertEquals("report.exe.pdf", exported.displayName)
    }

    @Test
    fun `should offer nothing for a whistle item or one that is not here, without decrypting it`() = runTest {
        received("whistle", pdfContent(2_000), conversation = ConversationType.WHISTLE)
        received("remote", pdfContent(2_000), state = TransferState.REMOTE)
        val exporter = exporter(directory())
        // Any decryption would fail: the files are gone
        fake.files.fileFor(fake.fileName("whistle")).delete()
        fake.files.fileFor(fake.fileName("remote")).delete()

        assertEquals(ExportOptions.NONE, exporter.options("whistle"))
        assertEquals(ExportOptions.NONE, exporter.options("remote"))
        assertEquals(ExportOptions.NONE, exporter.options("gone"))
    }

    private suspend fun failure(block: suspend () -> Any?): AttachmentViewException.Reason? = (runCatching { block() }.exceptionOrNull() as? AttachmentViewException)?.reason

    private fun fixtureRow(case: BlobFixture.Positive) = AttachmentEntity(
        id = ITEM,
        messageId = "message-$ITEM",
        conversationId = "conversation-1",
        messageTimestamp = 1_000,
        itemIndex = 0,
        kind = AttachmentKind.FILE.name,
        mediaType = "application/octet-stream",
        filename = "vector.bin",
        size = case.size.toLong(),
        paddedSize = case.paddedSize.toLong(),
        blobId = "blob-$ITEM",
        blobKey = case.key,
        digest = case.digest,
        localFile = fake.fileName(ITEM),
        transferState = TransferState.AVAILABLE.name,
    )

    /** A stream that remembers it was closed. */
    private class ClosingStream : ByteArrayOutputStream() {
        var closed = false

        override fun close() {
            closed = true
            super.close()
        }
    }

    private companion object {
        const val ITEM = "item-1"
        const val AUTHORITY = "com.nyx.nyxchat.export"
        const val PDF = "application/pdf"
        const val OCTET = "application/octet-stream"
        val DOCUMENT: Uri = Uri.parse("content://com.android.providers.downloads.documents/document/42")
        val ALL = setOf(ExportAction.SAVE, ExportAction.OPEN_WITH, ExportAction.SHARE)
        val RANDOM_NAME = Regex("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}(\\.[a-z0-9]+)?")

        /** [size] bytes that sniff as a PDF. */
        fun pdfContent(size: Int): ByteArray = "%PDF-1.7\n".toByteArray(Charsets.ISO_8859_1).let { head -> head + randomContent(size - head.size) }

        /** A ZIP whose first local file header names [entry]. */
        fun zipNamed(entry: String): ByteArray {
            val name = entry.toByteArray(Charsets.US_ASCII)
            val header = ByteArray(30)
            byteArrayOf(0x50, 0x4B, 0x03, 0x04).copyInto(header)
            header[26] = name.size.toByte()
            return header + name + randomContent(500)
        }
    }
}
