package com.nyx.nyxchat.data.attachments.transfer

import android.graphics.Bitmap
import android.net.Uri
import androidx.media3.datasource.DataSource
import androidx.room.Room
import coil3.asImage
import coil3.memory.MemoryCache
import com.nyx.nyxchat.constants.AppConstants
import com.nyx.nyxchat.data.attachments.AttachmentFileStore
import com.nyx.nyxchat.data.attachments.AttachmentSources
import com.nyx.nyxchat.data.attachments.CameraVideos
import com.nyx.nyxchat.data.attachments.CapturedFrameSources
import com.nyx.nyxchat.data.attachments.CapturedFrames
import com.nyx.nyxchat.data.attachments.ContentResolverAttachmentSources
import com.nyx.nyxchat.data.attachments.control.BlobControlFailure
import com.nyx.nyxchat.data.attachments.crypto.BlobCipher
import com.nyx.nyxchat.data.attachments.crypto.NyxBlob
import com.nyx.nyxchat.data.attachments.export.ExportDirectory
import com.nyx.nyxchat.data.attachments.media.EncodedAudioSink
import com.nyx.nyxchat.data.attachments.media.FakeVideoTranscoder
import com.nyx.nyxchat.data.attachments.media.ImageReencoder
import com.nyx.nyxchat.data.attachments.media.RecordingStart
import com.nyx.nyxchat.data.attachments.media.TestMp4
import com.nyx.nyxchat.data.attachments.media.Thumbnailer
import com.nyx.nyxchat.data.attachments.media.VideoProbe
import com.nyx.nyxchat.data.attachments.media.VideoProbeOutcome
import com.nyx.nyxchat.data.attachments.media.VoiceAudioSource
import com.nyx.nyxchat.data.attachments.media.VoiceDraftResult
import com.nyx.nyxchat.data.attachments.media.VoiceDrafts
import com.nyx.nyxchat.data.attachments.media.VoiceEncoder
import com.nyx.nyxchat.data.attachments.media.VoiceMp4Writer
import com.nyx.nyxchat.data.attachments.media.VoiceRecorder
import com.nyx.nyxchat.data.attachments.media.VoiceRecording
import com.nyx.nyxchat.data.attachments.view.AttachmentMemoryCache
import com.nyx.nyxchat.data.attachments.view.AttachmentPlayerFactory
import com.nyx.nyxchat.data.attachments.view.AttachmentPlayers
import com.nyx.nyxchat.data.local.database.TestAppDatabase
import com.nyx.nyxchat.domain.attachment.model.AttachmentKind
import com.nyx.nyxchat.domain.attachment.model.AttachmentSendFailure
import com.nyx.nyxchat.domain.attachment.model.OutboxReplay
import com.nyx.nyxchat.domain.attachment.model.TransferState
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.model.Message
import com.nyx.nyxchat.domain.model.MessageStatus
import com.nyx.nyxchat.domain.repository.WebSocketRepository
import com.nyx.nyxchat.domain.tor.model.PrivacyLevel
import com.nyx.nyxchat.domain.websocket.model.NackCode
import com.nyx.nyxchat.domain.whistle.MailboxReach
import com.nyx.nyxchat.domain.whistle.SentByItself
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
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
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * [TransferManager] (`docs/protocols/attachments.md`, "Lifetimes"): what it hands the scheduler, the app
 * lock's part (every pass and job stopped, the voice drafts discarded, `tmp/` emptied, the stale
 * sweep), a resend from the
 * first incomplete step within the replay window and as a new message past it, what an outbox
 * replay needs, a cancel that deletes the uploaded blobs before the rows, the failures it tells
 * the chat, a download stopped from its ring, and the reschedule and the stale sweep after a PIN.
 * The lock, the PIN and a logout each empty `cacheDir/export/`.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class TransferManagerTest {

    private companion object {
        const val RECEIVED_ID = "received-1"
        const val RECEIVED_ITEM = "received-item"
        const val MESSAGE_ID = "message-1"
        const val NOW = 100L * 86_400_000
        const val DAY = 86_400_000L
        const val PADDED = 30_720L
        const val SOURCE = "content://com.example.documents/document/42"
    }

    /** One request the manager made of the platform. */
    private data class Scheduled(val prepare: Boolean, val upload: Boolean, val bytes: Long)

    /** What the manager asked the platform for. */
    private class FakeScheduler : TransferScheduler {
        val scheduled = mutableListOf<Scheduled>()
        val firstScheduled = CompletableDeferred<Unit>()
        val scheduleCount = MutableStateFlow(0)
        var cancelled = 0
        var result = ScheduleResult.SCHEDULED

        override fun schedule(prepare: Boolean, upload: Boolean, estimatedUploadBytes: Long): ScheduleResult {
            scheduled += Scheduled(prepare, upload, estimatedUploadBytes)
            scheduleCount.value = scheduled.size
            firstScheduled.complete(Unit)
            return result
        }

        var localScheduled = 0

        override fun scheduleLocal(): ScheduleResult {
            localScheduled++
            return result
        }

        val downloadsScheduled = mutableListOf<Long>()
        val downloadCount = MutableStateFlow(0)

        override fun scheduleDownload(estimatedDownloadBytes: Long): ScheduleResult {
            downloadsScheduled += estimatedDownloadBytes
            downloadCount.value = downloadsScheduled.size
            return result
        }

        override fun cancelAll() {
            cancelled++
        }
    }

    @get:Rule
    val folder = TemporaryFolder()

    private lateinit var database: TestAppDatabase
    private lateinit var store: TransferStore
    private lateinit var downloadStore: DownloadStore
    private lateinit var noBackupDir: File
    private lateinit var cacheDir: File
    private val scheduler = FakeScheduler()
    private val grants = FakeBlobGrants()
    private val uploads = FakeBlobUploads()
    private val downloads = FakeBlobDownloads()
    private val tapped = TappedDownloads()
    private val sources = FakeAttachmentSources()
    private val transcoder = FakeVideoTranscoder()
    private val failures = TransferFailures()
    private val triggers = MutableSharedFlow<Unit>()
    private val webSocketRepository: WebSocketRepository = mock()
    private var usable = true
    private var visible = true
    private var connected = true
    private val level = MutableStateFlow(PrivacyLevel.STANDARD)
    private var linked = false

    /** The local clock the replay window is read by. */
    private var now = NOW

    /** How often the sweep read the file names the rows reference. */
    private var referenceReads = 0

    @Before
    fun setUp() = runTest {
        database = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), TestAppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        store = TransferStore(database.attachmentDao(), database.messageDao(), database.transactionRunner())
        downloadStore = DownloadStore(database.attachmentDao(), database.messageDao(), database.conversationDao(), database.transactionRunner())
        noBackupDir = folder.newFolder("no_backup")
        cacheDir = folder.newFolder("cache")
        whenever(webSocketRepository.isConnected).thenReturn(MutableStateFlow(true))
        database.conversationDao().insertConversation(testConversation())
    }

    @After
    fun tearDown() {
        database.close()
    }

    /** The file store over the test database's rows, counting each read of them. */
    private fun TestScope.files() = AttachmentFileStore(
        {
            referenceReads++
            database.attachmentDao().getLocalFileNames()
        },
        StandardTestDispatcher(testScheduler),
        { noBackupDir },
    )

    private fun TestScope.runner(): TransferRunner {
        val files = files()
        return TransferRunner(
            session = { usable },
            store = dagger.Lazy { store },
            preparer = dagger.Lazy { ItemPreparer(store, sources, files, BlobCipher(), ImageReencoder(), Thumbnailer(), transcoder, { usable }, FixedMediaQuality(), StandardTestDispatcher(testScheduler)) },
            uploader = dagger.Lazy { ItemUploader(store, grants, uploads, files, { usable }, FakeWhistleAttachments()) { NOW } },
            dispatch = dagger.Lazy {
                object : AttachmentDispatch {
                    override suspend fun dispatchUploaded(messageId: String): Message? = null

                    override suspend fun awaitsPeer(messageId: String): Boolean = false
                }
            },
            webSocketRepository = dagger.Lazy { webSocketRepository },
            downloads = dagger.Lazy { downloadStore },
            downloader = dagger.Lazy { ItemDownloader(downloadStore, grants, downloads, files, { usable }, StandardTestDispatcher(testScheduler)) },
            tapped = tapped,
            failures = failures,
            sleep = { },
        )
    }

    /** `cacheDir/export/`, which [com.nyx.nyxchat.data.attachments.export.ExportDirectoryTest] holds to its own rules. */
    private fun TestScope.exports() = ExportDirectory({ cacheDir }, backgroundScope, StandardTestDispatcher(testScheduler), { now }, { testScheduler.currentTime })

    /** A copy of an item handed to another app, in `export/`. */
    private fun exported(name: String = "0e5b7a52-0d3c-4a43-a0a6-6b5f7d0a3c11.pdf"): File = File(File(cacheDir, "export"), name).apply {
        parentFile!!.mkdirs()
        writeBytes(ByteArray(100) { 1 })
    }

    /** The automatic downloads, which [AutoDownloadsTest] holds to their own rules. */
    private val autoDownloads: AutoDownloads = mock()

    /** What the manager asked of the whistle lane's transfers. */
    private class RecordingWhistleDriver : WhistleTransferDriver {
        /** The chats kicked, each with whether the person asked. */
        val kicked = mutableListOf<Pair<String, Boolean>>()
        var stopped = 0
        var resumed = 0
        val cancelled = mutableListOf<String?>()

        /** The chats whose turn of an act on several came. */
        val inTurn = mutableListOf<String>()

        override fun kickInTurn(conversationId: String) {
            inTurn += conversationId
        }

        override fun kick(conversationId: String, asked: Boolean) {
            kicked += conversationId to asked
        }

        override fun cancelRunning(messageId: String?) {
            cancelled += messageId
        }

        override fun stop() {
            stopped++
        }

        override fun resume() {
            resumed++
        }
    }

    private val whistleDriver = RecordingWhistleDriver()

    /** The deletes of fetched whistle blobs, which [WhistleBlobDeletesTest] holds to their own rules. */
    private val blobDeletes: WhistleBlobDeletes = mock()

    private fun TestScope.manager(runner: TransferRunner = runner(), files: AttachmentFileStore = files(), sources: AttachmentSources = this@TransferManagerTest.sources, whistleLanes: WhistleBlobLanes = NoWhistleBlobLanes) = TransferManager(
        scheduler = scheduler,
        runner = dagger.Lazy { runner },
        store = dagger.Lazy { store },
        downloads = dagger.Lazy { downloadStore },
        autoDownloads = dagger.Lazy { autoDownloads },
        tapped = tapped,
        grants = dagger.Lazy { grants },
        blobDeletes = dagger.Lazy { blobDeletes },
        files = files,
        exports = exports(),
        sources = sources,
        failures = failures,
        session = { usable },
        triggers = triggers,
        scope = backgroundScope,
        clock = { now },
        visible = { visible },
        connected = { connected },
        level = level,
        linkedDevice = { linked },
        whistleTransfers = dagger.Lazy { whistleDriver },
        whistleLanes = dagger.Lazy { whistleLanes },
    )

    /** The voice drafts over [files], made while the session is usable. */
    private fun TestScope.drafts(files: AttachmentFileStore = files(), newKey: () -> ByteArray = { BlobCipher().newKey() }) = VoiceDrafts(files, BlobCipher(), StandardTestDispatcher(testScheduler), sessionOpen = { usable }, newKey = newKey)

    /** Attachments' part of the app lock over [manager], with no recording under way by default. */
    private fun TestScope.lockCleanup(
        manager: TransferManager,
        players: AttachmentPlayers = AttachmentPlayers(),
        imageCache: AttachmentMemoryCache = AttachmentMemoryCache(RuntimeEnvironment.getApplication()),
        drafts: VoiceDrafts = drafts(),
        recorder: VoiceRecorder = VoiceRecorder({ null }, { error("no encoder") }, { error("no tmp file") }, ::VoiceMp4Writer, StandardTestDispatcher(testScheduler)),
        exports: ExportDirectory = exports(),
    ) = TransferLockCleanup(dagger.Lazy { manager }, dagger.Lazy { players }, dagger.Lazy { imageCache }, dagger.Lazy { drafts }, dagger.Lazy { recorder }, dagger.Lazy { exports })

    /** A voice note recorded into `tmp/` of [files] and encrypted into a draft by [drafts]. */
    private suspend fun voiceDraft(files: AttachmentFileStore, drafts: VoiceDrafts) = (drafts.finalise(VoiceRecording(files.newTmpFile().apply { writeBytes(TestMp4.file()) }, 7_400, byteArrayOf(1, 2, 3))) as VoiceDraftResult.Ready).draft

    private suspend fun message(status: MessageStatus = MessageStatus.SENDING, id: String = MESSAGE_ID) {
        database.messageDao().insertMessage(testMessage(id, status))
    }

    private suspend fun state(itemId: String) = database.attachmentDao().getAttachment(itemId)?.transferState

    /** An `ENCRYPTED` item of [messageId] with its file on disk. */
    private suspend fun encrypted(itemId: String = "item-1", messageId: String = MESSAGE_ID, localFile: String = "a.nyxb") {
        ciphertextFile(File(noBackupDir, "attachments"), localFile, NyxBlob.ciphertextSize(PADDED))
        database.attachmentDao().insertAttachments(
            listOf(testItem(itemId, messageId, TransferState.ENCRYPTED, paddedSize = PADDED, localFile = localFile, blobKey = ByteArray(32), digest = ByteArray(32))),
        )
    }

    /** Starts an upload pass on [runner] and returns it once its first PUT hangs. */
    private suspend fun TestScope.uploadInFlight(runner: TransferRunner): Deferred<TransferPassResult> {
        grants.grant()
        val putStarted = CompletableDeferred<Unit>()
        uploads.onPut = {
            putStarted.complete(Unit)
            CompletableDeferred<Unit>().await()
        }
        val pass = async { runner.run(setOf(TransferPhase.UPLOAD)) }
        putStarted.await()
        return pass
    }

    // sending

    @Test
    fun `should start the preparation and the upload for a new message`() = runTest {
        // Given
        message()
        database.attachmentDao().insertAttachments(listOf(testItem("item-1", MESSAGE_ID, TransferState.PREPARING, size = 10_000, sourceUri = "content://x/1")))

        // When
        manager().enqueueSend(MESSAGE_ID)

        // Then - preparation asked for, and an estimate of what the upload moves
        assertEquals(1, scheduler.scheduled.size)
        assertTrue(scheduler.scheduled.single().prepare)
        assertTrue(scheduler.scheduled.single().upload)
        assertTrue(scheduler.scheduled.single().bytes > 10_000)
    }

    @Test
    fun `should keep an encrypted note message at once, with no job asked for`() = runTest {
        // Given - a voice note of the note to self: encrypted when its recording stopped
        database.conversationDao().insertConversation(testConversation(id = "note-1", type = ConversationType.NOTE_TO_SELF))
        database.messageDao().insertMessage(testMessage(MESSAGE_ID, conversationId = "note-1"))
        encrypted()

        // When
        manager().enqueueSend(MESSAGE_ID)

        // Then
        assertEquals(TransferState.AVAILABLE.name, state("item-1"))
        assertEquals(MessageStatus.SENT.name, database.messageDao().getMessageById(MESSAGE_ID)?.status)
        assertEquals(emptyList<Scheduled>(), scheduler.scheduled)
    }

    @Test
    fun `should ask for a local pass and no upload job for a note message waiting for its preparation`() = runTest {
        // Given - a photo of the note to self, still to prepare
        database.conversationDao().insertConversation(testConversation(id = "note-1", type = ConversationType.NOTE_TO_SELF))
        database.messageDao().insertMessage(testMessage(MESSAGE_ID, conversationId = "note-1"))
        database.attachmentDao().insertAttachments(listOf(testItem("item-1", MESSAGE_ID, TransferState.PREPARING, size = 10_000, sourceUri = "content://x/1")))

        // When
        manager().enqueueSend(MESSAGE_ID)

        // Then - nothing is uploaded, so no job that needs a network; the pass that keeps it needs none
        assertEquals(emptyList<Scheduled>(), scheduler.scheduled)
        assertEquals(1, scheduler.localScheduled)
    }

    @Test
    fun `should ask for a local pass for a note item left encrypted, and for no upload`() = runTest {
        // Given - the process died between the encryption and the keeping
        database.conversationDao().insertConversation(testConversation(id = "note-1", type = ConversationType.NOTE_TO_SELF))
        database.messageDao().insertMessage(testMessage(MESSAGE_ID, conversationId = "note-1"))
        database.attachmentDao().insertAttachments(
            listOf(testItem("item-1", MESSAGE_ID, TransferState.ENCRYPTED, paddedSize = PADDED, localFile = "a.nyxb", blobKey = ByteArray(32), digest = ByteArray(32))),
        )

        // When
        manager().rescheduleAfterPin()

        // Then
        assertEquals(emptyList<Scheduled>(), scheduler.scheduled)
        assertEquals(1, scheduler.localScheduled)
    }

    @Test
    fun `should ask for a local pass and no upload job for a scheduled message waiting for its preparation`() = runTest {
        // Given - a photo scheduled for later, still to prepare
        database.messageDao().insertMessage(testMessage(MESSAGE_ID, status = MessageStatus.SCHEDULED, timestamp = NOW + DAY).copy(scheduledAt = NOW + DAY))
        database.attachmentDao().insertAttachments(listOf(testItem("item-1", MESSAGE_ID, TransferState.PREPARING, size = 10_000, sourceUri = "content://x/1")))

        // When
        manager().enqueueSend(MESSAGE_ID)

        // Then - nothing is uploaded before its time, so no job that needs a network
        assertEquals(emptyList<Scheduled>(), scheduler.scheduled)
        assertEquals(1, scheduler.localScheduled)
    }

    @Test
    fun `should ask for nothing for a scheduled item that is prepared and waits for its time`() = runTest {
        database.messageDao().insertMessage(testMessage(MESSAGE_ID, status = MessageStatus.SCHEDULED, timestamp = NOW + DAY).copy(scheduledAt = NOW + DAY))
        database.attachmentDao().insertAttachments(
            listOf(testItem("item-1", MESSAGE_ID, TransferState.ENCRYPTED, paddedSize = PADDED, localFile = "a.nyxb", blobKey = ByteArray(32), digest = ByteArray(32))),
        )

        manager().rescheduleAfterPin()

        assertEquals(emptyList<Scheduled>(), scheduler.scheduled)
        assertEquals(0, scheduler.localScheduled)
    }

    @Test
    fun `should ask no grant and delete nothing when a cancelled message has no known lane`() = runTest {
        database.conversationDao().insertConversation(testConversation(id = "odd-1").copy(type = "SOMETHING_NEW"))
        database.messageDao().insertMessage(testMessage(MESSAGE_ID, conversationId = "odd-1"))
        database.attachmentDao().insertAttachments(
            listOf(testItem("item-1", MESSAGE_ID, TransferState.UPLOADED, localFile = "a.nyxb", blobId = TEST_BLOB_ID, uploadedAt = NOW)),
        )

        val cancelled = manager().cancel(MESSAGE_ID)

        assertFalse(cancelled)
        assertEquals(emptyList<String>(), grants.deleted)
        assertEquals(listOf("item-1"), database.attachmentDao().getAttachmentsForMessage(MESSAGE_ID).map { it.id })
    }

    @Test
    fun `should cancel a scheduled message's preparation and remove its rows`() = runTest {
        database.messageDao().insertMessage(testMessage(MESSAGE_ID, status = MessageStatus.SCHEDULED, timestamp = NOW + DAY).copy(scheduledAt = NOW + DAY))
        database.attachmentDao().insertAttachments(listOf(testItem("item-1", MESSAGE_ID, TransferState.PREPARING, size = 10_000, sourceUri = "content://x/1")))

        val cancelled = manager().cancel(MESSAGE_ID)

        assertTrue(cancelled)
        assertEquals(null, database.messageDao().getMessageById(MESSAGE_ID))
        assertEquals(emptyList<Any>(), database.attachmentDao().getAttachmentsForMessage(MESSAGE_ID))
    }

    @Test
    fun `should ask for the network jobs and a local pass when a note and a message wait together`() = runTest {
        // Given
        database.conversationDao().insertConversation(testConversation(id = "note-1", type = ConversationType.NOTE_TO_SELF))
        database.messageDao().insertMessage(testMessage("note-msg", conversationId = "note-1"))
        database.attachmentDao().insertAttachments(listOf(testItem("note-item", "note-msg", TransferState.PREPARING, size = 10_000, sourceUri = "content://x/2")))
        message()
        database.attachmentDao().insertAttachments(listOf(testItem("item-1", MESSAGE_ID, TransferState.PREPARING, size = 10_000, sourceUri = "content://x/1")))

        // When
        manager().enqueueSend(MESSAGE_ID)

        // Then - the upload counts the message with a recipient only
        assertEquals(listOf(true to true), scheduler.scheduled.map { it.prepare to it.upload })
        // 10 000 bytes pad to the 64 KiB floor, one object of 65 624 bytes, and the note's item adds none
        assertEquals(65_624L, scheduler.scheduled.single().bytes)
        assertEquals(1, scheduler.localScheduled)
    }

    @Test
    fun `should reschedule what is left after a PIN, and nothing when nothing is`() = runTest {
        // Given - nothing
        val manager = manager()
        manager.rescheduleAfterPin()
        assertEquals(emptyList<Scheduled>(), scheduler.scheduled)

        // When - an upload a cold-process job could not start
        message()
        database.attachmentDao().insertAttachments(
            listOf(testItem("item-1", MESSAGE_ID, TransferState.ENCRYPTED, paddedSize = PADDED, localFile = "a.nyxb", blobKey = ByteArray(32), digest = ByteArray(32))),
        )
        manager.rescheduleAfterPin()

        // Then - the upload only
        assertEquals(listOf(Scheduled(prepare = false, upload = true, bytes = NyxBlob.ciphertextSize(PADDED))), scheduler.scheduled)
    }

    @Test
    fun `should wake the deletes of fetched whistle blobs after a PIN, and not without a usable session`() = runTest {
        // Given
        val manager = manager()

        // When - no usable session
        usable = false
        manager.rescheduleAfterPin()

        // Then
        verify(blobDeletes, never()).wake()

        // When - a PIN
        usable = true
        manager.rescheduleAfterPin()

        // Then
        verify(blobDeletes).wake()
    }

    @Test
    fun `should reschedule on the next connection or foregrounding after a job ended waiting`() = runTest {
        // Given - a job that checkpointed for want of a socket
        message()
        database.attachmentDao().insertAttachments(
            listOf(testItem("item-1", MESSAGE_ID, TransferState.ENCRYPTED, paddedSize = PADDED, localFile = "a.nyxb", blobKey = ByteArray(32), digest = ByteArray(32))),
        )
        val manager = manager()
        runCurrent()
        manager.rescheduleLater()

        // When
        triggers.emit(Unit)

        // Then - the reschedule reads the queue on Room's own thread first
        scheduler.firstScheduled.await()
        assertEquals(1, scheduler.scheduled.size)
    }

    @Test
    fun `should hand an item whose preparation outlasted the upload pass's wait to a new upload job`() = runTest {
        // Given - a send, which asks for the preparation and the upload pass together
        message()
        sources.add(SOURCE, ByteArray(5_000) { 3 })
        database.attachmentDao().insertAttachments(listOf(testItem("item-1", MESSAGE_ID, TransferState.PREPARING, size = 5_000, sourceUri = SOURCE)))
        val runner = runner()
        val manager = manager(runner)
        manager.enqueueSend(MESSAGE_ID)
        // ...and an upload pass that stops waiting for a preparation that takes longer than it waits
        assertEquals(TransferPassResult.Done, runner.run(setOf(TransferPhase.UPLOAD)))
        assertEquals(TransferState.PREPARING.name, state("item-1"))

        // When - the preparation (PrepareService) ends
        TransferJob(session = { usable }, runner = dagger.Lazy { runner }, manager = dagger.Lazy { manager }, store = dagger.Lazy { store }).run(setOf(TransferPhase.PREPARE)) { }

        // Then - what it prepared goes to a new upload job rather than waiting for the next PIN
        assertEquals(TransferState.ENCRYPTED.name, state("item-1"))
        assertEquals(2, scheduler.scheduled.size)
        val handOver = scheduler.scheduled.last()
        assertEquals(false to true, handOver.prepare to handOver.upload)
        assertTrue(handOver.bytes > 5_000)
    }

    @Test
    fun `should leave what a preparation prepared to the upload pass still running`() = runTest {
        // Given - an upload pass busy with one message
        message()
        encrypted()
        val runner = runner()
        val manager = manager(runner)
        val pass = uploadInFlight(runner)
        // ...and a second whose item a preparation has just encrypted
        message(id = "message-2")
        encrypted(itemId = "item-2", messageId = "message-2", localFile = "b.nyxb")

        // When
        manager.afterPreparation()

        // Then - the running pass takes it; no job replaces it
        assertEquals(emptyList<Scheduled>(), scheduler.scheduled)
        runner.cancelRunning()
        assertEquals(TransferPassResult.Stopped, pass.await())
    }

    @Test
    fun `should start only the preparation for a send while an upload pass runs`() = runTest {
        // Given - an upload in flight
        message()
        encrypted()
        val runner = runner()
        val manager = manager(runner)
        val pass = uploadInFlight(runner)

        // When - the user sends another file
        message(id = "message-2")
        database.attachmentDao().insertAttachments(listOf(testItem("item-2", "message-2", TransferState.PREPARING, size = 100, sourceUri = SOURCE)))
        manager.enqueueSend("message-2")

        // Then - an upload job under the same id would stop the pass in flight
        assertEquals(listOf(true to false), scheduler.scheduled.map { it.prepare to it.upload })
        runner.cancelRunning()
        assertEquals(TransferPassResult.Stopped, pass.await())
    }

    @Test
    fun `should ask the platform for a send that comes while the last job waits out its back-off`() = runTest {
        // Given - the API 26-33 job ended asking for its back-off
        message()
        encrypted()
        repeat(5) { grants.fail(BlobControlFailure.Refused(NackCode.UNAVAILABLE, retryAfterSeconds = null)) }
        val runner = runner()
        val manager = manager(runner)
        assertTrue(runner.run(setOf(TransferPhase.PREPARE, TransferPhase.UPLOAD)) is TransferPassResult.Retry)

        // When - the user sends another file
        message(id = "message-2")
        database.attachmentDao().insertAttachments(listOf(testItem("item-2", "message-2", TransferState.PREPARING, size = 100, sourceUri = SOURCE)))
        manager.enqueueSend("message-2")

        // Then - a job now, which the platform scheduler puts in place of the one backing off
        assertEquals(listOf(true to true), scheduler.scheduled.map { it.prepare to it.upload })
    }

    // the app lock

    @Test
    fun `should stop every pass and job, release the players, clear the image cache and empty tmp at the lock`() = runTest {
        // Given - an upload in flight, a preparation's plaintext in tmp, a voice note playing and
        // a decoded image in the memory cache
        message()
        ciphertextFile(File(noBackupDir, "attachments"), "a.nyxb", NyxBlob.ciphertextSize(PADDED))
        database.attachmentDao().insertAttachments(
            listOf(testItem("item-1", MESSAGE_ID, TransferState.ENCRYPTED, paddedSize = PADDED, localFile = "a.nyxb", blobKey = ByteArray(32), digest = ByteArray(32))),
        )
        val draft = ciphertextFile(File(noBackupDir, "tmp"), "recording.mp4", 1_000)
        grants.grant()
        val putStarted = CompletableDeferred<Unit>()
        uploads.onPut = {
            putStarted.complete(Unit)
            CompletableDeferred<Unit>().await()
        }
        val players = AttachmentPlayers()
        val player = AttachmentPlayerFactory(RuntimeEnvironment.getApplication(), { DataSource.Factory { error("nothing plays here") } }, players)
            .create("voice-1", AttachmentKind.VOICE)
            .apply { playWhenReady = true }
        val imageCache = AttachmentMemoryCache(RuntimeEnvironment.getApplication())
        imageCache.cache()[MemoryCache.Key("nyx-attachment:ITEM:image-1")] = MemoryCache.Value(Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888).asImage())
        val runner = runner()
        val manager = manager(runner)
        val pass = async { runner.run(setOf(TransferPhase.UPLOAD)) }
        putStarted.await()

        // When - the lock deadline passes
        lockCleanup(manager, players, imageCache).onLocked()

        // Then - the chunk in flight aborted, the jobs cancelled, the player paused and released,
        // the image cache empty, tmp/ empty; the grant kept to resume
        assertEquals(TransferPassResult.Stopped, pass.await())
        assertEquals(1, scheduler.cancelled)
        assertFalse(player.playWhenReady)
        assertTrue(player.isReleased)
        assertEquals(0, imageCache.cache().size)
        assertFalse(draft.exists())
        assertEquals(TransferState.UPLOADING.name, state("item-1"))
        assertEquals(MessageStatus.SENDING.name, database.messageDao().getMessageById(MESSAGE_ID)!!.status)
    }

    @Test
    fun `should stop a transcode at the lock, leaving nothing of the video in tmp, and prepare it again after the PIN`() = runTest {
        // Given - a picked video whose transcode has written part of its output to tmp/
        message()
        sources.add(SOURCE, ByteArray(10), mediaType = "video/mp4")
        database.attachmentDao().insertAttachments(listOf(testItem("item-1", MESSAGE_ID, TransferState.PREPARING, size = 10, sourceUri = SOURCE).copy(kind = AttachmentKind.VIDEO.name, mediaType = "video/mp4", filename = null)))
        transcoder.probeAnswer = VideoProbeOutcome.Probed(VideoProbe(1_920, 1_080, 90, 5_000))
        val started = CompletableDeferred<Unit>()
        transcoder.onTranscode = { output, _ ->
            output.writeBytes(ByteArray(64_000) { 3 })
            started.complete(Unit)
            awaitCancellation()
        }
        val runner = runner()
        val manager = manager(runner)
        val pass = async { runner.run(setOf(TransferPhase.PREPARE)) }
        started.await()
        assertEquals(1, File(noBackupDir, "tmp").listFiles()!!.size)

        // When - the lock deadline passes
        lockCleanup(manager).onLocked()

        // Then - the transcode stopped, its output gone, the item still to prepare from its source
        assertEquals(TransferPassResult.Stopped, pass.await())
        assertTrue(transcoder.stoppedBy.single() is kotlinx.coroutines.CancellationException)
        assertEquals(emptyList<String>(), File(noBackupDir, "tmp").listFiles().orEmpty().map { it.name })
        assertEquals(emptyList<String>(), File(noBackupDir, "attachments").listFiles().orEmpty().map { it.name })
        val item = database.attachmentDao().getAttachment("item-1")!!
        assertEquals(TransferState.PREPARING.name to SOURCE, item.transferState to item.sourceUri)
        assertNull(item.blobKey)
        assertEquals(emptyList<String>(), sources.released)
        assertEquals(MessageStatus.SENDING.name, database.messageDao().getMessageById(MESSAGE_ID)!!.status)

        // When - after the PIN the preparation runs again
        transcoder.onTranscode = { output, _ ->
            output.writeBytes(transcoder.output)
            transcoder.transcoded
        }
        val again = runner.run(setOf(TransferPhase.PREPARE))

        // Then
        assertEquals(TransferPassResult.Done, again)
        assertEquals(TransferState.ENCRYPTED.name, state("item-1"))
        assertEquals(listOf(SOURCE), sources.released)
    }

    @Test
    fun `should stop every pass and job and empty tmp at a logout`() = runTest {
        // Given - an upload in flight, and a preparation's plaintext in tmp
        message()
        encrypted()
        val draft = ciphertextFile(File(noBackupDir, "tmp"), "recording.mp4", 1_000)
        val runner = runner()
        val manager = manager(runner)
        val pass = uploadInFlight(runner)

        // When
        manager.stopAtLogout()

        // Then - as at the lock
        assertEquals(TransferPassResult.Stopped, pass.await())
        assertEquals(1, scheduler.cancelled)
        assertFalse(draft.exists())
    }

    // resend

    @Test
    fun `should resume each item of a claimed message from its first incomplete step`() = runTest {
        // Given - a message a resend claimed back to SENDING, its items failed at different steps
        message()
        database.attachmentDao().insertAttachments(
            listOf(
                testItem("uploaded", MESSAGE_ID, TransferState.FAILED, index = 0, paddedSize = PADDED, localFile = "a", blobKey = ByteArray(32), digest = ByteArray(32), blobId = TEST_BLOB_ID, uploadedAt = NOW - DAY),
                testItem("uploading", MESSAGE_ID, TransferState.FAILED, index = 1, paddedSize = PADDED, localFile = "b", blobKey = ByteArray(32), digest = ByteArray(32), blobId = "iy7Z1u_E9jHEhjwiMU7tpg", uploadUrl = "gcs https://storage.googleapis.com/upload/storage/v1/b/x/o?upload_id=1"),
                testItem("encrypted", MESSAGE_ID, TransferState.FAILED, index = 2, paddedSize = PADDED, localFile = "c", blobKey = ByteArray(32), digest = ByteArray(32)),
                testItem("preparing", MESSAGE_ID, TransferState.FAILED, index = 3, size = 100, sourceUri = "content://x/4"),
            ),
        )

        // When
        val step = manager().resend(MESSAGE_ID)

        // Then
        assertEquals(ResendStep.TRANSFER, step)
        assertEquals(TransferState.UPLOADED.name, state("uploaded"))
        assertEquals(TransferState.UPLOADING.name, state("uploading"))
        assertEquals(TransferState.ENCRYPTED.name, state("encrypted"))
        assertEquals(TransferState.PREPARING.name, state("preparing"))
        assertEquals(1, scheduler.scheduled.size)
        assertTrue("the preparation is asked for", scheduler.scheduled.single().prepare)
    }

    @Test
    fun `should send the descriptor with the outbox when every item is uploaded and fresh`() = runTest {
        // Given
        message()
        database.attachmentDao().insertAttachments(
            listOf(testItem("uploaded", MESSAGE_ID, TransferState.FAILED, paddedSize = PADDED, localFile = "a", blobKey = ByteArray(32), digest = ByteArray(32), blobId = TEST_BLOB_ID, uploadedAt = NOW - 28 * DAY)),
        )

        // When
        val step = manager().resend(MESSAGE_ID)

        // Then - no job: the descriptor goes now
        assertEquals(ResendStep.DISPATCH, step)
        assertEquals(TransferState.UPLOADED.name, state("uploaded"))
        assertEquals(emptyList<Scheduled>(), scheduler.scheduled)
    }

    @Test
    fun `should refuse a resend once a blob is past uploaded_at plus R minus one day`() = runTest {
        // Given - a claimed message, uploaded 29 days and one hour ago, with a second item to upload
        message()
        database.attachmentDao().insertAttachments(
            listOf(
                testItem("uploaded", MESSAGE_ID, TransferState.UPLOADED, index = 0, paddedSize = PADDED, localFile = "a", blobKey = ByteArray(32), digest = ByteArray(32), blobId = TEST_BLOB_ID, uploadedAt = NOW - 29 * DAY - 3_600_000),
                testItem("encrypted", MESSAGE_ID, TransferState.FAILED, index = 1, paddedSize = PADDED, localFile = "b", blobKey = ByteArray(32), digest = ByteArray(32)),
            ),
        )

        // When
        val step = manager().resend(MESSAGE_ID)

        // Then - back to FAILED, every item shown as expired before sending; nothing scheduled
        assertEquals(ResendStep.EXPIRED, step)
        assertEquals(MessageStatus.FAILED.name, database.messageDao().getMessageById(MESSAGE_ID)!!.status)
        assertEquals(TransferState.EXPIRED_BEFORE_SENDING.name, state("uploaded"))
        assertEquals(TransferState.EXPIRED_BEFORE_SENDING.name, state("encrypted"))
        assertEquals(emptyList<Scheduled>(), scheduler.scheduled)
    }

    /** What the item of [failedUploaded] holds, and this device's own copy of it, sealed under the item's key. */
    private val uploadedContent = ByteArray(30_000) { (it % 251).toByte() }
    private val uploadedCopy = sealObject(uploadedContent, key = ByteArray(32) { 1 })

    /**
     * A `FAILED` message whose one item was uploaded at [uploadedAt], as the app leaves it: its
     * source cleared and its grant given back at encryption, and this device's own copy of
     * the object in [localFile].
     */
    private suspend fun failedUploaded(uploadedAt: Long, id: String = MESSAGE_ID, itemId: String = "uploaded", localFile: String = "a.nyxb") {
        File(File(noBackupDir, "attachments").apply { mkdirs() }, localFile).writeBytes(uploadedCopy.bytes)
        database.messageDao().insertMessage(testMessage(id, MessageStatus.FAILED).copy(content = "The second page"))
        database.attachmentDao().insertAttachments(
            listOf(
                testItem(itemId, id, TransferState.UPLOADED, size = uploadedCopy.size, paddedSize = uploadedCopy.paddedSize, localFile = localFile, blobKey = uploadedCopy.key, digest = uploadedCopy.digest, blobId = TEST_BLOB_ID, uploadedAt = uploadedAt),
            ),
        )
    }

    @Test
    fun `should reuse an uploaded blob until uploaded_at plus R minus one day by the local clock, and not from then on`() = runTest {
        // Given - R − 1 day after the upload, less one millisecond
        val window = AppConstants.Attachments.REPLAY_WINDOW_MS
        assertEquals(29 * DAY, window)
        failedUploaded(uploadedAt = NOW)
        val manager = manager()
        now = NOW + window - 1

        // When / Then - still within: the descriptor goes with the outbox, as a text does
        assertEquals(OutboxReplay.SEND, manager.replayOf(MESSAGE_ID))
        assertEquals(TransferState.UPLOADED.name, state("uploaded"))

        // When / Then - at R − 1 day: expired, and shown so
        now = NOW + window
        assertEquals(OutboxReplay.EXPIRED, manager.replayOf(MESSAGE_ID))
        assertEquals(TransferState.EXPIRED_BEFORE_SENDING.name, state("uploaded"))
        assertEquals(MessageStatus.FAILED.name, database.messageDao().getMessageById(MESSAGE_ID)!!.status)

        // ...and a clock set back afterwards does not bring the blob back
        now = NOW
        assertEquals(OutboxReplay.EXPIRED, manager.replayOf(MESSAGE_ID))
    }

    @Test
    fun `should resend at the window's last millisecond under the same id, and fail it back at the window`() = runTest {
        // Given - a claimed message one millisecond inside its window
        message()
        database.attachmentDao().insertAttachments(listOf(testItem("uploaded", MESSAGE_ID, TransferState.UPLOADED, paddedSize = PADDED, localFile = "a", blobKey = ByteArray(32), digest = ByteArray(32), blobId = TEST_BLOB_ID, uploadedAt = NOW)))
        val manager = manager()
        now = NOW + AppConstants.Attachments.REPLAY_WINDOW_MS - 1

        // When / Then
        assertEquals(ResendStep.DISPATCH, manager.resend(MESSAGE_ID))

        // When / Then - at the window itself
        now = NOW + AppConstants.Attachments.REPLAY_WINDOW_MS
        assertEquals(ResendStep.EXPIRED, manager.resend(MESSAGE_ID))
    }

    @Test
    fun `should upload anew, never send as it stands, what the account was granted in a linked device's mailbox chat`() = runTest {
        // Given - a failed message whose object the account uploaded before the chat's blobs went by its mailbox
        failedUploaded(uploadedAt = NOW - DAY)
        store = TransferStore(
            database.attachmentDao(),
            database.messageDao(),
            database.transactionRunner(),
            mailboxChats = { "did:mailbox" },
            linked = object : LinkedAccount {
                override suspend fun sharesNoteAttachments() = false

                override suspend fun isLinkedDevice() = true
            },
        )
        val manager = manager()

        // When / Then - the outbox does not send its descriptor
        assertEquals(OutboxReplay.TRANSFER, manager.replayOf(MESSAGE_ID))

        // When / Then - nor does a resend: the item is prepared again
        database.messageDao().transitionStatus(MESSAGE_ID, listOf(MessageStatus.FAILED.name), MessageStatus.SENDING.name)
        assertEquals(ResendStep.TRANSFER, manager.resend(MESSAGE_ID))
        assertEquals(TransferState.PREPARING.name, state("uploaded"))
    }

    @Test
    fun `should say what a replay needs, a text, an upload, or nothing beyond the descriptor`() = runTest {
        // Given - a text, a message with an item still to upload, and one with every item uploaded
        database.messageDao().insertMessage(testMessage("text", MessageStatus.FAILED))
        database.messageDao().insertMessage(testMessage("to-upload", MessageStatus.FAILED))
        database.attachmentDao().insertAttachments(listOf(testItem("item-2", "to-upload", TransferState.FAILED, paddedSize = PADDED, localFile = "b", blobKey = ByteArray(32), digest = ByteArray(32))))
        failedUploaded(uploadedAt = NOW - DAY)
        val manager = manager()

        // When / Then
        assertEquals(OutboxReplay.SEND, manager.replayOf("text"))
        assertEquals(OutboxReplay.TRANSFER, manager.replayOf("to-upload"))
        assertEquals(OutboxReplay.SEND, manager.replayOf(MESSAGE_ID))
        assertEquals("nothing moved", TransferState.FAILED.name, state("item-2"))
    }

    @Test
    fun `should send a message past its window again as a new message, encrypted again from this device's copy under a new key`() = runTest {
        // Given - uploaded 30 days ago; its source went at encryption, and this device kept its copy
        failedUploaded(uploadedAt = NOW - 30 * DAY)
        val runner = runner()
        val manager = manager(runner)

        // When
        val newId = manager.resendAsNew(MESSAGE_ID)

        // Then - a new message with a new id, SENDING, at the local clock's time, in the old one's place
        assertNotNull(newId)
        assertTrue(newId != MESSAGE_ID)
        val replacement = database.messageDao().getMessageById(newId!!)!!
        assertEquals(MessageStatus.SENDING.name, replacement.status)
        // ...which goes out under its own id: the copy of the old row would have kept the old wire id
        assertEquals(newId, replacement.wireId)
        assertEquals("The second page", replacement.content)
        assertEquals(TEST_CONVERSATION_ID, replacement.conversationId)
        assertEquals(NOW, replacement.timestamp)
        assertNull("the old message goes, with its rows", database.messageDao().getMessageById(MESSAGE_ID))
        assertNull(database.attachmentDao().getAttachment("uploaded"))
        // ...with a new item PREPARING from the copy, with nothing of the old upload
        val item = database.attachmentDao().getAttachmentsForMessage(newId).single()
        assertTrue(item.id != "uploaded")
        assertEquals(TransferState.PREPARING.name, item.transferState)
        assertEquals("a.nyxb", item.sourceUri)
        assertEquals(30_000L, item.size)
        assertEquals("report.pdf", item.filename)
        assertNull(item.blobId)
        assertNull(item.digest)
        assertNull(item.localFile)
        assertNull(item.uploadUrl)
        assertNull(item.uploadedAt)
        // ...which a failure before it is encrypted again takes back to PREPARING, never to the old ciphertext
        assertEquals(TransferState.PREPARING, TransferStore.firstIncompleteStep(item.copy(localFile = "partial.nyxb", transferState = TransferState.FAILED.name)))
        // ...handed to a preparation and a new upload
        assertEquals(listOf(true to true), scheduler.scheduled.map { it.prepare to it.upload })

        // When - the preparation (PrepareService) runs
        TransferJob(session = { usable }, runner = dagger.Lazy { runner }, manager = dagger.Lazy { manager }, store = dagger.Lazy { store }).run(setOf(TransferPhase.PREPARE)) { }

        // Then - ENCRYPTED into a new file under a new key, with a new digest
        val encrypted = database.attachmentDao().getAttachment(item.id)!!
        assertEquals(TransferState.ENCRYPTED.name, encrypted.transferState)
        assertNull(encrypted.sourceUri)
        assertTrue(encrypted.localFile != "a.nyxb")
        assertFalse(uploadedCopy.key.contentEquals(encrypted.blobKey))
        assertFalse(uploadedCopy.digest.contentEquals(encrypted.digest))
        val file = File(File(noBackupDir, "attachments"), encrypted.localFile!!)
        val decrypted = java.io.ByteArrayOutputStream()
        file.inputStream().use { BlobCipher().decrypt(it, decrypted, encrypted.blobKey!!, encrypted.size, encrypted.paddedSize, encrypted.digest!!) }
        assertTrue("the same content", uploadedContent.contentEquals(decrypted.toByteArray()))
        assertFalse("the copy goes once the item is encrypted again", File(File(noBackupDir, "attachments"), "a.nyxb").exists())
        // ...and goes to a new upload
        assertEquals(false to true, scheduler.scheduled.last().let { it.prepare to it.upload })
    }

    @Test
    fun `should send again an item that still had this device's copy to be encrypted from`() = runTest {
        // Given - one item uploaded long ago, and one that was given a copy and not yet encrypted
        failedUploaded(uploadedAt = NOW - 30 * DAY)
        File(File(noBackupDir, "attachments"), "b.nyxb").writeBytes(uploadedCopy.bytes)
        database.attachmentDao().insertAttachments(
            listOf(testItem("copied", MESSAGE_ID, TransferState.FAILED, index = 1, size = uploadedCopy.size, paddedSize = uploadedCopy.paddedSize, sourceUri = "b.nyxb", blobKey = uploadedCopy.key)),
        )

        // When
        val newId = manager().resendAsNew(MESSAGE_ID)

        // Then
        assertNotNull(newId)
        assertEquals(listOf("a.nyxb", "b.nyxb"), database.attachmentDao().getAttachmentsForMessage(newId!!).map { it.sourceUri })
    }

    @Test
    fun `should make one new message for a message past its window however often it is resent`() = runTest {
        // Given
        failedUploaded(uploadedAt = NOW - 30 * DAY)
        val manager = manager()

        // When - a resend, then a second tap on the same message
        val first = manager.resendAsNew(MESSAGE_ID)
        val second = manager.resendAsNew(MESSAGE_ID)

        // Then - one new message, one preparation and upload asked for
        assertNotNull(first)
        assertNull(second)
        assertEquals(listOf(first), database.messageDao().getMessagesForConversation(TEST_CONVERSATION_ID).first().map { it.id })
        assertEquals(1, scheduler.scheduled.size)
    }

    @Test
    fun `should create nothing past the window when an item has nothing left to be prepared from`() = runTest {
        // Given - this device's copy is gone
        failedUploaded(uploadedAt = NOW - 30 * DAY)
        File(File(noBackupDir, "attachments"), "a.nyxb").delete()
        val manager = manager()

        // When
        val newId = manager.resendAsNew(MESSAGE_ID)

        // Then - the old message stays FAILED, shown as expired before sending, with the reason; nothing scheduled
        assertNull(newId)
        assertEquals(listOf(MESSAGE_ID), database.messageDao().getMessagesForConversation(TEST_CONVERSATION_ID).first().map { it.id })
        assertEquals(MessageStatus.FAILED.name, database.messageDao().getMessageById(MESSAGE_ID)!!.status)
        assertEquals(TransferState.EXPIRED_BEFORE_SENDING.name, state("uploaded"))
        assertEquals(TransferFailure(SendFailure.SOURCE_GONE, null), failures.of(MESSAGE_ID))
        assertEquals(emptyList<Scheduled>(), scheduler.scheduled)
    }

    @Test
    fun `should leave a new message's transfer for the next foreground start while the app is in the background`() = runTest {
        // Given
        failedUploaded(uploadedAt = NOW - 30 * DAY)
        visible = false
        val manager = manager()
        runCurrent()

        // When
        assertNotNull(manager.resendAsNew(MESSAGE_ID))

        // Then - no job outside visibility
        assertEquals(emptyList<Scheduled>(), scheduler.scheduled)

        // When - the app comes back
        visible = true
        triggers.emit(Unit)

        // Then
        scheduler.firstScheduled.await()
        assertEquals(listOf(true to true), scheduler.scheduled.map { it.prepare to it.upload })
    }

    @Test
    fun `should not send a message within its window as a new one`() = runTest {
        // Given
        failedUploaded(uploadedAt = NOW - DAY)

        // When / Then - a resend under the same id takes it
        assertNull(manager().resendAsNew(MESSAGE_ID))
        assertEquals(listOf(MESSAGE_ID), database.messageDao().getMessagesForConversation(TEST_CONVERSATION_ID).first().map { it.id })
        assertEquals(TransferState.UPLOADED.name, state("uploaded"))
    }

    @Test
    fun `should leave a replay's job for the next foreground start while the app is in the background`() = runTest {
        // Given - a claimed message with an item still to upload, the app in the background
        message()
        encrypted()
        visible = false
        val manager = manager()
        runCurrent()

        // When
        val step = manager.resend(MESSAGE_ID)

        // Then - no replay starts a job in the background
        assertEquals(ResendStep.TRANSFER, step)
        assertEquals(TransferState.ENCRYPTED.name, state("item-1"))
        assertEquals(emptyList<Scheduled>(), scheduler.scheduled)

        // When - the app comes back
        visible = true
        triggers.emit(Unit)

        // Then - the reschedule reads the queue on Room's own thread first
        scheduler.firstScheduled.await()
        assertEquals(1, scheduler.scheduled.size)
    }

    @Test
    fun `should hand over what a chat kept back as soon as the level is lowered from Maximum`() = runTest {
        // Given - work the main lane was never asked for, on a device at Maximum
        level.value = PrivacyLevel.MAXIMUM
        uploadableWork()
        manager()
        runCurrent()

        // When
        level.value = PrivacyLevel.STANDARD
        runCurrent()

        // Then
        scheduler.firstScheduled.await()
        assertEquals(1, scheduler.scheduled.size)
        verify(autoDownloads).recheck()
    }

    @Test
    fun `should look at the main lane on each trigger on a linked device at Maximum with nothing armed`() = runTest {
        // Given - a chat that was kept back is the main lane's now, and nothing waits by the manager's own account
        level.value = PrivacyLevel.MAXIMUM
        linked = true
        uploadableWork()
        manager()
        runCurrent()

        // When - the app comes back
        triggers.emit(Unit)

        // Then
        scheduler.firstScheduled.await()
        assertEquals(1, scheduler.scheduled.size)
    }

    // the watchdog on the waiting flag

    /** A message with an `ENCRYPTED` item, which a pass would upload. */
    private suspend fun uploadableWork() {
        message()
        encrypted()
    }

    /**
     * Lets the reads of a pass over the queue, which run on Room's own thread, come to an end, so
     * that a job that was wrongly asked for would show in [scheduler] by now.
     */
    private fun TestScope.settle() {
        repeat(40) {
            Thread.sleep(50)
            runCurrent()
        }
    }

    /**
     * Moves virtual time to [delayMs] after now and checks that the [count]th job was asked for
     * exactly then: not before, and not later (the wait does not suspend, so the test runner cannot
     * move virtual time on by itself to a later timeout).
     */
    private fun TestScope.firesAfter(delayMs: Long, count: Int) {
        advanceTimeBy(delayMs - 1)
        runCurrent()
        settle()
        assertEquals("asked for before $delayMs ms", count - 1, scheduler.scheduled.size)
        advanceTimeBy(1)
        runCurrent()
        settle()
        assertEquals("not asked for at $delayMs ms", count, scheduler.scheduled.size)
    }

    @Test
    fun `should reschedule 5 seconds after a job ended waiting, with no connection edge and no foreground start`() = runTest {
        // Given - a job that ended waiting for a socket, on a socket that is up, in the foreground
        uploadableWork()
        val manager = manager()
        runCurrent()

        // When
        manager.rescheduleLater()

        // Then - nothing before 5 s, the upload then
        firesAfter(5_000, count = 1)
        assertEquals(listOf(Scheduled(prepare = false, upload = true, bytes = NyxBlob.ciphertextSize(PADDED))), scheduler.scheduled)
    }

    @Test
    fun `should reschedule when the connection edge came before the job armed the flag`() = runTest {
        // Given - the lost wake-up: the socket authenticates between the failed check and the arming
        uploadableWork()
        val manager = manager()
        runCurrent()
        triggers.emit(Unit)
        settle()
        assertEquals(emptyList<Scheduled>(), scheduler.scheduled)

        // When - the job arms the flag after the edge
        manager.rescheduleLater()

        // Then - no later edge comes; the watchdog does it
        firesAfter(5_000, count = 1)
    }

    @Test
    fun `should reschedule once a refused job, not a connection, was the reason for waiting`() = runTest {
        // Given - the platform refuses the job at the send, and takes it a moment later, with no event in between
        uploadableWork()
        scheduler.result = ScheduleResult.NOT_ALLOWED
        val manager = manager()
        runCurrent()
        manager.enqueueSend(MESSAGE_ID)
        scheduler.result = ScheduleResult.SCHEDULED

        // When / Then
        firesAfter(5_000, count = 2)
    }

    @Test
    fun `should not run for good once it rescheduled, until a job arms the flag again`() = runTest {
        // Given
        uploadableWork()
        val manager = manager()
        runCurrent()
        manager.rescheduleLater()
        firesAfter(5_000, count = 1)

        // When - ten minutes pass and no job ends waiting
        advanceTimeBy(600_000)
        runCurrent()
        settle()

        // Then - the watchdog does not spin
        assertEquals(1, scheduler.scheduled.size)
    }

    @Test
    fun `should wait 5, 10, 20, 40 and then 60 seconds as the flag is armed again and again`() = runTest {
        // Given - every pass ends waiting again
        uploadableWork()
        val manager = manager()
        runCurrent()

        // When / Then
        listOf(5_000L, 10_000L, 20_000L, 40_000L, 60_000L, 60_000L).forEachIndexed { index, delayMs ->
            manager.rescheduleLater()
            firesAfter(delayMs, count = index + 1)
        }
    }

    @Test
    fun `should start at 5 seconds again after a send, a cancel, a PIN or a connection edge`() = runTest {
        // Given - a watchdog that has backed off to 20 s
        uploadableWork()
        val manager = manager()
        runCurrent()
        manager.rescheduleLater()
        firesAfter(5_000, count = 1)
        manager.rescheduleLater()
        firesAfter(10_000, count = 2)

        // When / Then - a send
        manager.enqueueSend(MESSAGE_ID)
        settle()
        assertEquals(3, scheduler.scheduled.size)
        manager.rescheduleLater()
        firesAfter(5_000, count = 4)

        // a PIN
        manager.rescheduleLater()
        firesAfter(10_000, count = 5)
        manager.rescheduleAfterPin()
        settle()
        assertEquals(6, scheduler.scheduled.size)
        manager.rescheduleLater()
        firesAfter(5_000, count = 7)

        // a connection edge, with the flag armed
        manager.rescheduleLater()
        firesAfter(10_000, count = 8)
        manager.rescheduleLater()
        triggers.emit(Unit)
        settle()
        assertEquals(9, scheduler.scheduled.size)
        manager.rescheduleLater()
        firesAfter(5_000, count = 10)

        // a cancel of another message
        manager.rescheduleLater()
        firesAfter(10_000, count = 11)
        message(id = "message-2")
        assertTrue(manager.cancel("message-2"))
        settle()
        assertEquals(12, scheduler.scheduled.size)
        manager.rescheduleLater()
        firesAfter(5_000, count = 13)
    }

    @Test
    fun `should leave a job the platform runs again to its back-off, and still reschedule it at the next connection edge`() = runTest {
        // Given - a job that ended asking the platform for a retry
        uploadableWork()
        val manager = manager()
        runCurrent()

        // When - far more than the watchdog's longest delay passes
        manager.rescheduleOnNextEvent()
        advanceTimeBy(300_000)
        runCurrent()
        settle()

        // Then - the watchdog did not replace the platform's back-off
        assertEquals(emptyList<Scheduled>(), scheduler.scheduled)

        // When - a connection edge
        triggers.emit(Unit)
        scheduler.firstScheduled.await()

        // Then
        assertEquals(1, scheduler.scheduled.size)
    }

    @Test
    fun `should do nothing in the background, and leave the foreground start to reschedule`() = runTest {
        // Given
        uploadableWork()
        visible = false
        val manager = manager()
        runCurrent()

        // When
        manager.rescheduleLater()
        advanceTimeBy(300_000)
        runCurrent()
        settle()

        // Then - no job outside visibility, and the flag still armed for the foreground start
        assertEquals(emptyList<Scheduled>(), scheduler.scheduled)
        visible = true
        triggers.emit(Unit)
        scheduler.firstScheduled.await()
        assertEquals(1, scheduler.scheduled.size)
    }

    @Test
    fun `should do nothing while the socket is down, and leave the connection edge to reschedule`() = runTest {
        // Given
        uploadableWork()
        connected = false
        val manager = manager()
        runCurrent()

        // When
        manager.rescheduleLater()
        advanceTimeBy(300_000)
        runCurrent()
        settle()

        // Then
        assertEquals(emptyList<Scheduled>(), scheduler.scheduled)
        connected = true
        triggers.emit(Unit)
        scheduler.firstScheduled.await()
        assertEquals(1, scheduler.scheduled.size)
    }

    @Test
    fun `should do nothing while the session is not usable, and leave the PIN to reschedule`() = runTest {
        // Given
        uploadableWork()
        usable = false
        val manager = manager()
        runCurrent()

        // When
        manager.rescheduleLater()
        advanceTimeBy(300_000)
        runCurrent()
        settle()

        // Then
        assertEquals(emptyList<Scheduled>(), scheduler.scheduled)
        usable = true
        manager.rescheduleAfterPin()
        assertEquals(1, scheduler.scheduled.size)
    }

    @Test
    fun `should drop the wait at the app lock and at a logout`() = runTest {
        // Given
        uploadableWork()
        val manager = manager()
        runCurrent()
        manager.rescheduleLater()
        advanceTimeBy(2_000)
        runCurrent()

        // When - the lock, then the PIN
        manager.stopForLock()
        advanceTimeBy(300_000)
        runCurrent()
        settle()

        // Then - the watchdog was cleared with the flag
        assertEquals(emptyList<Scheduled>(), scheduler.scheduled)

        // When - armed again, then a logout
        manager.rescheduleLater()
        advanceTimeBy(2_000)
        runCurrent()
        manager.stopAtLogout()
        advanceTimeBy(300_000)
        runCurrent()
        settle()

        // Then
        assertEquals(emptyList<Scheduled>(), scheduler.scheduled)
    }

    // the stale sweep

    /** A received message with one item mid-download, its `.part` on disk. */
    private suspend fun downloadingItem(): File {
        database.messageDao().insertMessage(testReceivedMessage("received-1"))
        database.attachmentDao().insertAttachments(listOf(testReceivedItem("downloading", "received-1", TransferState.DOWNLOADING, sealed, localFile = "d.nyxb", blobId = "dOWNLOADINGdOWNLOADING")))
        return ciphertextFile(File(noBackupDir, "attachments"), "d.nyxb.part", 100)
    }

    @Test
    fun `should empty export at the lock before its first suspension`() = runTest {
        // Given - a copy handed to another app, a timer still running for it, and a tmp/ leftover
        val exports = exports()
        val copy = exported()
        exports.track(copy, Uri.parse("content://com.nyx.nyxchat.export/export/${copy.name}"))
        val leftover = ciphertextFile(File(noBackupDir, "tmp"), "recording.mp4", 100)
        val cleanup = lockCleanup(manager(), exports = exports)

        // When - the lock starts its cleanup undispatched, as AuthenticationStateManager does
        val running = launch(start = CoroutineStart.UNDISPATCHED) { cleanup.onLocked() }

        // Then - export/ is empty before the cleanup suspends, tmp/ is emptied after
        assertFalse(copy.exists())
        assertTrue(leftover.exists())
        running.join()
        assertFalse(leftover.exists())
    }

    @Test
    fun `should empty export after a PIN, and leave it until the session is usable`() = runTest {
        // Given - a copy left by a process that died before its timer
        val copy = exported()
        usable = false

        // When - a PIN that finds no usable session
        manager().rescheduleAfterPin()

        // Then
        assertTrue(copy.exists())

        // When
        usable = true
        manager().rescheduleAfterPin()

        // Then
        assertFalse(copy.exists())
        assertEquals(emptyList<String>(), File(cacheDir, "export").list().orEmpty().toList())
    }

    @Test
    fun `should empty export at a logout`() = runTest {
        val copy = exported()

        manager().stopAtLogout()

        assertFalse(copy.exists())
    }

    @Test
    fun `should touch no file and no row after a PIN until the session is usable`() = runTest {
        // Given - an orphan, a tmp/ leftover and a message past its window
        val orphan = ciphertextFile(File(noBackupDir, "attachments"), "orphan.nyxb", 100)
        val leftover = ciphertextFile(File(noBackupDir, "tmp"), "recording.mp4", 100)
        failedUploaded(uploadedAt = NOW - 30 * DAY)
        usable = false

        // When
        manager().rescheduleAfterPin()

        // Then
        assertTrue(orphan.exists())
        assertTrue(leftover.exists())
        assertEquals(0, referenceReads)
        assertEquals(TransferState.UPLOADED.name, state("uploaded"))
        assertEquals(emptyList<Scheduled>(), scheduler.scheduled)
    }

    @Test
    fun `should sweep the files no row references, and mark what is past its window, after the PIN, leaving tmp alone`() = runTest {
        // Given - a referenced file, a download's part, an orphan, a voice note being recorded into
        // tmp/ (the PIN's sweep waits for Navia), and a message past its window
        failedUploaded(uploadedAt = NOW - 30 * DAY)
        val referenced = ciphertextFile(File(noBackupDir, "attachments"), "a.nyxb", 100)
        val part = downloadingItem()
        val orphan = ciphertextFile(File(noBackupDir, "attachments"), "orphan.nyxb", 100)
        val recording = ciphertextFile(File(noBackupDir, "tmp"), "recording.m4a", 100)

        // When
        manager().rescheduleAfterPin()

        // Then - the referenced file, the part and the recording kept; the orphan gone
        assertTrue(referenced.exists())
        assertTrue(part.exists())
        assertFalse(orphan.exists())
        assertTrue(recording.exists())
        // ...the expired message marked, the download left to the receive path
        assertEquals(TransferState.EXPIRED_BEFORE_SENDING.name, state("uploaded"))
        assertEquals(MessageStatus.FAILED.name, database.messageDao().getMessageById(MESSAGE_ID)!!.status)
        assertEquals(TransferState.DOWNLOADING.name, state("downloading"))
    }

    @Test
    fun `should mark only FAILED messages past their window, leaving fresh, sending and received ones`() = runTest {
        // Given
        failedUploaded(uploadedAt = NOW - 29 * DAY, id = "expired", itemId = "expired-item")
        failedUploaded(uploadedAt = NOW - 29 * DAY + 1, id = "fresh", itemId = "fresh-item", localFile = "f.nyxb")
        database.messageDao().insertMessage(testMessage("sending", MessageStatus.SENDING))
        database.attachmentDao().insertAttachments(listOf(testItem("sending-item", "sending", TransferState.UPLOADED, blobId = TEST_BLOB_ID, uploadedAt = NOW - 40 * DAY)))
        downloadingItem()

        // When
        manager().rescheduleAfterPin()

        // Then
        assertEquals(TransferState.EXPIRED_BEFORE_SENDING.name, state("expired-item"))
        assertEquals(TransferState.UPLOADED.name, state("fresh-item"))
        assertEquals(TransferState.UPLOADED.name, state("sending-item"))
        assertEquals(TransferState.DOWNLOADING.name, state("downloading"))
    }

    @Test
    fun `should read no row at the lock, and sweep and mark again at the next PIN`() = runTest {
        // Given - a PIN's sweep, then a file no row names (as a crash leaves), a tmp/ leftover, and
        // a message whose window ran out since
        failedUploaded(uploadedAt = NOW - DAY)
        val referenced = File(File(noBackupDir, "attachments"), "a.nyxb")
        val manager = manager()
        manager.rescheduleAfterPin()
        val draft = ciphertextFile(File(noBackupDir, "attachments"), "draft.nyxb", 100)
        val leftover = ciphertextFile(File(noBackupDir, "tmp"), "recording.mp4", 100)
        now = NOW + 28 * DAY
        referenceReads = 0

        // When - the lock, with the session no longer usable
        usable = false
        lockCleanup(manager).onLocked()

        // Then - tmp/ only: no row read, no attachment file deleted, nothing marked
        assertFalse(leftover.exists())
        assertEquals(0, referenceReads)
        assertTrue(draft.exists())
        assertEquals(TransferState.UPLOADED.name, state("uploaded"))

        // When - the next PIN
        usable = true
        manager.rescheduleAfterPin()

        // Then - it sweeps again, though this process swept before, and marks
        assertFalse(draft.exists())
        assertTrue(referenced.exists())
        assertEquals(TransferState.EXPIRED_BEFORE_SENDING.name, state("uploaded"))
    }

    @Test
    fun `should drop a voice draft's key and delete its file at the lock, so it cannot be sent`() = runTest {
        // Given - a PIN's sweep, then a voice note encrypted into a draft the composer still holds
        val files = files()
        val manager = manager(files = files)
        manager.rescheduleAfterPin()
        val keys = mutableListOf<ByteArray>()
        val drafts = drafts(files) { BlobCipher().newKey().also { keys += it } }
        val draft = voiceDraft(files, drafts)
        val draftFile = File(File(noBackupDir, "attachments"), draft.localFile)
        assertTrue(draftFile.isFile)

        // When - the lock
        usable = false
        lockCleanup(manager, drafts = drafts).onLocked()

        // Then - the key zeroed and the file gone at once, before any PIN; nothing is left to send
        assertTrue(keys.single().all { it.toInt() == 0 })
        assertFalse(draftFile.exists())
        assertNull(draft.take())
    }

    @Test
    fun `should end a voice note being recorded at the lock, and delete it`() = runTest {
        // Given - the microphone records into tmp/ as the lock comes
        val files = files()
        val source = object : VoiceAudioSource {
            private val stopped = CountDownLatch(1)
            override val sampleRate = 16_000

            @Volatile
            var released = false

            override fun start() = Unit

            override fun read(buffer: ShortArray, count: Int): Int {
                stopped.await(10, TimeUnit.SECONDS)
                return 0
            }

            override fun stop() = stopped.countDown()

            override fun release() {
                released = true
                stopped.countDown()
            }
        }
        val encoder = object : VoiceEncoder {
            override fun start(sampleRate: Int) = Unit

            override fun encode(samples: ShortArray, count: Int, presentationTimeUs: Long, sink: EncodedAudioSink) = Unit

            override fun finish(presentationTimeUs: Long, sink: EncodedAudioSink) = Unit

            override fun release() = Unit
        }
        val recorder = VoiceRecorder({ source }, { encoder }, files::newTmpFile, ::VoiceMp4Writer, Dispatchers.IO)
        assertEquals(RecordingStart.STARTED, recorder.start())
        assertEquals(1, File(noBackupDir, "tmp").list()!!.size)

        // When
        lockCleanup(manager(files = files), recorder = recorder).onLocked()

        // Then - the microphone is released and no plaintext is left
        assertTrue(source.released)
        assertEquals(emptyList<String>(), File(noBackupDir, "tmp").list().orEmpty().toList())
    }

    @Test
    fun `should keep a voice draft made before the PIN's first sweep, so it can still be sent`() = runTest {
        // Given - a cold start: a note recorded and encrypted while Navia is still opening
        val files = files()
        val manager = manager(files = files)
        val draft = voiceDraft(files, drafts(files))
        val draftFile = File(File(noBackupDir, "attachments"), draft.localFile)

        // When - Navia is open, and the PIN's sweep runs
        manager.rescheduleAfterPin()

        // Then
        assertTrue(draftFile.isFile)
        assertNotNull(draft.take())
    }

    @Test
    fun `should leave the attachment files and rows alone at a lock with no usable session before it`() = runTest {
        // Given - no PIN reached the transfer layer in this process
        val orphan = ciphertextFile(File(noBackupDir, "attachments"), "orphan.nyxb", 100)
        val leftover = ciphertextFile(File(noBackupDir, "tmp"), "recording.mp4", 100)

        // When
        lockCleanup(manager()).onLocked()

        // Then - tmp/ only, which reads no row
        assertFalse(leftover.exists())
        assertTrue(orphan.exists())
        assertEquals(0, referenceReads)
    }

    // cancel

    @Test
    fun `should delete the uploaded blobs first, then the rows and the files`() = runTest {
        // Given - one item uploaded, one still to upload
        message()
        val uploaded = ciphertextFile(File(noBackupDir, "attachments"), "a.nyxb", 100)
        val pending = ciphertextFile(File(noBackupDir, "attachments"), "b.nyxb", 100)
        database.attachmentDao().insertAttachments(
            listOf(
                testItem("uploaded", MESSAGE_ID, TransferState.UPLOADED, index = 0, localFile = "a.nyxb", blobId = TEST_BLOB_ID, uploadedAt = NOW),
                testItem("encrypted", MESSAGE_ID, TransferState.ENCRYPTED, index = 1, localFile = "b.nyxb"),
            ),
        )
        val rowsAtDelete = mutableListOf<Boolean>()
        grants.onDelete = { rowsAtDelete += database.messageDao().getMessageById(MESSAGE_ID) != null }

        // When
        val cancelled = manager().cancel(MESSAGE_ID)

        // Then
        assertTrue(cancelled)
        assertEquals(listOf(TEST_BLOB_ID), grants.deleted)
        assertEquals("the rows were still there while the blob was deleted", listOf(true), rowsAtDelete)
        assertNull(database.messageDao().getMessageById(MESSAGE_ID))
        assertEquals(emptyList<Any>(), database.attachmentDao().getAttachmentsForMessage(MESSAGE_ID))
        assertFalse(uploaded.exists())
        assertFalse(pending.exists())
    }

    @Test
    fun `should not ask for a blob the chat's former account uploaded when a message is cancelled`() = runTest {
        message()
        ciphertextFile(File(noBackupDir, "attachments"), "a.nyxb", 100)
        database.attachmentDao().insertAttachments(
            listOf(testItem("uploaded", MESSAGE_ID, TransferState.UPLOADED, localFile = "a.nyxb", blobId = TEST_BLOB_ID, uploadedAt = NOW).copy(peerDeleteState = "DONE")),
        )

        assertTrue(manager().cancel(MESSAGE_ID))

        assertEquals(emptyList<String>(), grants.deleted)
    }

    private suspend fun whistleMessageWithUploadedBlob() {
        database.conversationDao().insertConversation(testConversation(id = "whistle-1", type = ConversationType.WHISTLE))
        database.messageDao().insertMessage(testMessage(MESSAGE_ID, conversationId = "whistle-1"))
        ciphertextFile(File(noBackupDir, "attachments"), "w.nyxb", 100)
        database.attachmentDao().insertAttachments(
            listOf(testItem("whistle-item", MESSAGE_ID, TransferState.UPLOADED, localFile = "w.nyxb", blobId = TEST_BLOB_ID, uploadedAt = NOW).copy(conversationId = "whistle-1")),
        )
    }

    @Test
    fun `should delete a cancelled whistle message's blob on the whistle lane's grants and never on the main account's`() = runTest {
        // Given - an uploaded blob of a whistle thread, a main account whose grants would take the delete, and a whistle lane of its own
        whistleMessageWithUploadedBlob()
        val whistleGrants = FakeBlobGrants()
        val asked = mutableListOf<String>()
        val lanes = object : WhistleBlobLanes {
            override suspend fun laneOf(conversationId: String): BlobLane? {
                asked += conversationId
                return BlobLane(whistleGrants, FakeBlobUploads(), FakeBlobDownloads())
            }
        }

        // When
        val cancelled = manager(whistleLanes = lanes).cancel(MESSAGE_ID)

        // Then - the whistle account's link carried the delete, the main socket's grants saw nothing, and the lane's driver stopped the message
        assertTrue(cancelled)
        assertEquals(listOf("whistle-1"), asked)
        assertEquals(listOf(TEST_BLOB_ID), whistleGrants.deleted)
        assertEquals(emptyList<String>(), grants.deleted)
        assertEquals(listOf<String?>(MESSAGE_ID), whistleDriver.cancelled)
        assertNull(database.messageDao().getMessageById(MESSAGE_ID))
    }

    @Test
    fun `should delete nothing of a cancelled whistle message that has no lane, and still remove its rows`() = runTest {
        // Given - the thread has no lane (its account cannot be named)
        whistleMessageWithUploadedBlob()

        // When
        val cancelled = manager().cancel(MESSAGE_ID)

        // Then - the blob is left to expire, not asked of the main account
        assertTrue(cancelled)
        assertEquals(emptyList<String>(), grants.deleted)
        assertNull(database.messageDao().getMessageById(MESSAGE_ID))
        assertEquals(emptyList<Any>(), database.attachmentDao().getAttachmentsForMessage(MESSAGE_ID))
    }

    @Test
    fun `should delete this device's copy with a cancelled message still to encrypt again from it`() = runTest {
        // Given - a message sent again past its window, its item not encrypted again yet
        message()
        val copy = ciphertextFile(File(noBackupDir, "attachments"), "a.nyxb", 100)
        database.attachmentDao().insertAttachments(listOf(testItem("item-1", MESSAGE_ID, TransferState.PREPARING, size = 30_000, paddedSize = PADDED, sourceUri = "a.nyxb", blobKey = ByteArray(32))))

        // When
        assertTrue(manager().cancel(MESSAGE_ID))

        // Then
        assertNull(database.messageDao().getMessageById(MESSAGE_ID))
        assertFalse(copy.exists())
    }

    @Test
    fun `should let go of the picked sources of the items not yet encrypted once the rows are gone`() = runTest {
        // Given - a camera recording and a picked photo still preparing, and an item encrypted
        message()
        database.attachmentDao().insertAttachments(
            listOf(
                testItem("recording", MESSAGE_ID, TransferState.PREPARING, index = 0, sourceUri = "file:///no_backup/tmp/3f1c2a.mp4"),
                testItem("photo", MESSAGE_ID, TransferState.PREPARING, index = 1, sourceUri = "content://x/1"),
                testItem("encrypted", MESSAGE_ID, TransferState.ENCRYPTED, index = 2, localFile = "b.nyxb", blobKey = ByteArray(32), digest = ByteArray(32)),
            ),
        )

        // When
        assertTrue(manager().cancel(MESSAGE_ID))

        // Then
        assertEquals(listOf("file:///no_backup/tmp/3f1c2a.mp4", "content://x/1"), sources.released)
    }

    @Test
    fun `should delete the raw camera recording of a cancelled message still preparing it`() = runTest {
        // Given - a recording the camera made, its item still preparing
        val files = files()
        val videos = CameraVideos(files, StandardTestDispatcher(testScheduler))
        val cameraSources = CapturedFrameSources(ContentResolverAttachmentSources(RuntimeEnvironment.getApplication()), CapturedFrames(StandardTestDispatcher(testScheduler), FixedMediaQuality()), videos)
        val recording = requireNotNull(videos.newRecording())
        File(recording.filePath).writeBytes(ByteArray(1_000) { 1 })
        message()
        database.attachmentDao().insertAttachments(listOf(testItem("recording", MESSAGE_ID, TransferState.PREPARING, sourceUri = recording.sourceUri)))

        // When
        assertTrue(manager(files = files, sources = cameraSources).cancel(MESSAGE_ID))

        // Then
        assertFalse(videos.isKept(recording.sourceUri))
        assertFalse(File(recording.filePath).exists())
    }

    @Test
    fun `should cancel nothing once the descriptor has left`() = runTest {
        // Given
        message(MessageStatus.SENT)
        database.attachmentDao().insertAttachments(listOf(testItem("uploaded", MESSAGE_ID, TransferState.UPLOADED, blobId = TEST_BLOB_ID, uploadedAt = NOW)))

        // When
        val cancelled = manager().cancel(MESSAGE_ID)

        // Then
        assertFalse(cancelled)
        assertEquals(emptyList<String>(), grants.deleted)
        assertNotNull(database.messageDao().getMessageById(MESSAGE_ID))
    }

    // failures told

    @Test
    fun `should tell the failures that have a line as they are recorded, and drop them when cleared`() = runTest {
        // Given - a chat listening
        val manager = manager()
        val told = mutableListOf<Map<String, AttachmentSendFailure>>()
        val listening = backgroundScope.launch { manager.sendFailures.collect { told += it } }
        runCurrent()
        assertEquals(emptyMap<String, AttachmentSendFailure>(), told.last())

        // When - a daily limit, and a refusal the attachments protocol gives no line for
        failures.record(MESSAGE_ID, TransferFailure(SendFailure.DAILY_LIMIT, 86_400))
        failures.record("refused", TransferFailure(SendFailure.REFUSED, null))
        runCurrent()

        // Then - the limit by its line; the refusal stays "Not sent"
        assertEquals(mapOf(MESSAGE_ID to AttachmentSendFailure.DAILY_LIMIT), told.last())

        // When - the message is sent again, or cancelled
        failures.clear(MESSAGE_ID)
        runCurrent()

        // Then
        assertEquals(emptyMap<String, AttachmentSendFailure>(), told.last())
        listening.cancel()
    }

    @Test
    fun `should tell every reason by its line, and leave out the ones without one`() = runTest {
        val manager = manager()
        val told = mutableListOf<Map<String, AttachmentSendFailure>>()
        val listening = backgroundScope.launch { manager.sendFailures.collect { told += it } }
        SendFailure.entries.forEach { reason -> failures.record("message-$reason", TransferFailure(reason, null)) }
        runCurrent()

        assertEquals(
            mapOf(
                "message-SOURCE_GONE" to AttachmentSendFailure.SOURCE_GONE,
                "message-TOO_LARGE" to AttachmentSendFailure.TOO_LARGE,
                "message-TOO_LONG" to AttachmentSendFailure.TOO_LONG,
                "message-PREPARE_FAILED" to AttachmentSendFailure.PREPARE_FAILED,
                "message-ATTACHMENTS_UNAVAILABLE" to AttachmentSendFailure.SERVER_UNAVAILABLE,
                "message-DAILY_LIMIT" to AttachmentSendFailure.DAILY_LIMIT,
                "message-NOT_ACCEPTED" to AttachmentSendFailure.NOT_ACCEPTED,
            ),
            told.last(),
        )
        listening.cancel()
    }

    // downloads

    private val sealed = sealObject(ByteArray(40_000) { (it % 251).toByte() })

    /** A received message with one item in [state], from a contact. */
    private suspend fun receivedItem(state: TransferState, itemId: String = RECEIVED_ITEM, messageId: String = RECEIVED_ID): String {
        if (database.messageDao().getMessageById(messageId) == null) database.messageDao().insertMessage(testReceivedMessage(messageId))
        database.attachmentDao().insertAttachments(listOf(testReceivedItem(itemId, messageId, state, sealed, kind = "FILE", blobId = itemId.padEnd(22, 'B'))))
        return itemId
    }

    @Test
    fun `should only hand a stored descriptor to the automatic downloads, scheduling nothing and asking for nothing`() = runTest {
        // Given
        receivedItem(TransferState.REMOTE)

        // When
        manager().onDescriptorStored(RECEIVED_ID)
        runCurrent()

        // Then - enqueued; no job, no grant, no row touched
        verify(autoDownloads).enqueue(RECEIVED_ID)
        assertEquals(emptyList<Scheduled>(), scheduler.scheduled)
        assertEquals(emptyList<Long>(), scheduler.downloadsScheduled)
        assertEquals(0, grants.downloadRequests.size)
        assertEquals(TransferState.REMOTE.name, state(RECEIVED_ITEM))
    }

    @Test
    fun `should hand a tapped download to the scheduler's download direction`() = runTest {
        // Given - a file, which nothing downloads without a tap
        receivedItem(TransferState.REMOTE)

        // When
        val handed = manager().download(RECEIVED_ITEM)

        // Then - the item is downloading, and the job asked for with what it moves
        assertTrue(handed)
        assertEquals(TransferState.DOWNLOADING.name, state(RECEIVED_ITEM))
        assertEquals(listOf(sealed.ciphertextSize), scheduler.downloadsScheduled)
        assertEquals(emptyList<Scheduled>(), scheduler.scheduled)
        assertTrue(RECEIVED_ITEM in tapped)
    }

    @Test
    fun `should hand a tap on an item of a whistle thread to the whistle lane, with no platform job and no grant on the main lane`() = runTest {
        // Given - an organisation's image in a whistle thread, which only a tap would fetch
        database.conversationDao().insertConversation(testConversation(id = "whistle-1", type = ConversationType.WHISTLE))
        database.messageDao().insertMessage(testReceivedMessage(RECEIVED_ID, conversationId = "whistle-1"))
        database.attachmentDao().insertAttachments(listOf(testReceivedItem(RECEIVED_ITEM, RECEIVED_ID, TransferState.REMOTE, sealed, kind = "IMAGE", blobId = "AAAAAAAAAAAAAAAAAAAAAA").copy(conversationId = "whistle-1")))

        // When
        val handed = manager().download(RECEIVED_ITEM)

        // Then - the item is the whistle lane's: its chat is kicked, and the platform and the main grants are not asked
        assertTrue(handed)
        assertEquals(TransferState.DOWNLOADING.name, state(RECEIVED_ITEM))
        assertTrue(RECEIVED_ITEM in tapped)
        assertEquals(listOf("whistle-1" to true), whistleDriver.kicked)
        assertEquals(emptyList<Long>(), scheduler.downloadsScheduled)
        assertEquals(0, grants.downloadRequests.size)
    }

    @Test
    fun `should schedule no platform job for a whistle thread's message, and kick the whistle lane`() = runTest {
        // Given - a message of a whistle thread whose item is still to prepare
        database.conversationDao().insertConversation(testConversation(id = "whistle-1", type = ConversationType.WHISTLE))
        database.messageDao().insertMessage(testMessage(MESSAGE_ID, conversationId = "whistle-1"))
        database.attachmentDao().insertAttachments(listOf(testItem("item-1", MESSAGE_ID, TransferState.PREPARING, size = 10_000, sourceUri = "content://x/1").copy(conversationId = "whistle-1")))

        // When
        manager().enqueueSend(MESSAGE_ID)

        // Then - no job, no local job, no notification: the foreground-only lane has it
        assertEquals(emptyList<Scheduled>(), scheduler.scheduled)
        assertEquals(0, scheduler.localScheduled)
        assertEquals(listOf("whistle-1" to true), whistleDriver.kicked)
    }

    @Test
    fun `should hand a message released from a turn of an act on several chats to the whistle lane's turns`() = runTest {
        database.conversationDao().insertConversation(testConversation(id = "whistle-1", type = ConversationType.WHISTLE))
        database.messageDao().insertMessage(testMessage(MESSAGE_ID, conversationId = "whistle-1"))
        database.attachmentDao().insertAttachments(listOf(testItem("item-1", MESSAGE_ID, TransferState.PREPARING, size = 10_000, sourceUri = "content://x/1").copy(conversationId = "whistle-1")))
        val manager = manager()
        manager.holdSend(MESSAGE_ID)

        manager.enqueueSend(MESSAGE_ID)

        assertEquals(listOf("whistle-1"), whistleDriver.inTurn)
        assertEquals(emptyList<Pair<String, Boolean>>(), whistleDriver.kicked)
    }

    @Test
    fun `should not count a send nobody made by hand as one`() = runTest {
        database.conversationDao().insertConversation(testConversation(id = "whistle-1", type = ConversationType.WHISTLE))
        database.messageDao().insertMessage(testMessage(MESSAGE_ID, conversationId = "whistle-1"))
        database.attachmentDao().insertAttachments(listOf(testItem("item-1", MESSAGE_ID, TransferState.PREPARING, size = 10_000, sourceUri = "content://x/1").copy(conversationId = "whistle-1")))
        val manager = manager()

        // A scheduled message that came due, or what a reconnect sends again
        withContext(SentByItself()) { manager.enqueueSend(MESSAGE_ID) }

        assertEquals(listOf("whistle-1" to false), whistleDriver.kicked)
    }

    @Test
    fun `should still schedule the main account's message on the platform and leave the whistle lane its own`() = runTest {
        // Given
        message()
        database.attachmentDao().insertAttachments(listOf(testItem("item-1", MESSAGE_ID, TransferState.PREPARING, size = 10_000, sourceUri = "content://x/1")))

        // When
        manager().enqueueSend(MESSAGE_ID)

        // Then
        assertEquals(1, scheduler.scheduled.size)
    }

    @Test
    fun `should wake nothing of the whistle lane for a connection of the main account`() = runTest {
        // Given - a whistle thread's message waiting
        database.conversationDao().insertConversation(testConversation(id = "whistle-1", type = ConversationType.WHISTLE))
        database.messageDao().insertMessage(testMessage(MESSAGE_ID, conversationId = "whistle-1"))
        database.attachmentDao().insertAttachments(listOf(testItem("item-1", MESSAGE_ID, TransferState.PREPARING, size = 10_000, sourceUri = "content://x/1").copy(conversationId = "whistle-1")))
        val manager = manager()
        runCurrent()
        manager.rescheduleLater()

        // When
        triggers.emit(Unit)
        settle()

        // Then
        assertEquals(emptyList<Pair<String, Boolean>>(), whistleDriver.kicked)
    }

    @Test
    fun `should not count a replay that runs for a link that came up as the person's resend`() = runTest {
        // Given - a mailbox chat's message still to upload
        database.conversationDao().insertConversation(testConversation(id = "whistle-1", type = ConversationType.WHISTLE))
        database.messageDao().insertMessage(testMessage(MESSAGE_ID, conversationId = "whistle-1"))
        database.attachmentDao().insertAttachments(listOf(testItem("item-1", MESSAGE_ID, TransferState.ENCRYPTED, size = 10_000).copy(conversationId = "whistle-1")))

        // When
        withContext(MailboxReach("did:peer:2.mailbox")) { manager().resend(MESSAGE_ID) }

        // Then
        assertEquals(listOf("whistle-1" to false), whistleDriver.kicked)
    }

    /** Whistle lanes that count how often the lock or a logout made them forget their accounts. */
    private class ClearingLanes : WhistleBlobLanes {
        var cleared = 0
        override suspend fun laneOf(conversationId: String): BlobLane? = null
        override fun clear() {
            cleared++
        }
    }

    @Test
    fun `should make the whistle blob lanes forget their accounts at the app lock and at a logout`() = runTest {
        // Given
        val lanes = ClearingLanes()
        val manager = manager(whistleLanes = lanes)

        // When - the lock
        manager.stopForLock()

        // Then
        assertEquals(1, lanes.cleared)

        // When - a logout, which stops the transfers as the lock does
        manager.stopAtLogout()

        // Then
        assertEquals(2, lanes.cleared)
    }

    @Test
    fun `should make the whistle blob lanes forget their accounts through the lock's own cleanup`() = runTest {
        // Given
        val lanes = ClearingLanes()
        val manager = manager(whistleLanes = lanes)

        // When
        lockCleanup(manager).onLocked()

        // Then
        assertEquals(1, lanes.cleared)
    }

    @Test
    fun `should stop the whistle lane with the app lock and run it again after the PIN`() = runTest {
        // When
        val manager = manager()
        manager.stopForLock()
        manager.rescheduleAfterPin()

        // Then
        assertEquals(1, whistleDriver.stopped)
        assertEquals(1, whistleDriver.resumed)
    }

    @Test
    fun `should download the tapped item in the job's pass, with the Downloading notification`() = runTest {
        // Given
        receivedItem(TransferState.REMOTE)
        grants.grantDownload(sealed.ciphertextSize)
        downloads.serve(sealed.bytes)
        val runner = runner()
        val manager = manager(runner)
        manager.download(RECEIVED_ITEM)
        val shown = mutableListOf<TransferPhase>()

        // When - the job the scheduler started
        val outcome = TransferJob(session = { usable }, runner = dagger.Lazy { runner }, manager = dagger.Lazy { manager }, store = dagger.Lazy { store }).run(setOf(TransferPhase.DOWNLOAD)) { shown += it }

        // Then
        assertEquals(TransferJobOutcome.DONE, outcome)
        assertEquals(listOf(TransferPhase.DOWNLOAD), shown)
        assertEquals(TransferState.AVAILABLE.name, state(RECEIVED_ITEM))
        assertTrue("a download job hands nothing to the upload", scheduler.scheduled.isEmpty())
    }

    @Test
    fun `should hand a tap to the download pass that runs rather than schedule another`() = runTest {
        // Given - a pass downloading a first tapped item, its GET held
        val first = receivedItem(TransferState.REMOTE)
        val second = receivedItem(TransferState.REMOTE, itemId = "second-item", messageId = "second")
        repeat(2) {
            grants.grantDownload(sealed.ciphertextSize)
            downloads.serve(sealed.bytes)
        }
        val held = CompletableDeferred<Unit>()
        val getStarted = CompletableDeferred<Unit>()
        downloads.onGet = {
            getStarted.complete(Unit)
            held.await()
        }
        val runner = runner()
        val manager = manager(runner)
        manager.download(first)
        scheduler.downloadsScheduled.clear()
        val pass = async { runner.run(setOf(TransferPhase.DOWNLOAD)) }
        getStarted.await()

        // When
        manager.download(second)
        held.complete(Unit)

        // Then - the running pass took it
        assertEquals(TransferPassResult.Done, pass.await())
        assertEquals(emptyList<Long>(), scheduler.downloadsScheduled)
        assertEquals(TransferState.AVAILABLE.name, state(first))
        assertEquals(TransferState.AVAILABLE.name, state(second))
    }

    @Test
    fun `should refuse a tap on an item that is settled or not a received one`() = runTest {
        // Given
        listOf(TransferState.AVAILABLE, TransferState.EXPIRED, TransferState.CORRUPT, TransferState.REFUSED).forEach { settled ->
            receivedItem(settled, itemId = "item-$settled", messageId = "message-$settled")
        }
        message()
        database.attachmentDao().insertAttachments(listOf(testItem("ours", MESSAGE_ID, TransferState.UPLOADED, blobId = TEST_BLOB_ID, uploadedAt = NOW)))
        val manager = manager()

        // When / Then
        listOf("item-AVAILABLE", "item-EXPIRED", "item-CORRUPT", "item-REFUSED", "ours", "missing").forEach { id ->
            assertFalse(id, manager.download(id))
        }
        assertEquals(emptyList<Long>(), scheduler.downloadsScheduled)
        assertEquals(TransferState.UPLOADED.name, state("ours"))
    }

    @Test
    fun `should stop a tapped download where it is, keep its part, and leave the item REMOTE for a later tap`() = runTest {
        // Given - a tapped download whose GET hangs after 20 000 bytes
        receivedItem(TransferState.REMOTE)
        grants.grantDownload(sealed.ciphertextSize)
        val getStarted = CompletableDeferred<Unit>()
        val hang = CompletableDeferred<Unit>()
        downloads.answers += { _, sink ->
            sink.write(sealed.bytes, 0, 20_000)
            getStarted.complete(Unit)
            hang.await()
            BlobGetResult.Received(20_000)
        }
        val runner = runner()
        val manager = manager(runner)
        manager.download(RECEIVED_ITEM)
        scheduler.downloadsScheduled.clear()
        val pass = async { runner.run(setOf(TransferPhase.DOWNLOAD)) }
        getStarted.await()

        // When
        val stopped = manager.stopDownload(RECEIVED_ITEM)

        // Then - the pass stopped, the row REMOTE with what landed kept, the tap forgotten, the
        // automatic downloads told, and no job asked for with nothing else tapped
        assertTrue(stopped)
        assertEquals(TransferPassResult.Stopped, pass.await())
        assertEquals(TransferState.REMOTE.name, state(RECEIVED_ITEM))
        assertFalse(RECEIVED_ITEM in tapped)
        verify(autoDownloads).leaveToTap(RECEIVED_ITEM)
        val localFile = database.attachmentDao().getAttachment(RECEIVED_ITEM)!!.localFile!!
        assertEquals(20_000L, File(noBackupDir, "attachments/$localFile.part").length())
        assertEquals(emptyList<Long>(), scheduler.downloadsScheduled)
    }

    @Test
    fun `should stop an automatic download through the automatic downloads, asking the platform for nothing`() = runTest {
        // Given - an item the automatic downloads started, which no tap owns
        receivedItem(TransferState.DOWNLOADING)
        val manager = manager()

        // When
        assertTrue(manager.stopDownload(RECEIVED_ITEM))

        // Then
        assertEquals(TransferState.REMOTE.name, state(RECEIVED_ITEM))
        verify(autoDownloads).leaveToTap(RECEIVED_ITEM)
        assertEquals(emptyList<Long>(), scheduler.downloadsScheduled)
    }

    @Test
    fun `should stop nothing for an item that is not downloading`() = runTest {
        // Given
        receivedItem(TransferState.REMOTE)
        receivedItem(TransferState.AVAILABLE, itemId = "here", messageId = "here-message")
        val manager = manager()

        // When / Then
        listOf(RECEIVED_ITEM, "here", "missing").forEach { id -> assertFalse(id, manager.stopDownload(id)) }
        assertEquals(TransferState.REMOTE.name, state(RECEIVED_ITEM))
        assertEquals(TransferState.AVAILABLE.name, state("here"))
        verify(autoDownloads, never()).leaveToTap(any())
    }

    @Test
    fun `should wait for the foreground when the platform refuses the download job`() = runTest {
        // Given - the platform refuses outside visibility
        receivedItem(TransferState.REMOTE)
        scheduler.result = ScheduleResult.NOT_ALLOWED
        val manager = manager()
        runCurrent()
        manager.download(RECEIVED_ITEM)
        scheduler.result = ScheduleResult.SCHEDULED

        // When - the next foregrounding
        triggers.emit(Unit)

        // Then - the reschedule reads the queue on Room's own thread first
        scheduler.downloadCount.first { it == 2 }
        assertEquals(listOf(sealed.ciphertextSize, sealed.ciphertextSize), scheduler.downloadsScheduled)
    }

    @Test
    fun `should stop the downloads at the lock and schedule the tapped ones again after the PIN`() = runTest {
        // Given - a tapped download
        receivedItem(TransferState.REMOTE)
        val manager = manager()
        manager.download(RECEIVED_ITEM)

        // When - the lock, then the PIN
        manager.stopForLock()
        manager.rescheduleAfterPin()

        // Then - its job cancelled with the rest and asked for again, and the automatic downloads
        // stopped and resumed with them
        assertEquals(1, scheduler.cancelled)
        assertEquals(listOf(sealed.ciphertextSize, sealed.ciphertextSize), scheduler.downloadsScheduled)
        assertEquals(TransferState.DOWNLOADING.name, state(RECEIVED_ITEM))
        verify(autoDownloads).stop()
        verify(autoDownloads).resumeAfterPin()
    }
}
