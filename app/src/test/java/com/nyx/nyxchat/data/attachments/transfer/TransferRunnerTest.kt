package com.nyx.nyxchat.data.attachments.transfer

import androidx.room.Room
import com.nyx.nyxchat.data.attachments.AttachmentFileStore
import com.nyx.nyxchat.data.attachments.control.BlobControlFailure
import com.nyx.nyxchat.data.attachments.crypto.BlobCipher
import com.nyx.nyxchat.data.attachments.crypto.NyxBlob
import com.nyx.nyxchat.data.attachments.media.FakeVideoTranscoder
import com.nyx.nyxchat.data.attachments.media.ImageReencoder
import com.nyx.nyxchat.data.attachments.media.Thumbnailer
import com.nyx.nyxchat.data.attachments.media.VideoProbe
import com.nyx.nyxchat.data.attachments.media.VideoProbeOutcome
import com.nyx.nyxchat.data.local.database.TestAppDatabase
import com.nyx.nyxchat.domain.attachment.model.AttachmentKind
import com.nyx.nyxchat.domain.attachment.model.PeerAttachmentSupport
import com.nyx.nyxchat.domain.attachment.model.TransferState
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.model.Message
import com.nyx.nyxchat.domain.model.MessageStatus
import com.nyx.nyxchat.domain.repository.WebSocketRepository
import com.nyx.nyxchat.domain.websocket.model.ControlResult
import com.nyx.nyxchat.domain.websocket.model.NackCode
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.doSuspendableAnswer
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException

/**
 * [TransferRunner] (`docs/protocols/attachments.md`, "On the device"): the session gate before any storage, then the
 * queue from SQLCipher, each item prepared and uploaded, the descriptor sent once every item is
 * uploaded, and each failure as the attachments protocol "Failures" sorts it: permanent ones fail the message and its
 * items by compare-and-set, transient ones retry with back-off inside the pass, and a missing socket
 * makes the pass wait for the next connection. Nothing here dials.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class TransferRunnerTest {

    private companion object {
        const val MESSAGE_ID = "message-1"
        const val SECOND_MESSAGE_ID = "message-2"
        const val ITEM_ID = "item-1"
        const val LOCAL_FILE = "local.nyxb"
        const val SOURCE = "content://com.example.documents/document/42"
        const val PADDED = 30_720L
        const val MIB = 1024L * 1024
    }

    @get:Rule
    val folder = TemporaryFolder()

    private lateinit var database: TestAppDatabase
    private lateinit var store: TransferStore
    private lateinit var downloadStore: DownloadStore
    private lateinit var noBackupDir: File
    private val grants = FakeBlobGrants()
    private val uploads = FakeBlobUploads()
    private val downloads = FakeBlobDownloads()
    private val tapped = TappedDownloads()
    private val sources = FakeAttachmentSources()
    private val transcoder = FakeVideoTranscoder()
    private val failures = TransferFailures()
    private val connected = MutableStateFlow(true)
    private val webSocketRepository: WebSocketRepository = mock()
    private var usable = true
    private val resolved = mutableListOf<String>()
    private val dispatched = mutableListOf<String>()
    private val sleeps = mutableListOf<Long>()

    /** Completed by the first wait for the socket, so a test can flip [connected] from there on. */
    private val waitedForSocket = CompletableDeferred<Unit>()

    private val dispatch = object : AttachmentDispatch {
        override suspend fun dispatchUploaded(messageId: String): Message? {
            dispatched += messageId
            database.messageDao().transitionStatus(messageId, listOf(MessageStatus.SENDING.name), MessageStatus.SENT.name)
            return null
        }

        override suspend fun awaitsPeer(messageId: String): Boolean = false
    }

    @Before
    fun setUp() = runTest {
        database = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), TestAppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        store = TransferStore(database.attachmentDao(), database.messageDao(), database.transactionRunner())
        downloadStore = DownloadStore(database.attachmentDao(), database.messageDao(), database.conversationDao(), database.transactionRunner())
        noBackupDir = folder.newFolder("no_backup")
        whenever(webSocketRepository.isConnected).thenReturn(connected)
        // As the real repository: suspends, in virtual time, until the socket is authenticated or the wait is over
        whenever(webSocketRepository.awaitConnected(any())).doSuspendableAnswer { invocation ->
            waitedForSocket.complete(Unit)
            withTimeoutOrNull(invocation.getArgument<Long>(0)) { connected.first { it } } != null
        }
        database.conversationDao().insertConversation(testConversation())
        database.messageDao().insertMessage(testMessage(MESSAGE_ID))
    }

    @After
    fun tearDown() {
        database.close()
    }

    private fun <T : Any> recorded(name: String, value: () -> T) = dagger.Lazy {
        resolved += name
        value()
    }

    private fun TestScope.runner(
        lane: TransferLane = TransferLane.MAIN,
        whistleLanes: WhistleBlobLanes = NoWhistleBlobLanes,
        whistles: FakeWhistleAttachments = FakeWhistleAttachments(),
        networkReady: () -> Boolean = { true },
    ): TransferRunner {
        val files = AttachmentFileStore({ emptyList() }, StandardTestDispatcher(testScheduler), { noBackupDir })
        return TransferRunner(
            session = { usable },
            store = recorded("TransferStore") { store },
            preparer = recorded("ItemPreparer") { ItemPreparer(store, sources, files, BlobCipher(), ImageReencoder(), Thumbnailer(), transcoder, { usable }, FixedMediaQuality(), StandardTestDispatcher(testScheduler)) },
            uploader = recorded("ItemUploader") { ItemUploader(store, grants, uploads, files, { usable }, whistles, whistleLanes) { 1L } },
            dispatch = recorded("AttachmentDispatch") { dispatch },
            webSocketRepository = recorded("WebSocketRepository") { webSocketRepository },
            downloads = recorded("DownloadStore") { downloadStore },
            downloader = recorded("ItemDownloader") { ItemDownloader(downloadStore, grants, downloads, files, { usable }, StandardTestDispatcher(testScheduler), whistleLanes = whistleLanes) },
            tapped = tapped,
            failures = failures,
            sleep = { sleeps += it },
            lane = lane,
            networkReady = networkReady,
        )
    }

    private suspend fun encryptedItem(paddedSize: Long = PADDED) {
        ciphertextFile(File(noBackupDir, "attachments"), LOCAL_FILE, NyxBlob.ciphertextSize(paddedSize))
        database.attachmentDao().insertAttachments(
            listOf(
                testItem(
                    ITEM_ID,
                    MESSAGE_ID,
                    TransferState.ENCRYPTED,
                    size = paddedSize - 100,
                    paddedSize = paddedSize,
                    localFile = LOCAL_FILE,
                    blobKey = ByteArray(32) { 1 },
                    digest = ByteArray(32) { 2 },
                ),
            ),
        )
    }

    /** A second, newer message with one `ENCRYPTED` item, behind [MESSAGE_ID] in the queue. */
    private suspend fun secondEncryptedMessage() {
        database.messageDao().insertMessage(testMessage(SECOND_MESSAGE_ID, timestamp = 2_000))
        ciphertextFile(File(noBackupDir, "attachments"), "second.nyxb", NyxBlob.ciphertextSize(PADDED))
        database.attachmentDao().insertAttachments(
            listOf(
                testItem("item-2", SECOND_MESSAGE_ID, TransferState.ENCRYPTED, paddedSize = PADDED, localFile = "second.nyxb", blobKey = ByteArray(32), digest = ByteArray(32)),
            ),
        )
    }

    private suspend fun messageStatus(messageId: String = MESSAGE_ID) = database.messageDao().getMessageById(messageId)!!.status

    private suspend fun itemState() = database.attachmentDao().getAttachment(ITEM_ID)!!.transferState

    // the note to self

    private suspend fun noteMessage() {
        database.conversationDao().insertConversation(testConversation(id = "note-1", type = ConversationType.NOTE_TO_SELF))
        database.messageDao().deleteMessage(database.messageDao().getMessageById(MESSAGE_ID)!!)
        database.messageDao().insertMessage(testMessage(MESSAGE_ID, conversationId = "note-1"))
    }

    @Test
    fun `should prepare a note item and keep it, with no grant, upload or descriptor`() = runTest {
        // Given - a picked file of the note, PREPARING
        noteMessage()
        sources.add(SOURCE, ByteArray(5_000) { 3 })
        database.attachmentDao().insertAttachments(listOf(testItem(ITEM_ID, MESSAGE_ID, TransferState.PREPARING, size = 5_000, sourceUri = SOURCE)))

        // When - one pass of both phases
        val result = runner().run(setOf(TransferPhase.PREPARE, TransferPhase.UPLOAD))

        // Then - the file is on the device and nothing left it
        assertEquals(TransferPassResult.Done, result)
        assertEquals(TransferState.AVAILABLE.name, itemState())
        assertEquals(MessageStatus.SENT.name, messageStatus())
        assertEquals(emptyList<Any>(), grants.uploadRequests)
        assertEquals(emptyList<Any>(), uploads.calls)
        assertEquals(emptyList<String>(), dispatched)
        assertEquals(null, database.attachmentDao().getAttachment(ITEM_ID)?.blobId)
    }

    @Test
    fun `should keep a note item in a pass that only prepares, as the API 34 service runs`() = runTest {
        // Given
        noteMessage()
        sources.add(SOURCE, ByteArray(5_000) { 3 })
        database.attachmentDao().insertAttachments(listOf(testItem(ITEM_ID, MESSAGE_ID, TransferState.PREPARING, size = 5_000, sourceUri = SOURCE)))

        // When
        runner().run(setOf(TransferPhase.PREPARE))

        // Then
        assertEquals(TransferState.AVAILABLE.name, itemState())
        assertEquals(MessageStatus.SENT.name, messageStatus())
        assertEquals(emptyList<Any>(), grants.uploadRequests)
    }

    @Test
    fun `should keep an already encrypted note item, as a voice note is, in an upload pass`() = runTest {
        // Given
        noteMessage()
        encryptedItem()

        // When
        runner().run(setOf(TransferPhase.UPLOAD))

        // Then
        assertEquals(TransferState.AVAILABLE.name, itemState())
        assertEquals(MessageStatus.SENT.name, messageStatus())
        assertEquals(emptyList<Any>(), grants.uploadRequests)
        assertEquals(emptyList<String>(), dispatched)
    }

    // a scheduled message

    private suspend fun scheduledMessage() {
        database.messageDao().deleteMessage(database.messageDao().getMessageById(MESSAGE_ID)!!)
        database.messageDao().insertMessage(testMessage(MESSAGE_ID, status = MessageStatus.SCHEDULED, timestamp = 9_000).copy(scheduledAt = 9_000))
    }

    @Test
    fun `should prepare a scheduled item and stop there, with no grant, upload or descriptor`() = runTest {
        // Given - a picked file of a message scheduled for later
        scheduledMessage()
        sources.add(SOURCE, ByteArray(5_000) { 3 })
        database.attachmentDao().insertAttachments(listOf(testItem(ITEM_ID, MESSAGE_ID, TransferState.PREPARING, size = 5_000, sourceUri = SOURCE)))

        // When - the preparation, the one pass that takes a scheduled message
        runner().run(setOf(TransferPhase.PREPARE))

        // Then - encrypted on the device, and nothing reached the mediator or the blob store
        assertEquals(TransferState.ENCRYPTED.name, itemState())
        assertEquals(MessageStatus.SCHEDULED.name, messageStatus())
        assertEquals(emptyList<Any>(), grants.uploadRequests)
        assertEquals(emptyList<Any>(), uploads.calls)
        assertEquals(emptyList<String>(), dispatched)
    }

    @Test
    fun `should leave a prepared scheduled item alone in a pass that uploads`() = runTest {
        // Given - encrypted ahead of its time
        scheduledMessage()
        encryptedItem()
        grants.grant()
        uploads.putAnswers += BlobPutResult.Complete

        // When
        runner().run(setOf(TransferPhase.UPLOAD))
        runner().run(setOf(TransferPhase.PREPARE, TransferPhase.UPLOAD))

        // Then - nothing went before the time
        assertEquals(TransferState.ENCRYPTED.name, itemState())
        assertEquals(emptyList<Any>(), grants.uploadRequests)
        assertEquals(emptyList<Any>(), uploads.calls)
        assertEquals(emptyList<String>(), dispatched)
    }

    @Test
    fun `should upload the same item once its message is claimed for sending`() = runTest {
        // Given - the time has come: the claim moved the message to SENDING
        scheduledMessage()
        encryptedItem()
        database.messageDao().claimScheduled(MESSAGE_ID, at = 10_000, ttlSecs = null)
        grants.grant()
        uploads.putAnswers += BlobPutResult.Complete

        // When
        runner().run(setOf(TransferPhase.PREPARE, TransferPhase.UPLOAD))

        // Then
        assertEquals(listOf(MESSAGE_ID), dispatched)
    }

    // the whistle lane

    private suspend fun givenWhistleItem(conversationId: String = "whistle-1", messageId: String = "whistle-message", itemId: String = "whistle-item", timestamp: Long = 1_000) {
        database.conversationDao().insertConversation(testConversation(id = conversationId, type = ConversationType.WHISTLE))
        database.messageDao().insertMessage(testMessage(messageId, conversationId = conversationId, timestamp = timestamp))
        ciphertextFile(File(noBackupDir, "attachments"), "$itemId.nyxb", NyxBlob.ciphertextSize(PADDED))
        database.attachmentDao().insertAttachments(
            listOf(
                testItem(itemId, messageId, TransferState.ENCRYPTED, size = PADDED - 100, paddedSize = PADDED, localFile = "$itemId.nyxb", blobKey = ByteArray(32) { 1 }, digest = ByteArray(32) { 2 })
                    .copy(conversationId = conversationId),
            ),
        )
    }

    /** A received item of a whistle thread, `DOWNLOADING` and tapped. */
    private suspend fun givenWhistleDownload(conversationId: String, messageId: String, itemId: String, timestamp: Long) {
        database.conversationDao().insertConversation(testConversation(id = conversationId, type = ConversationType.WHISTLE))
        database.messageDao().insertMessage(testReceivedMessage(messageId, conversationId = conversationId, timestamp = timestamp))
        database.attachmentDao().insertAttachments(
            listOf(testReceivedItem(itemId, messageId, TransferState.DOWNLOADING, sealed, blobId = itemId.padEnd(22, 'C')).copy(conversationId = conversationId, messageTimestamp = timestamp)),
        )
        tapped.add(itemId)
    }

    /** The lanes of whistle threads by conversation id. */
    private fun lanesOf(lanes: Map<String, BlobLane>) = object : WhistleBlobLanes {
        override suspend fun laneOf(conversationId: String): BlobLane? = lanes[conversationId]
    }

    private fun supportedFile() = PeerAttachmentSupport.Supported(setOf(AttachmentKind.FILE), 104_857_600L)

    private val notConnected = BlobControlFailure.NotSent(com.nyx.nyxchat.domain.websocket.model.ControlResult.NotSent.Reason.NOT_CONNECTED)

    @Test
    fun `should leave a whistle thread's message to the whistle lane, and the main lane's pass never read it`() = runTest {
        // Given - a main message and a whistle message, both encrypted
        encryptedItem()
        givenWhistleItem()
        grants.grant()
        uploads.putAnswers += BlobPutResult.Complete

        // When - the main lane's pass
        runner().run(setOf(TransferPhase.PREPARE, TransferPhase.UPLOAD))

        // Then - only the main message went
        assertEquals(listOf(MESSAGE_ID), dispatched)
        assertEquals(TransferState.ENCRYPTED.name, database.attachmentDao().getAttachment("whistle-item")?.transferState)
    }

    @Test
    fun `should send a whistle message's descriptor with no wait for the main socket, which is not its link`() = runTest {
        // Given - a whistle item whose lane has the grant, and a main socket that is down
        givenWhistleItem()
        connected.value = false
        val whistleGrants = FakeBlobGrants().apply { grant() }
        val whistleUploads = FakeBlobUploads().apply { putAnswers += BlobPutResult.Complete }
        val whistles = FakeWhistleAttachments().apply { supports["whistle-1"] = PeerAttachmentSupport.Supported(setOf(AttachmentKind.FILE), 104_857_600L) }
        val lanes = object : WhistleBlobLanes {
            override suspend fun laneOf(conversationId: String): BlobLane? = BlobLane(whistleGrants, whistleUploads, FakeBlobDownloads())
        }

        // When - the whistle lane's pass
        val result = runner(TransferLane.WHISTLE, lanes, whistles).run(setOf(TransferPhase.PREPARE, TransferPhase.UPLOAD, TransferPhase.DOWNLOAD))

        // Then - the grant went by the whistle lane, the descriptor was handed over, and the main socket was never waited on
        assertEquals(TransferPassResult.Done, result)
        assertEquals(listOf("whistle-message"), dispatched)
        assertEquals(1, whistleGrants.uploadRequests.size)
        assertEquals(0, grants.uploadRequests.size)
        org.mockito.kotlin.verify(webSocketRepository, org.mockito.kotlin.never()).awaitConnected(org.mockito.kotlin.any())
    }

    @Test
    fun `should pass over a whistle message whose link is down and go on with another account's work in the same pass`() = runTest {
        // Given - the older message's account has no link up, the newer one's has
        givenWhistleItem("whistle-1", "whistle-message-1", "whistle-item-1", timestamp = 1_000)
        givenWhistleItem("whistle-2", "whistle-message-2", "whistle-item-2", timestamp = 2_000)
        val downGrants = FakeBlobGrants().apply { fail(notConnected) }
        val upGrants = FakeBlobGrants().apply { grant() }
        val upUploads = FakeBlobUploads().apply { putAnswers += BlobPutResult.Complete }
        val whistles = FakeWhistleAttachments().apply {
            supports["whistle-1"] = supportedFile()
            supports["whistle-2"] = supportedFile()
        }
        val lanes = lanesOf(mapOf("whistle-1" to BlobLane(downGrants, FakeBlobUploads(), FakeBlobDownloads()), "whistle-2" to BlobLane(upGrants, upUploads, FakeBlobDownloads())))

        // When
        val result = runner(TransferLane.WHISTLE, lanes, whistles).run(setOf(TransferPhase.PREPARE, TransferPhase.UPLOAD))

        // Then - the account with a link sent, the other was asked once and waits for its link
        assertEquals(TransferPassResult.Done, result)
        assertEquals(listOf("whistle-message-2"), dispatched)
        assertEquals(1, downGrants.uploadRequests.size)
        assertEquals(TransferState.ENCRYPTED.name, database.attachmentDao().getAttachment("whistle-item-1")?.transferState)
        assertEquals(MessageStatus.SENDING.name, messageStatus("whistle-message-1"))
        org.mockito.kotlin.verify(webSocketRepository, org.mockito.kotlin.never()).awaitConnected(org.mockito.kotlin.any())
    }

    @Test
    fun `should encrypt again and upload by the mailbox what the account was granted in a linked device's mailbox chat`() = runTest {
        // Given - an item half uploaded under the account's grant, with this device's own copy of it
        val copy = sealObject(ByteArray(30_000) { (it % 251).toByte() }, key = ByteArray(32) { 1 })
        File(File(noBackupDir, "attachments").apply { mkdirs() }, LOCAL_FILE).writeBytes(copy.bytes)
        database.attachmentDao().insertAttachments(
            listOf(
                testItem(ITEM_ID, MESSAGE_ID, TransferState.UPLOADING, size = copy.size, paddedSize = copy.paddedSize, localFile = LOCAL_FILE, blobKey = copy.key, digest = copy.digest, blobId = TEST_BLOB_ID, uploadUrl = UploadSession.encode(testRelayTarget())),
            ),
        )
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
        val mailboxGrants = FakeBlobGrants().apply { grant() }
        val mailboxUploads = FakeBlobUploads().apply { putAnswers += BlobPutResult.Complete }
        val lanes = lanesOf(mapOf(TEST_CONVERSATION_ID to BlobLane(mailboxGrants, mailboxUploads, FakeBlobDownloads(), mailbox = true)))

        // When - a pass that only sends
        val runner = runner(TransferLane.WHISTLE, lanes)
        runner.run(setOf(TransferPhase.UPLOAD))

        // Then - the account's object is not sent on
        assertEquals(emptyList<Any>(), mailboxUploads.calls)
        assertEquals(TransferState.UPLOADING.name, database.attachmentDao().getAttachment(ITEM_ID)!!.transferState)

        // When - the pass that prepares comes too
        runner.run(setOf(TransferPhase.PREPARE, TransferPhase.UPLOAD))

        // Then - a new grant of the mailbox, the account's target never asked about, and an object under a new key
        assertEquals(listOf(MESSAGE_ID), dispatched)
        assertEquals(1, mailboxGrants.uploadRequests.size)
        assertEquals(emptyList<Any>(), grants.uploadRequests)
        assertEquals("one PUT, no status query", 1, mailboxUploads.calls.size)
        val item = database.attachmentDao().getAttachment(ITEM_ID)!!
        assertEquals(TransferState.UPLOADED.name, item.transferState)
        assertFalse(copy.key.contentEquals(item.blobKey))
        assertFalse(copy.digest.contentEquals(item.digest))
        assertTrue(UploadSession.byMailbox(item.uploadUrl))
    }

    @Test
    fun `should not name from a linked device's chat what the account was granted while it got its mailbox`() = runTest {
        // Given - a chat that is on no mailbox when the main pass begins, and is on one by the end of its upload
        var mailbox: String? = null
        store = TransferStore(
            database.attachmentDao(),
            database.messageDao(),
            database.transactionRunner(),
            mailboxChats = { mailbox },
            linked = object : LinkedAccount {
                override suspend fun sharesNoteAttachments() = false

                override suspend fun isLinkedDevice() = true
            },
        )
        encryptedItem()
        grants.grant()
        uploads.putAnswers += BlobPutResult.Complete
        uploads.onPut = { mailbox = "did:mailbox" }

        // When
        runner().run(setOf(TransferPhase.UPLOAD))

        // Then - the object is up, and no descriptor of it leaves
        assertEquals(1, uploads.calls.size)
        assertEquals(emptyList<String>(), dispatched)
    }

    @Test
    fun `should not send from a row read before the preparing pass made it again`() = runTest {
        // Given - the preparing pass takes the account's object back between this pass's read of the queue and its check
        database.attachmentDao().insertAttachments(
            listOf(
                testItem(ITEM_ID, MESSAGE_ID, TransferState.UPLOADING, paddedSize = PADDED, localFile = LOCAL_FILE, blobKey = ByteArray(32) { 1 }, digest = ByteArray(32) { 2 }, blobId = TEST_BLOB_ID, uploadUrl = UploadSession.encode(testRelayTarget())),
            ),
        )
        ciphertextFile(File(noBackupDir, "attachments"), LOCAL_FILE, NyxBlob.ciphertextSize(PADDED))
        store = TransferStore(
            database.attachmentDao(),
            database.messageDao(),
            database.transactionRunner(),
            mailboxChats = { "did:mailbox" },
            linked = object : LinkedAccount {
                override suspend fun sharesNoteAttachments() = false

                override suspend fun isLinkedDevice(): Boolean {
                    val item = database.attachmentDao().getAttachment(ITEM_ID)!!
                    database.attachmentDao().updateAttachment(item.copy(transferState = TransferState.PREPARING.name, sourceUri = LOCAL_FILE, localFile = null, digest = null, blobId = null, uploadUrl = null))
                    return true
                }
            },
        )
        val mailboxGrants = FakeBlobGrants()
        val mailboxUploads = FakeBlobUploads()
        val lanes = lanesOf(mapOf(TEST_CONVERSATION_ID to BlobLane(mailboxGrants, mailboxUploads, FakeBlobDownloads(), mailbox = true)))

        // When
        runner(TransferLane.WHISTLE, lanes).run(setOf(TransferPhase.UPLOAD))

        // Then - nothing of the old upload is asked about
        assertEquals(emptyList<Any>(), mailboxUploads.calls)
        assertEquals(emptyList<Any>(), mailboxGrants.uploadRequests)
    }

    @Test
    fun `should still end a main pass at the first message that waits for the socket`() = runTest {
        // Given - two messages, and a grant that finds the socket not connected for the first
        encryptedItem()
        secondEncryptedMessage()
        grants.fail(notConnected)
        grants.fail(notConnected)
        connected.value = false

        // When
        val result = runner().run(setOf(TransferPhase.UPLOAD))

        // Then - the main account has one socket, so nothing behind the first message is tried
        assertEquals(TransferPassResult.WaitForConnection, result)
        assertEquals(1, grants.uploadRequests.size)
    }

    @Test
    fun `should pass over a whistle download whose link is down and download another account's tapped item`() = runTest {
        // Given - the older download's account has no link, the newer one's serves
        givenWhistleDownload("whistle-1", "org-message-1", "org-item-1", timestamp = 1_000)
        givenWhistleDownload("whistle-2", "org-message-2", "org-item-2", timestamp = 2_000)
        val downGrants = FakeBlobGrants().apply { failDownload(notConnected) }
        val upGrants = FakeBlobGrants().apply { grantDownload(sealed.ciphertextSize, "org-item-2".padEnd(22, 'C')) }
        val upDownloads = FakeBlobDownloads().apply { serve(sealed.bytes) }
        val lanes = lanesOf(mapOf("whistle-1" to BlobLane(downGrants, FakeBlobUploads(), FakeBlobDownloads()), "whistle-2" to BlobLane(upGrants, FakeBlobUploads(), upDownloads)))

        // When
        val result = runner(TransferLane.WHISTLE, lanes).run(setOf(TransferPhase.DOWNLOAD))

        // Then
        assertEquals(TransferPassResult.Done, result)
        assertEquals(TransferState.AVAILABLE.name, stateOf("org-item-2"))
        assertEquals(TransferState.DOWNLOADING.name, stateOf("org-item-1"))
        assertEquals(1, downGrants.downloadRequests.size)
    }

    @Test
    fun `should leave an upload alone while a download of the same lane runs, as the two loops of the whistle lane do`() = runTest {
        // Given - an upload that holds its grant request open, and a tapped download behind it
        givenWhistleItem()
        givenWhistleDownload("whistle-2", "org-message", "org-item", timestamp = 2_000)
        val sendGrants = FakeBlobGrants().apply { grant() }
        val gate = CompletableDeferred<Unit>()
        sendGrants.onRequest = { gate.await() }
        val downloadGrants = FakeBlobGrants().apply { grantDownload(sealed.ciphertextSize, "org-item".padEnd(22, 'C')) }
        val downloadBytes = FakeBlobDownloads().apply { serve(sealed.bytes) }
        val whistles = FakeWhistleAttachments().apply { supports["whistle-1"] = supportedFile() }
        val lanes = lanesOf(mapOf("whistle-1" to BlobLane(sendGrants, FakeBlobUploads().apply { putAnswers += BlobPutResult.Complete }, FakeBlobDownloads()), "whistle-2" to BlobLane(downloadGrants, FakeBlobUploads(), downloadBytes)))
        val runner = runner(TransferLane.WHISTLE, lanes, whistles)

        // When - the sending pass is held at its grant, and a download pass runs beside it
        val sending = async { runner.run(setOf(TransferPhase.PREPARE, TransferPhase.UPLOAD)) }
        runCurrent()
        val downloading = runner.run(setOf(TransferPhase.DOWNLOAD))

        // Then - the download finished while the upload was still waiting
        assertEquals(TransferPassResult.Done, downloading)
        assertEquals(TransferState.AVAILABLE.name, stateOf("org-item"))
        assertTrue(sending.isActive)
        gate.complete(Unit)
        assertEquals(TransferPassResult.Done, sending.await())
        assertEquals(listOf("whistle-message"), dispatched)
    }

    @Test
    fun `should run the uploads of two whistle accounts side by side when each is given its own conversation`() = runTest {
        // Given - the first account's upload holds its grant request open, the second account's is ready
        givenWhistleItem("whistle-1", "whistle-message-1", "whistle-item-1", timestamp = 1_000)
        givenWhistleItem("whistle-2", "whistle-message-2", "whistle-item-2", timestamp = 2_000)
        val slowGrants = FakeBlobGrants().apply { grant() }
        val gate = CompletableDeferred<Unit>()
        slowGrants.onRequest = { gate.await() }
        val quickGrants = FakeBlobGrants().apply { grant() }
        val whistles = FakeWhistleAttachments().apply {
            supports["whistle-1"] = supportedFile()
            supports["whistle-2"] = supportedFile()
        }
        val lanes = lanesOf(
            mapOf(
                "whistle-1" to BlobLane(slowGrants, FakeBlobUploads().apply { putAnswers += BlobPutResult.Complete }, FakeBlobDownloads()),
                "whistle-2" to BlobLane(quickGrants, FakeBlobUploads().apply { putAnswers += BlobPutResult.Complete }, FakeBlobDownloads()),
            ),
        )
        val runner = runner(TransferLane.WHISTLE, lanes, whistles)
        val send = setOf(TransferPhase.PREPARE, TransferPhase.UPLOAD)

        // When - the first account's pass is held at its grant, and the second account's pass runs beside it
        val first = async { runner.run(send, conversationId = "whistle-1") }
        runCurrent()
        val second = runner.run(send, conversationId = "whistle-2")

        // Then - the second account's message went while the first was still waiting, and the pass of one account read nothing of the other's
        assertEquals(TransferPassResult.Done, second)
        assertEquals(listOf("whistle-message-2"), dispatched)
        assertEquals(1, quickGrants.uploadRequests.size)
        assertTrue(first.isActive)
        gate.complete(Unit)
        assertEquals(TransferPassResult.Done, first.await())
        assertEquals(listOf("whistle-message-2", "whistle-message-1"), dispatched)
    }

    @Test
    fun `should keep the order of the queue in a pass given one conversation`() = runTest {
        // Given - an encrypted message, a newer one still to prepare and a newest one encrypted
        givenWhistleItem("whistle-1", "whistle-message-1", "whistle-item-1", timestamp = 1_000)
        database.messageDao().insertMessage(testMessage("whistle-message-2", conversationId = "whistle-1", timestamp = 2_000))
        sources.add(SOURCE, ByteArray(5_000) { 3 })
        database.attachmentDao().insertAttachments(listOf(testItem("whistle-item-2", "whistle-message-2", TransferState.PREPARING, size = 5_000, sourceUri = SOURCE).copy(conversationId = "whistle-1")))
        database.messageDao().insertMessage(testMessage("whistle-message-3", conversationId = "whistle-1", timestamp = 3_000))
        ciphertextFile(File(noBackupDir, "attachments"), "third.nyxb", NyxBlob.ciphertextSize(PADDED))
        database.attachmentDao().insertAttachments(
            listOf(testItem("whistle-item-3", "whistle-message-3", TransferState.ENCRYPTED, size = PADDED - 100, paddedSize = PADDED, localFile = "third.nyxb", blobKey = ByteArray(32) { 1 }, digest = ByteArray(32) { 2 }).copy(conversationId = "whistle-1")),
        )
        val accountGrants = FakeBlobGrants()
        val accountUploads = FakeBlobUploads()
        for (blobId in listOf(TEST_BLOB_ID, "iy7Z1u_E9jHEhjwiMU7tpg", "kR8v3mTqX2dLw9bYc4nHfA")) {
            accountGrants.grant(blobId = blobId)
            accountUploads.putAnswers += BlobPutResult.Complete
        }
        val whistles = FakeWhistleAttachments().apply { supports["whistle-1"] = supportedFile() }
        val lanes = lanesOf(mapOf("whistle-1" to BlobLane(accountGrants, accountUploads, FakeBlobDownloads())))
        val phases = mutableListOf<TransferPhase>()

        // When
        val result = runner(TransferLane.WHISTLE, lanes, whistles).run(setOf(TransferPhase.PREPARE, TransferPhase.UPLOAD), conversationId = "whistle-1") { phases += it }

        // Then - the older one did not wait for the preparation, and the newest did not pass it
        assertEquals(TransferPassResult.Done, result)
        assertEquals(listOf(TransferPhase.UPLOAD, TransferPhase.PREPARE, TransferPhase.UPLOAD), turns(phases))
        assertEquals(listOf("whistle-message-1", "whistle-message-2", "whistle-message-3"), dispatched)
    }

    /** The phases in order, a run of one phase taken once. */
    private fun turns(phases: List<TransferPhase>) = phases.filterIndexed { index, phase -> index == 0 || phases[index - 1] != phase }

    @Test
    fun `should leave every other conversation's message alone in a pass given one conversation`() = runTest {
        // Given
        givenWhistleItem("whistle-1", "whistle-message-1", "whistle-item-1", timestamp = 1_000)
        givenWhistleItem("whistle-2", "whistle-message-2", "whistle-item-2", timestamp = 2_000)
        val firstGrants = FakeBlobGrants().apply { grant() }
        val secondGrants = FakeBlobGrants().apply { grant() }
        val whistles = FakeWhistleAttachments().apply {
            supports["whistle-1"] = supportedFile()
            supports["whistle-2"] = supportedFile()
        }
        val lanes = lanesOf(
            mapOf(
                "whistle-1" to BlobLane(firstGrants, FakeBlobUploads().apply { putAnswers += BlobPutResult.Complete }, FakeBlobDownloads()),
                "whistle-2" to BlobLane(secondGrants, FakeBlobUploads().apply { putAnswers += BlobPutResult.Complete }, FakeBlobDownloads()),
            ),
        )

        // When
        runner(TransferLane.WHISTLE, lanes, whistles).run(setOf(TransferPhase.PREPARE, TransferPhase.UPLOAD), conversationId = "whistle-1")

        // Then
        assertEquals(listOf("whistle-message-1"), dispatched)
        assertEquals(0, secondGrants.uploadRequests.size)
        assertEquals(TransferState.ENCRYPTED.name, database.attachmentDao().getAttachment("whistle-item-2")?.transferState)
    }

    @Test
    fun `should download only the tapped items of the conversation a pass is given`() = runTest {
        // Given - a tapped download in each of two whistle threads
        givenWhistleDownload("whistle-1", "org-message-1", "org-item-1", timestamp = 1_000)
        givenWhistleDownload("whistle-2", "org-message-2", "org-item-2", timestamp = 2_000)
        val firstGrants = FakeBlobGrants().apply { grantDownload(sealed.ciphertextSize, "org-item-1".padEnd(22, 'C')) }
        val secondGrants = FakeBlobGrants()
        val lanes = lanesOf(
            mapOf(
                "whistle-1" to BlobLane(firstGrants, FakeBlobUploads(), FakeBlobDownloads().apply { serve(sealed.bytes) }),
                "whistle-2" to BlobLane(secondGrants, FakeBlobUploads(), FakeBlobDownloads()),
            ),
        )

        // When
        runner(TransferLane.WHISTLE, lanes).run(setOf(TransferPhase.DOWNLOAD), conversationId = "whistle-1")

        // Then
        assertEquals(TransferState.AVAILABLE.name, stateOf("org-item-1"))
        assertEquals(TransferState.DOWNLOADING.name, stateOf("org-item-2"))
        assertEquals(0, secondGrants.downloadRequests.size)
    }

    @Test
    fun `should name the whistle conversations that have work, and no other`() = runTest {
        // Given - a sending message and a tapped download in two whistle threads, an untapped download in a third, and a main message
        encryptedItem()
        givenWhistleItem("whistle-1", "whistle-message-1", "whistle-item-1", timestamp = 1_000)
        givenWhistleDownload("whistle-2", "org-message-2", "org-item-2", timestamp = 2_000)
        givenWhistleDownload("whistle-3", "org-message-3", "org-item-3", timestamp = 3_000)
        tapped.remove("org-item-3")

        // When
        val whistle = runner(TransferLane.WHISTLE).conversationsWithWork()
        val main = runner(TransferLane.MAIN).conversationsWithWork()

        // Then
        assertEquals(setOf("whistle-1", "whistle-2"), whistle)
        assertEquals(setOf(TEST_CONVERSATION_ID), main)
    }

    @Test
    fun `should name no conversation, and read no storage, when the session is not usable`() = runTest {
        givenWhistleItem()
        usable = false

        val named = runner(TransferLane.WHISTLE).conversationsWithWork()

        assertEquals(emptySet<String>(), named)
        assertEquals(emptyList<String>(), resolved)
    }

    @Test
    fun `should not count a whistle pass that spent its tries while Tor was not ready among the stalled ones`() = runTest {
        // Given - an upload whose grant is never given, over more passes than the stall rule allows, with Tor down
        givenWhistleItem()
        val whistleGrants = FakeBlobGrants()
        val whistles = FakeWhistleAttachments().apply { supports["whistle-1"] = supportedFile() }
        val lanes = lanesOf(mapOf("whistle-1" to BlobLane(whistleGrants, FakeBlobUploads(), FakeBlobDownloads())))
        var tor = false
        val runner = runner(TransferLane.WHISTLE, lanes, whistles) { tor }

        // When - passes with Tor down, then as many as the rule allows less one with Tor up
        repeat(TransferRunner.MAX_STALLED_PASSES + 2) {
            repeat(5) { whistleGrants.fail(BlobControlFailure.Refused(NackCode.UNAVAILABLE, retryAfterSeconds = null)) }
            runner.run(setOf(TransferPhase.UPLOAD), conversationId = "whistle-1")
        }
        tor = true
        val upPasses = List(TransferRunner.MAX_STALLED_PASSES - 1) {
            repeat(5) { whistleGrants.fail(BlobControlFailure.Refused(NackCode.UNAVAILABLE, retryAfterSeconds = null)) }
            runner.run(setOf(TransferPhase.UPLOAD), conversationId = "whistle-1")
        }

        // Then - the outage cost the message nothing
        assertTrue(upPasses.all { it is TransferPassResult.Retry })
        assertEquals(MessageStatus.SENDING.name, messageStatus("whistle-message"))

        // When - one more with Tor up is the fifth that counts
        repeat(5) { whistleGrants.fail(BlobControlFailure.Refused(NackCode.UNAVAILABLE, retryAfterSeconds = null)) }
        runner.run(setOf(TransferPhase.UPLOAD), conversationId = "whistle-1")

        // Then
        assertEquals(MessageStatus.FAILED.name, messageStatus("whistle-message"))
        assertEquals(SendFailure.RETRIES_SPENT, failures.of("whistle-message")?.reason)
    }

    @Test
    fun `should not count a whistle download pass that spent its tries while Tor was not ready among the stalled ones`() = runTest {
        // Given - a tapped download whose grant is never given
        givenWhistleDownload("whistle-1", "org-message", "org-item", timestamp = 1_000)
        val whistleGrants = FakeBlobGrants()
        val lanes = lanesOf(mapOf("whistle-1" to BlobLane(whistleGrants, FakeBlobUploads(), FakeBlobDownloads())))
        var tor = false
        val runner = runner(TransferLane.WHISTLE, lanes) { tor }

        // When - passes with Tor down, then as many as the rule allows less one with Tor up
        suspend fun pass() {
            repeat(5) { whistleGrants.failDownload(BlobControlFailure.Refused(NackCode.UNAVAILABLE, retryAfterSeconds = null)) }
            runner.run(setOf(TransferPhase.DOWNLOAD), conversationId = "whistle-1")
        }
        repeat(TransferRunner.MAX_STALLED_PASSES + 2) { pass() }
        tor = true
        repeat(TransferRunner.MAX_STALLED_PASSES - 1) { pass() }

        // Then - still waiting for its retry, still tapped
        assertEquals(TransferState.DOWNLOADING.name, stateOf("org-item"))

        // When - the fifth that counts
        pass()

        // Then - it stops, REMOTE again, and a tap tries once more
        assertEquals(TransferState.REMOTE.name, stateOf("org-item"))
    }

    @Test
    fun `should run nothing of the main account in the whistle lane`() = runTest {
        // Given
        encryptedItem()
        grants.grant()
        uploads.putAnswers += BlobPutResult.Complete

        // When
        val result = runner(TransferLane.WHISTLE).run(setOf(TransferPhase.PREPARE, TransferPhase.UPLOAD, TransferPhase.DOWNLOAD))

        // Then
        assertEquals(TransferPassResult.Done, result)
        assertEquals(emptyList<String>(), dispatched)
        assertEquals(0, grants.uploadRequests.size)
    }

    @Test
    fun `should fail a scheduled message whose item cannot be prepared, keeping its schedule out of the outbox`() = runTest {
        // Given - the document went away, as a provider that is online only does
        scheduledMessage()
        sources.add(SOURCE, ByteArray(10))
        sources.onOpen = { _, _ -> throw IllegalStateException("online only") }
        database.attachmentDao().insertAttachments(listOf(testItem(ITEM_ID, MESSAGE_ID, TransferState.PREPARING, size = 10, sourceUri = SOURCE)))

        // When
        runner().run(setOf(TransferPhase.PREPARE))

        // Then - FAILED, no later than now so it does not sit above the chat, and still holding its time,
        // which is what keeps the outbox from sending it ahead of it
        assertEquals(MessageStatus.FAILED.name, messageStatus())
        val row = database.messageDao().getMessageById(MESSAGE_ID)!!
        assertEquals(9_000L, row.scheduledAt)
        assertTrue(row.timestamp <= System.currentTimeMillis())
        assertTrue(database.messageDao().getFailedMessages().isEmpty())
    }

    @Test
    fun `should report scheduled work to prepare, which needs no network`() = runTest {
        scheduledMessage()
        database.attachmentDao().insertAttachments(listOf(testItem(ITEM_ID, MESSAGE_ID, TransferState.PREPARING, size = 10, sourceUri = SOURCE)))

        val work = store.unfinished()

        assertTrue(work!!.scheduled)
        assertEquals(false, work.uploadable)
        assertEquals(false, work.sends)
    }

    // the session gate

    @Test
    fun `should touch no storage at all when the session is not usable`() = runTest {
        // Given - locked, or past the deadline
        usable = false
        encryptedItem()

        // When
        val result = runner().run(setOf(TransferPhase.PREPARE, TransferPhase.UPLOAD))

        // Then - nothing behind a Lazy was built, so neither SQLCipher nor Navia was opened
        assertEquals(TransferPassResult.NoSession, result)
        assertEquals(emptyList<String>(), resolved)
        assertEquals(TransferState.ENCRYPTED.name, itemState())
    }

    @Test
    fun `should not wait for a preparation that was announced and then withdrawn`() = runTest {
        // Given - an item still PREPARING, a preparation announced for it, and the job that ended before it started
        database.attachmentDao().insertAttachments(listOf(testItem(ITEM_ID, MESSAGE_ID, TransferState.PREPARING, size = 5_000, sourceUri = SOURCE)))
        val runner = runner()
        runner.expectPreparation()
        runner.preparationNotStarted()

        // When
        val result = runner.run(setOf(TransferPhase.UPLOAD))

        // Then - the pass ended at once, not after the bounded wait of ten minutes
        assertEquals(TransferPassResult.Done, result)
        assertEquals(0L, testScheduler.currentTime)
    }

    @Test
    fun `should leave an item still being prepared to a later turn, and wait only for a preparation of the same chat`() = runTest {
        // Given - an item still PREPARING
        database.attachmentDao().insertAttachments(listOf(testItem(ITEM_ID, MESSAGE_ID, TransferState.PREPARING, size = 5_000, sourceUri = SOURCE)))
        val runner = runner()
        val upload = setOf(TransferPhase.UPLOAD)

        // When - another chat's preparation runs, then this chat's, in a turn
        runner.expectPreparation("another-chat")
        runner.run(upload, conversationId = TEST_CONVERSATION_ID)
        runner.expectPreparation(TEST_CONVERSATION_ID)
        runner.runInTurn(upload, TEST_CONVERSATION_ID)

        // Then - neither waited, and there is nothing for the network yet, though something is queued
        assertEquals(0L, testScheduler.currentTime)
        assertFalse(runner.hasNetworkWork(TEST_CONVERSATION_ID, upload))
        assertTrue(runner.hasQueued(TEST_CONVERSATION_ID, upload))
    }

    // the whole pass

    @Test
    fun `should prepare, upload and send the descriptor once every item is uploaded`() = runTest {
        // Given - a picked file, PREPARING
        sources.add(SOURCE, ByteArray(5_000) { 3 })
        database.attachmentDao().insertAttachments(listOf(testItem(ITEM_ID, MESSAGE_ID, TransferState.PREPARING, size = 5_000, sourceUri = SOURCE)))
        grants.grant()
        uploads.putAnswers += BlobPutResult.Complete
        val phases = mutableListOf<TransferPhase>()

        // When - one pass of both phases
        val result = runner().run(setOf(TransferPhase.PREPARE, TransferPhase.UPLOAD)) { phases += it }

        // Then
        assertEquals(TransferPassResult.Done, result)
        assertEquals(listOf(TransferPhase.PREPARE, TransferPhase.UPLOAD), phases.distinct())
        assertEquals(TransferState.UPLOADED.name, itemState())
        assertEquals(listOf(MESSAGE_ID), dispatched)
        assertEquals(MessageStatus.SENT.name, messageStatus())
    }

    @Test
    fun `should read an unread pick while the upload of a ready message waits for the socket`() = runTest {
        // Given - offline: a newer message is ready to go, and an older one still has to be read from the other app
        sources.add(SOURCE, ByteArray(5_000) { 3 })
        connected.value = false
        database.messageDao().insertMessage(testMessage(SECOND_MESSAGE_ID, timestamp = 2_000))
        ciphertextFile(File(noBackupDir, "attachments"), LOCAL_FILE, NyxBlob.ciphertextSize(PADDED))
        database.attachmentDao().insertAttachments(
            listOf(
                testItem(ITEM_ID, MESSAGE_ID, TransferState.ENCRYPTED, paddedSize = PADDED, localFile = LOCAL_FILE, blobKey = ByteArray(32), digest = ByteArray(32)),
                testItem("item-2", SECOND_MESSAGE_ID, TransferState.PREPARING, size = 5_000, sourceUri = SOURCE),
            ),
        )
        grants.grant()
        uploads.putAnswers += BlobPutResult.Complete
        val runner = runner()

        // When - the two jobs, side by side
        val upload = async { runner.run(setOf(TransferPhase.UPLOAD)) }
        val preparation = runner.run(setOf(TransferPhase.PREPARE))

        // Then - the pick is read, whatever the upload is waiting for
        assertEquals(TransferPassResult.Done, preparation)
        assertEquals(TransferState.ENCRYPTED.name, database.attachmentDao().getAttachment("item-2")!!.transferState)
        assertEquals(TransferPassResult.WaitForConnection, upload.await())
    }

    @Test
    fun `should leave an item to prepare alone in a pass that only uploads`() = runTest {
        // Given
        sources.add(SOURCE, ByteArray(10))
        database.attachmentDao().insertAttachments(listOf(testItem(ITEM_ID, MESSAGE_ID, TransferState.PREPARING, size = 10, sourceUri = SOURCE)))

        // When - the API 34+ upload job, with no preparation running in this process
        val result = runner().run(setOf(TransferPhase.UPLOAD))

        // Then
        assertEquals(TransferPassResult.Done, result)
        assertEquals(TransferState.PREPARING.name, itemState())
        assertEquals(emptyList<String>(), dispatched)
    }

    @Test
    fun `should transcode a video only in a pass that prepares, never in one that only uploads`() = runTest {
        // Given - a picked video, PREPARING
        sources.add(SOURCE, ByteArray(10), mediaType = "video/mp4")
        database.attachmentDao().insertAttachments(listOf(testItem(ITEM_ID, MESSAGE_ID, TransferState.PREPARING, size = 10, sourceUri = SOURCE).copy(kind = AttachmentKind.VIDEO.name, mediaType = "video/mp4", filename = null)))
        transcoder.probeAnswer = VideoProbeOutcome.Probed(VideoProbe(1_920, 1_080, 0, 5_000))

        // When - the API 34+ upload job (UserTransferJobService), with no preparation running in this process
        val uploadOnly = runner().run(setOf(TransferPhase.UPLOAD))

        // Then - nothing probed or transcoded inside the upload job
        assertEquals(TransferPassResult.Done, uploadOnly)
        assertEquals(emptyList<String>(), transcoder.probes)
        assertEquals(0, transcoder.transcodes.size)
        assertEquals(TransferState.PREPARING.name, itemState())

        // When - the preparation (PrepareService)
        val preparation = runner().run(setOf(TransferPhase.PREPARE))

        // Then
        assertEquals(TransferPassResult.Done, preparation)
        assertEquals(1, transcoder.transcodes.size)
        assertEquals(TransferState.ENCRYPTED.name, itemState())
        assertEquals(emptyList<String>(), dispatched)
    }

    @Test
    fun `should upload a voice note stored ENCRYPTED and send its descriptor without preparing it`() = runTest {
        // Given - a voice note as the send path stores it: encrypted when the recording stopped
        ciphertextFile(File(noBackupDir, "attachments"), LOCAL_FILE, NyxBlob.ciphertextSize(PADDED))
        database.attachmentDao().insertAttachments(
            listOf(
                testItem(ITEM_ID, MESSAGE_ID, TransferState.ENCRYPTED, size = PADDED - 300, paddedSize = PADDED, localFile = LOCAL_FILE, blobKey = ByteArray(32) { 1 }, digest = ByteArray(32) { 2 })
                    .copy(kind = AttachmentKind.VOICE.name, mediaType = "audio/mp4", filename = null, durationMs = 7_400),
            ),
        )
        grants.grant()
        uploads.putAnswers += BlobPutResult.Complete
        val phases = mutableListOf<TransferPhase>()

        // When - a pass that prepares and uploads
        val result = runner().run(setOf(TransferPhase.PREPARE, TransferPhase.UPLOAD)) { phases += it }

        // Then - the preparer was never even built, and the note went out
        assertEquals(TransferPassResult.Done, result)
        assertEquals(listOf(TransferPhase.UPLOAD), phases.distinct())
        assertTrue("ItemPreparer" !in resolved)
        assertEquals(TransferState.UPLOADED.name, itemState())
        assertEquals(listOf(MESSAGE_ID), dispatched)
    }

    @Test
    fun `should wait for the next connection before the descriptor when no socket is up`() = runTest {
        // Given - every item uploaded, the socket gone with the app in the background
        encryptedItem()
        grants.grant()
        uploads.putAnswers += BlobPutResult.Complete
        connected.value = false

        // When
        val result = runner().run(setOf(TransferPhase.UPLOAD))

        // Then - the upload finished, the descriptor waits, nothing dialed
        assertEquals(TransferPassResult.WaitForConnection, result)
        assertEquals(TransferState.UPLOADED.name, itemState())
        assertEquals(emptyList<String>(), dispatched)
        assertEquals(MessageStatus.SENDING.name, messageStatus())
    }

    @Test
    fun `should wait for the socket before the descriptor and send it in the same pass`() = runTest {
        // Given - every item uploaded while the socket is down; it authenticates 3 s after the pass starts waiting
        encryptedItem()
        grants.grant()
        uploads.putAnswers += BlobPutResult.Complete
        connected.value = false
        launch {
            waitedForSocket.await()
            delay(3_000)
            connected.value = true
        }

        // When
        val result = runner().run(setOf(TransferPhase.UPLOAD))

        // Then - no wait for a new connection event: the pass sent it itself, as soon as the socket was up
        assertEquals(TransferPassResult.Done, result)
        assertEquals(listOf(MESSAGE_ID), dispatched)
        assertEquals(MessageStatus.SENT.name, messageStatus())
        assertEquals(3_000L, testScheduler.currentTime)
    }

    @Test
    fun `should wait at most 10 seconds for the socket before the descriptor, then wait for the next connection`() = runTest {
        // Given
        encryptedItem()
        grants.grant()
        uploads.putAnswers += BlobPutResult.Complete
        connected.value = false

        // When
        val result = runner().run(setOf(TransferPhase.UPLOAD))

        // Then
        assertEquals(TransferPassResult.WaitForConnection, result)
        assertEquals(10_000L, testScheduler.currentTime)
        assertEquals(emptyList<String>(), dispatched)
        assertEquals(TransferState.UPLOADED.name, itemState())
    }

    @Test
    fun `should stop a pass that waits for the socket when the app locks`() = runTest {
        // Given - the descriptor waits for a socket that never comes
        encryptedItem()
        grants.grant()
        uploads.putAnswers += BlobPutResult.Complete
        connected.value = false
        val runner = runner()
        val pass = async { runner.run(setOf(TransferPhase.UPLOAD)) }
        waitedForSocket.await()
        runCurrent()

        // When
        runner.cancelRunning()

        // Then - the lock stopped it, well inside the wait, and sent nothing
        assertEquals(TransferPassResult.Stopped, pass.await())
        assertTrue(testScheduler.currentTime < 10_000L)
        assertEquals(emptyList<String>(), dispatched)
    }

    @Test
    fun `should retry a grant once at once when the connection was lost under it and the socket is up again`() = runTest {
        retriesOnceAfter(BlobControlFailure.NotSent(ControlResult.NotSent.Reason.NOT_CONNECTED))
    }

    @Test
    fun `should retry a grant once at once when the connection changed under it`() = runTest {
        retriesOnceAfter(BlobControlFailure.NotSent(ControlResult.NotSent.Reason.CONNECTION_CHANGED))
    }

    private suspend fun TestScope.retriesOnceAfter(failure: BlobControlFailure) {
        // Given - the first grant request met a connection that was gone, the next one a connection that is up
        encryptedItem()
        grants.fail(failure)
        grants.grant()
        uploads.putAnswers += BlobPutResult.Complete

        // When
        val result = runner().run(setOf(TransferPhase.UPLOAD))

        // Then - asked again straight away, with no back-off in between
        assertEquals(TransferPassResult.Done, result)
        assertEquals(2, grants.uploadRequests.size)
        assertEquals(emptyList<Long>(), sleeps)
        assertEquals(listOf(MESSAGE_ID), dispatched)
    }

    @Test
    fun `should wait for the next connection when the grant meets the same outcome a second time, after exactly two requests`() = runTest {
        // Given - blob-1 missing on the connection both times
        encryptedItem()
        repeat(2) { grants.fail(BlobControlFailure.FeatureMissing(permanent = false)) }

        // When
        val result = runner().run(setOf(TransferPhase.UPLOAD))

        // Then - one retry, then the pass parks; nothing failed, so the two-connection rule is left to the connections
        assertEquals(TransferPassResult.WaitForConnection, result)
        assertEquals(2, grants.uploadRequests.size)
        assertEquals(MessageStatus.SENDING.name, messageStatus())
        assertEquals(TransferState.ENCRYPTED.name, itemState())
    }

    @Test
    fun `should not retry a grant at once when the socket does not come back within the wait`() = runTest {
        // Given - the connection is gone and stays gone
        encryptedItem()
        grants.fail(BlobControlFailure.NotSent(ControlResult.NotSent.Reason.NOT_CONNECTED))
        connected.value = false

        // When
        val result = runner().run(setOf(TransferPhase.UPLOAD))

        // Then
        assertEquals(TransferPassResult.WaitForConnection, result)
        assertEquals(1, grants.uploadRequests.size)
        assertEquals(10_000L, testScheduler.currentTime)
    }

    @Test
    fun `should allow the immediate retry once per message in each run`() = runTest {
        // Given - two runs, each meeting the same outcome twice
        encryptedItem()
        val runner = runner()

        // When
        val results = List(2) {
            repeat(2) { grants.fail(BlobControlFailure.FeatureMissing(permanent = false)) }
            runner.run(setOf(TransferPhase.UPLOAD))
        }

        // Then - two requests in each
        assertEquals(listOf(TransferPassResult.WaitForConnection, TransferPassResult.WaitForConnection), results)
        assertEquals(4, grants.uploadRequests.size)
    }

    @Test
    fun `should not count a pass that ends waiting for the socket as a stalled one`() = runTest {
        // Given
        encryptedItem()
        val runner = runner()

        // When - more passes than a message may stall, each ending in a wait for the next connection
        repeat(TransferRunner.MAX_STALLED_PASSES + 2) {
            repeat(2) { grants.fail(BlobControlFailure.FeatureMissing(permanent = false)) }
            assertEquals(TransferPassResult.WaitForConnection, runner.run(setOf(TransferPhase.UPLOAD)))
        }

        // Then - still sending, and the stall count never moved: its first read says one
        assertEquals(MessageStatus.SENDING.name, messageStatus())
        assertEquals(1, failures.stalled(MESSAGE_ID))
    }

    // failures

    @Test
    fun `should retry a rate limit of 60 seconds or less inside the pass, after its wait`() = runTest {
        // Given
        encryptedItem()
        grants.fail(BlobControlFailure.Refused(NackCode.RATE_LIMITED, retryAfterSeconds = 30))
        grants.grant()
        uploads.putAnswers += BlobPutResult.Complete

        // When
        val result = runner().run(setOf(TransferPhase.UPLOAD))

        // Then - a fresh request after 30 s, and the message goes out
        assertEquals(TransferPassResult.Done, result)
        assertEquals(listOf(30_000L), sleeps)
        assertEquals(2, grants.uploadRequests.size)
        assertEquals(listOf(MESSAGE_ID), dispatched)
    }

    @Test
    fun `should fail the message and its items for good on a rate limit above 60 seconds, keeping the wait`() = runTest {
        // Given
        encryptedItem()
        grants.fail(BlobControlFailure.Refused(NackCode.RATE_LIMITED, retryAfterSeconds = 86_400))

        // When
        val result = runner().run(setOf(TransferPhase.UPLOAD))

        // Then
        assertEquals(TransferPassResult.Done, result)
        assertEquals(MessageStatus.FAILED.name, messageStatus())
        assertEquals(TransferState.FAILED.name, itemState())
        assertEquals(TransferFailure(SendFailure.DAILY_LIMIT, 86_400), failures.of(MESSAGE_ID))
        assertEquals(emptyList<String>(), dispatched)
        assertEquals(emptyList<Long>(), sleeps)
    }

    @Test
    fun `should fail the message once blob-1 was missing on two connections in a row`() = runTest {
        // Given
        encryptedItem()
        grants.fail(BlobControlFailure.FeatureMissing(permanent = true))

        // When
        runner().run(setOf(TransferPhase.UPLOAD))

        // Then
        assertEquals(MessageStatus.FAILED.name, messageStatus())
        assertEquals(TransferState.FAILED.name, itemState())
        assertEquals(SendFailure.ATTACHMENTS_UNAVAILABLE, failures.of(MESSAGE_ID)?.reason)
    }

    @Test
    fun `should wait for the next connection, failing nothing, while blob-1 is missing on this one`() = runTest {
        // Given - the one immediate retry meets it again
        encryptedItem()
        repeat(2) { grants.fail(BlobControlFailure.FeatureMissing(permanent = false)) }

        // When
        val result = runner().run(setOf(TransferPhase.UPLOAD))

        // Then
        assertEquals(TransferPassResult.WaitForConnection, result)
        assertEquals(MessageStatus.SENDING.name, messageStatus())
        assertEquals(TransferState.ENCRYPTED.name, itemState())
    }

    @Test
    fun `should leave a message a receipt or a cancel moved alone when its item fails`() = runTest {
        // Given - the row left SENDING while the request was out
        encryptedItem()
        grants.fail(BlobControlFailure.Refused(NackCode.INVALID, retryAfterSeconds = null))
        database.messageDao().transitionStatus(MESSAGE_ID, listOf(MessageStatus.SENDING.name), MessageStatus.DELIVERED.name)

        // When
        runner().run(setOf(TransferPhase.UPLOAD))

        // Then - the compare-and-set found no SENDING row
        assertEquals(MessageStatus.DELIVERED.name, messageStatus())
    }

    @Test
    fun `should send no further chunk for an item a permanent failure moved while its upload was out`() = runTest {
        // Given - a two-chunk upload, and the message failing for good while the first chunk is
        // out, as when another of its items fails to prepare
        encryptedItem(paddedSize = 10 * MIB)
        grants.grant()
        uploads.onPut = { if (uploads.calls.size == 1) store.failMessage(MESSAGE_ID) }
        uploads.putAnswers += BlobPutResult.Incomplete(8 * MIB)
        uploads.putAnswers += BlobPutResult.Complete

        // When
        val result = runner().run(setOf(TransferPhase.UPLOAD))

        // Then - the late 308 brought nothing back, and the rest never went up
        assertEquals(TransferPassResult.Done, result)
        assertEquals(listOf(0L to 8 * MIB), uploads.calls)
        assertEquals(TransferState.FAILED.name, itemState())
        assertEquals(0L, database.attachmentDao().getAttachment(ITEM_ID)!!.transferredBytes)
        assertEquals(MessageStatus.FAILED.name, messageStatus())
        assertEquals(emptyList<String>(), dispatched)
    }

    @Test
    fun `should go on with the next message when one keeps failing for now, then ask for the back-off`() = runTest {
        // Given - the oldest message's grant keeps failing; a newer one could go
        encryptedItem()
        secondEncryptedMessage()
        repeat(5) { grants.fail(BlobControlFailure.Refused(NackCode.UNAVAILABLE, retryAfterSeconds = null)) }
        grants.grant(blobId = "iy7Z1u_E9jHEhjwiMU7tpg")
        uploads.putAnswers += BlobPutResult.Complete

        // When
        val result = runner().run(setOf(TransferPhase.UPLOAD))

        // Then - the newer one went out; the oldest waits for the job's back-off, nothing failed
        assertTrue(result is TransferPassResult.Retry)
        assertEquals(listOf(SECOND_MESSAGE_ID), dispatched)
        assertEquals(MessageStatus.SENDING.name, messageStatus())
        assertEquals(TransferState.ENCRYPTED.name, itemState())
    }

    @Test
    fun `should keep a step that throws what nobody expected to its own message`() = runTest {
        // Given - every grant request of the oldest message throws
        encryptedItem()
        secondEncryptedMessage()
        grants.onRequest = { index -> if (index < 5) throw IllegalStateException("a bug") }
        grants.grant(blobId = "iy7Z1u_E9jHEhjwiMU7tpg")
        uploads.putAnswers += BlobPutResult.Complete

        // When
        val result = runner().run(setOf(TransferPhase.UPLOAD))

        // Then - tried again a few times, then left for the back-off; the next message still went
        assertTrue(result is TransferPassResult.Retry)
        assertEquals(6, grants.uploadRequests.size)
        assertEquals(listOf(SECOND_MESSAGE_ID), dispatched)
        assertEquals(MessageStatus.SENDING.name, messageStatus())
    }

    @Test
    fun `should ask again for a preparation that spends its tries in a pass that only prepares, and fail it once its passes stall`() = runTest {
        // Given - a pick the provider keeps failing to read, as a cloud-backed photo that cannot be fetched
        sources.add(SOURCE, ByteArray(10))
        sources.onOpen = { _, _ -> throw IOException("provider failed") }
        database.attachmentDao().insertAttachments(listOf(testItem(ITEM_ID, MESSAGE_ID, TransferState.PREPARING, size = 10, sourceUri = SOURCE)))
        val runner = runner()

        // When - the API 34+ preparation service's passes, each run again by the next connection
        val first = runner.run(setOf(TransferPhase.PREPARE))

        // Then - the first pass asks for another try (PrepareService then reschedules), still preparing
        assertTrue(first is TransferPassResult.Retry)
        assertEquals(TransferState.PREPARING.name, itemState())

        // When - the stalled passes run out
        repeat(TransferRunner.MAX_STALLED_PASSES - 1) { runner.run(setOf(TransferPhase.PREPARE)) }

        // Then - Not sent, with Retry for the user, not "Preparing" for good
        assertEquals(MessageStatus.FAILED.name, messageStatus())
        assertEquals(TransferState.FAILED.name, itemState())
        assertEquals(SendFailure.RETRIES_SPENT, failures.of(MESSAGE_ID)?.reason)
    }

    @Test
    fun `should count the stalls of a preparation while the network is not ready, since it uses none`() = runTest {
        sources.add(SOURCE, ByteArray(10))
        sources.onOpen = { _, _ -> throw IOException("provider failed") }
        database.attachmentDao().insertAttachments(listOf(testItem(ITEM_ID, MESSAGE_ID, TransferState.PREPARING, size = 10, sourceUri = SOURCE)))
        val runner = runner(networkReady = { false })

        repeat(TransferRunner.MAX_STALLED_PASSES) { runner.run(setOf(TransferPhase.PREPARE)) }

        assertEquals(MessageStatus.FAILED.name, messageStatus())
    }

    @Test
    fun `should leave a message whose preparation spends its tries to the job's back-off where one runs the pass again`() = runTest {
        // Given
        sources.add(SOURCE, ByteArray(10))
        sources.onOpen = { _, _ -> throw IOException("provider failed") }
        database.attachmentDao().insertAttachments(listOf(testItem(ITEM_ID, MESSAGE_ID, TransferState.PREPARING, size = 10, sourceUri = SOURCE)))

        // When - a pass of both phases, under a job with a back-off of its own
        val result = runner().run(setOf(TransferPhase.PREPARE, TransferPhase.UPLOAD))

        // Then
        assertTrue(result is TransferPassResult.Retry)
        assertEquals(MessageStatus.SENDING.name, messageStatus())
        assertEquals(TransferState.PREPARING.name, itemState())
    }

    @Test
    fun `should fail an item whose provider throws something other than an IO error, and send the next message`() = runTest {
        // Given - a document the provider cannot open, as one that is online only
        sources.add(SOURCE, ByteArray(10))
        sources.onOpen = { _, _ -> throw IllegalStateException("online only") }
        database.attachmentDao().insertAttachments(listOf(testItem(ITEM_ID, MESSAGE_ID, TransferState.PREPARING, size = 10, sourceUri = SOURCE)))
        secondEncryptedMessage()
        grants.grant()
        uploads.putAnswers += BlobPutResult.Complete

        // When
        val result = runner().run(setOf(TransferPhase.PREPARE, TransferPhase.UPLOAD))

        // Then - failed for good at once, not retried for the life of the install
        assertEquals(TransferPassResult.Done, result)
        assertEquals(MessageStatus.FAILED.name, messageStatus())
        assertEquals(SendFailure.PREPARE_FAILED, failures.of(MESSAGE_ID)?.reason)
        assertEquals(listOf(SECOND_MESSAGE_ID), dispatched)
        assertEquals(emptyList<Long>(), sleeps)
    }

    @Test
    fun `should fail a message for good once its tries were spent in five passes in a row without getting anywhere`() = runTest {
        // Given
        encryptedItem()
        val runner = runner()

        // When - every pass spends its tries on the grant
        val results = List(TransferRunner.MAX_STALLED_PASSES) {
            repeat(5) { grants.fail(BlobControlFailure.Refused(NackCode.UNAVAILABLE, retryAfterSeconds = null)) }
            runner.run(setOf(TransferPhase.UPLOAD)) to messageStatus()
        }

        // Then - the job's back-off for the first four, then FAILED, with Retry for the user
        assertTrue(results.dropLast(1).all { (result, status) -> result is TransferPassResult.Retry && status == MessageStatus.SENDING.name })
        assertEquals(TransferPassResult.Done to MessageStatus.FAILED.name, results.last())
        assertEquals(TransferState.FAILED.name, itemState())
        assertEquals(SendFailure.RETRIES_SPENT, failures.of(MESSAGE_ID)?.reason)
    }

    @Test
    fun `should start the count of stalled passes again after a pass that got the message further`() = runTest {
        // Given - four passes that got nowhere
        encryptedItem()
        val runner = runner()
        repeat(TransferRunner.MAX_STALLED_PASSES - 1) {
            repeat(5) { grants.fail(BlobControlFailure.Refused(NackCode.UNAVAILABLE, retryAfterSeconds = null)) }
            runner.run(setOf(TransferPhase.UPLOAD))
        }

        // When - a pass gets a grant, and then the host keeps failing
        grants.grant()
        uploads.putAnswers += BlobPutResult.Failed(BlobHttpFailure.Network)
        repeat(4) { uploads.queryAnswers += BlobPutResult.Failed(BlobHttpFailure.Network) }
        val further = runner.run(setOf(TransferPhase.UPLOAD))
        // ...and one more gets nowhere
        repeat(5) { uploads.queryAnswers += BlobPutResult.Failed(BlobHttpFailure.Network) }
        val after = runner.run(setOf(TransferPhase.UPLOAD))

        // Then - still sending: the grant stored it further along
        assertTrue(further is TransferPassResult.Retry)
        assertTrue(after is TransferPassResult.Retry)
        assertEquals(MessageStatus.SENDING.name, messageStatus())
        assertEquals(TransferState.UPLOADING.name, itemState())
    }

    @Test
    fun `should checkpoint for the job's back-off once the retries of a pass are spent`() = runTest {
        // Given - the backend keeps failing
        encryptedItem()
        repeat(10) { grants.fail(BlobControlFailure.Refused(NackCode.UNAVAILABLE, retryAfterSeconds = null)) }

        // When
        val result = runner().run(setOf(TransferPhase.UPLOAD))

        // Then - a few backed-off tries in the pass, then the job's own back-off; nothing failed
        assertTrue(result is TransferPassResult.Retry)
        assertTrue("backed off ${sleeps.size} times", sleeps.size in 1..5)
        assertEquals(sleeps, sleeps.sorted())
        assertEquals(MessageStatus.SENDING.name, messageStatus())
        assertEquals(TransferState.ENCRYPTED.name, itemState())
    }

    // stopping

    @Test
    fun `should stop a pass in flight when cancelled, keeping what is stored`() = runTest {
        // Given - an upload whose PUT hangs
        encryptedItem()
        grants.grant()
        val putStarted = CompletableDeferred<Unit>()
        uploads.onPut = {
            putStarted.complete(Unit)
            CompletableDeferred<Unit>().await()
        }
        val runner = runner()
        val pass = async { runner.run(setOf(TransferPhase.UPLOAD)) }
        putStarted.await()

        // When - the app lock
        runner.cancelRunning()

        // Then - stopped, the grant kept for the resume after the PIN
        assertEquals(TransferPassResult.Stopped, pass.await())
        assertEquals(TransferState.UPLOADING.name, itemState())
        assertEquals(MessageStatus.SENDING.name, messageStatus())
    }

    @Test
    fun `should take work offered while it runs before it ends`() = runTest {
        // Given - a pass busy uploading one message
        encryptedItem()
        grants.grant()
        uploads.putAnswers += BlobPutResult.Complete
        val gate = CompletableDeferred<Unit>()
        val putStarted = CompletableDeferred<Unit>()
        uploads.onPut = {
            putStarted.complete(Unit)
            gate.await()
        }
        val runner = runner()
        val pass = async { runner.run(setOf(TransferPhase.UPLOAD)) }
        putStarted.await()

        // When - a second message is offered
        assertEquals(false, runner.offerWork(TransferPhase.PREPARE))
        val taken = runner.offerWork(TransferPhase.UPLOAD)
        database.messageDao().insertMessage(testMessage("message-2", timestamp = 2_000))
        ciphertextFile(File(noBackupDir, "attachments"), "second.nyxb", NyxBlob.ciphertextSize(PADDED))
        database.attachmentDao().insertAttachments(
            listOf(
                testItem("item-2", "message-2", TransferState.ENCRYPTED, paddedSize = PADDED, localFile = "second.nyxb", blobKey = ByteArray(32), digest = ByteArray(32)),
            ),
        )
        grants.grant(blobId = "iy7Z1u_E9jHEhjwiMU7tpg")
        uploads.putAnswers += BlobPutResult.Complete
        gate.complete(Unit)

        // Then - the same pass went over the queue again
        assertTrue(taken)
        assertEquals(TransferPassResult.Done, pass.await())
        assertEquals(listOf(MESSAGE_ID, "message-2"), dispatched)
        assertEquals(false, runner.offerWork(TransferPhase.UPLOAD))
    }

    // the download pass

    private val sealed = sealObject(ByteArray(70_000) { (it % 13).toByte() })

    /** A received message whose one item is `DOWNLOADING`, and tapped when [tap]. */
    private suspend fun downloadingItem(itemId: String = "received-item", messageId: String = "received-1", tap: Boolean = true): String {
        database.messageDao().insertMessage(testReceivedMessage(messageId))
        database.attachmentDao().insertAttachments(listOf(testReceivedItem(itemId, messageId, TransferState.DOWNLOADING, sealed, blobId = itemId.padEnd(22, 'C'))))
        if (tap) tapped.add(itemId)
        return itemId
    }

    private suspend fun stateOf(itemId: String) = database.attachmentDao().getAttachment(itemId)!!.transferState

    @Test
    fun `should download the tapped items in a download pass, under the download notification`() = runTest {
        // Given
        val item = downloadingItem()
        grants.grantDownload(sealed.ciphertextSize)
        downloads.serve(sealed.bytes)
        val phases = mutableListOf<TransferPhase>()

        // When
        val result = runner().run(setOf(TransferPhase.DOWNLOAD)) { phases += it }

        // Then - and nothing of the sender's side was built for it
        assertEquals(TransferPassResult.Done, result)
        assertEquals(TransferState.AVAILABLE.name, stateOf(item))
        assertEquals(listOf(TransferPhase.DOWNLOAD), phases)
        assertTrue("built $resolved", "ItemPreparer" !in resolved && "ItemUploader" !in resolved && "AttachmentDispatch" !in resolved)
    }

    @Test
    fun `should leave a download nobody tapped to the automatic downloads`() = runTest {
        // Given - started automatically, paused when the app left the foreground
        val item = downloadingItem(tap = false)

        // When
        val result = runner().run(setOf(TransferPhase.DOWNLOAD))

        // Then
        assertEquals(TransferPassResult.Done, result)
        assertEquals(TransferState.DOWNLOADING.name, stateOf(item))
        assertEquals(0, grants.downloadRequests.size)
    }

    @Test
    fun `should touch no storage in a download pass when the session is not usable`() = runTest {
        // Given
        downloadingItem()
        usable = false

        // When
        val result = runner().run(setOf(TransferPhase.DOWNLOAD))

        // Then
        assertEquals(TransferPassResult.NoSession, result)
        assertEquals(emptyList<String>(), resolved)
    }

    @Test
    fun `should never dial for a grant, and wait for the next connection instead`() = runTest {
        // Given - no socket, so the grant is not sent
        val item = downloadingItem()
        connected.value = false
        grants.failDownload(BlobControlFailure.NotSent(com.nyx.nyxchat.domain.websocket.model.ControlResult.NotSent.Reason.NOT_CONNECTED))

        // When
        val result = runner().run(setOf(TransferPhase.DOWNLOAD))

        // Then - the job checkpoints, the item keeps waiting, and nothing opened a socket
        assertEquals(TransferPassResult.WaitForConnection, result)
        assertEquals(TransferState.DOWNLOADING.name, stateOf(item))
        org.mockito.kotlin.verify(webSocketRepository, org.mockito.kotlin.never()).connect()
        org.mockito.kotlin.verify(webSocketRepository, org.mockito.kotlin.never()).awaitConnected(org.mockito.kotlin.any())
    }

    @Test
    fun `should retry a transient failure inside the pass, then ask for the job's back-off`() = runTest {
        // Given - the host keeps failing
        val item = downloadingItem()
        repeat(5) {
            grants.grantDownload(sealed.ciphertextSize)
            downloads.fail(BlobHttpFailure.Status(503, 7))
        }

        // When
        val result = runner().run(setOf(TransferPhase.DOWNLOAD))

        // Then
        assertTrue(result is TransferPassResult.Retry)
        assertEquals(TransferState.DOWNLOADING.name, stateOf(item))
        assertTrue(sleeps.isNotEmpty())
    }

    @Test
    fun `should forget a tap once its item is settled`() = runTest {
        // Given - a blob the mediator no longer has
        val item = downloadingItem()
        grants.failDownload(BlobControlFailure.Refused(NackCode.GONE, null))

        // When
        runner().run(setOf(TransferPhase.DOWNLOAD))

        // Then
        assertEquals(TransferState.EXPIRED.name, stateOf(item))
        assertTrue(item !in tapped)
    }

    @Test
    fun `should stop a download pass in flight at the lock, keeping what landed`() = runTest {
        // Given - a GET that hangs after part of the object landed
        val item = downloadingItem()
        grants.grantDownload(sealed.ciphertextSize)
        val landed = CompletableDeferred<Unit>()
        downloads.answers += { _, sink ->
            sink.write(sealed.bytes, 0, 1_000)
            landed.complete(Unit)
            CompletableDeferred<Unit>().await()
            BlobGetResult.Received(1_000)
        }
        val runner = runner()
        val pass = async { runner.run(setOf(TransferPhase.DOWNLOAD)) }
        landed.await()

        // When
        runner.cancelRunning()

        // Then - the item resumes after the PIN
        assertEquals(TransferPassResult.Stopped, pass.await())
        assertEquals(TransferState.DOWNLOADING.name, stateOf(item))
        assertTrue(item in tapped)
    }
}
