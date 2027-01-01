package com.nyx.nyxchat.desktop.ports

import com.nyx.nyxchat.domain.tor.model.PrivacyLevel
import com.nyx.nyxchat.domain.tor.repository.MediatorRouteRepository
import com.nyx.nyxchat.domain.whistle.ChatSpacing
import com.nyx.nyxchat.data.attachments.transfer.DialTurns
import com.nyx.nyxchat.data.attachments.AttachmentFileStore
import com.nyx.nyxchat.data.attachments.AttachmentSources
import com.nyx.nyxchat.data.attachments.control.BlobControlResult
import com.nyx.nyxchat.data.attachments.control.BlobDownloadGrant
import com.nyx.nyxchat.data.attachments.control.BlobGrants
import com.nyx.nyxchat.data.attachments.control.BlobUploadGrant
import com.nyx.nyxchat.data.attachments.crypto.BlobBuckets
import com.nyx.nyxchat.data.attachments.crypto.BlobCipher
import com.nyx.nyxchat.data.attachments.crypto.NyxBlob
import com.nyx.nyxchat.data.attachments.transfer.AttachmentDispatch
import com.nyx.nyxchat.data.attachments.transfer.AutoDownloadCounts
import com.nyx.nyxchat.data.attachments.transfer.AutoDownloadPolicy
import com.nyx.nyxchat.data.attachments.transfer.AutoDownloads
import com.nyx.nyxchat.data.attachments.transfer.BlobDownloads
import com.nyx.nyxchat.data.attachments.transfer.BlobGetResult
import com.nyx.nyxchat.data.attachments.transfer.BlobPutResult
import com.nyx.nyxchat.data.attachments.transfer.BlobTarget
import com.nyx.nyxchat.data.attachments.transfer.BlobTransport
import com.nyx.nyxchat.data.attachments.transfer.BlobUploads
import com.nyx.nyxchat.data.attachments.transfer.DownloadStore
import com.nyx.nyxchat.data.attachments.transfer.ItemDownloader
import com.nyx.nyxchat.data.attachments.transfer.ItemUploader
import com.nyx.nyxchat.data.attachments.transfer.TappedDownloads
import com.nyx.nyxchat.data.attachments.transfer.TransferFailures
import com.nyx.nyxchat.data.attachments.transfer.TransferJob
import com.nyx.nyxchat.data.attachments.transfer.TransferManager
import com.nyx.nyxchat.data.attachments.transfer.TransferRunner
import com.nyx.nyxchat.data.attachments.transfer.TransferStore
import com.nyx.nyxchat.data.attachments.transfer.WhistleBlobDeletes
import com.nyx.nyxchat.data.attachments.transfer.WhistleBlobLanes
import com.nyx.nyxchat.data.attachments.transfer.WhistleTransferDriver
import com.nyx.nyxchat.data.local.DesktopTransactionRunner
import com.nyx.nyxchat.data.local.database.AppDatabase
import com.nyx.nyxchat.data.local.database.entity.AttachmentEntity
import com.nyx.nyxchat.data.local.database.entity.ConversationEntity
import com.nyx.nyxchat.data.local.database.entity.MessageEntity
import com.nyx.nyxchat.data.local.openDesktopDatabase
import com.nyx.nyxchat.data.local.preferences.AutoDownloadPreferences
import com.nyx.nyxchat.data.repository.AutoDownloadSettingsRepositoryImpl
import com.nyx.nyxchat.data.security.MonotonicClock
import com.nyx.nyxchat.data.tor.MediatorRouteStore
import com.nyx.nyxchat.data.tor.TorController
import com.nyx.nyxchat.data.whistle.MailboxLinks
import com.nyx.nyxchat.desktop.network.DesktopNetwork
import com.nyx.nyxchat.desktop.security.DesktopAppDirs
import com.nyx.nyxchat.desktop.shell.InProcessBackgroundWork
import com.nyx.nyxchat.desktop.shell.WindowFocus
import com.nyx.nyxchat.domain.attachment.model.TransferState
import com.nyx.nyxchat.domain.attachment.repository.WhistleAttachmentsRepository
import com.nyx.nyxchat.domain.message.AppVisibility
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.model.Message
import com.nyx.nyxchat.domain.model.MessageStatus
import com.nyx.nyxchat.domain.model.MessageType
import com.nyx.nyxchat.domain.repository.WebSocketRepository
import com.nyx.nyxchat.domain.whistle.MailboxHold
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.mockito.kotlin.any
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.stub
import org.mockito.kotlin.whenever
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.OutputStream
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.random.Random
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The shared transfer engine under the desktop's own scheduler and download conditions, over a real database and a fake blob client. */
class DesktopTransfersTest {
    private lateinit var root: File
    private lateinit var database: AppDatabase
    private lateinit var scope: CoroutineScope
    private lateinit var manager: TransferManager
    private lateinit var autoDownloads: AutoDownloads
    private lateinit var files: AttachmentFileStore
    private val focus = WindowFocus()
    private val grants = FakeGrants()
    private val uploads = FakeUploads()
    private val downloads = FakeDownloads()
    private val dispatched = CopyOnWriteArrayList<String>()

    @BeforeTest
    fun setUp() = runBlocking {
        root = Files.createTempDirectory("nyx-transfers").toFile()
        database = openDesktopDatabase(File(root, "nyx.db"), ByteArray(32) { (it + 1).toByte() })
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        files = AttachmentFileStore(DesktopAppDirs(root), dagger.Lazy { database.attachmentDao() }, Dispatchers.IO)
        database.conversationDao().insertConversation(
            ConversationEntity(id = CONVERSATION, displayName = null, participants = "[]", timestamp = 0, type = ConversationType.DIRECT.name, status = ConversationStatus.ACTIVE.name),
        )

        val transactions = DesktopTransactionRunner(database)
        val store = TransferStore(database.attachmentDao(), database.messageDao(), transactions)
        val downloadStore = DownloadStore(database.attachmentDao(), database.messageDao(), database.conversationDao(), transactions)
        val tapped = TappedDownloads()
        val failures = TransferFailures()
        val usable = { true }
        val sockets = mock<WebSocketRepository>()
        whenever(sockets.isConnected).thenReturn(MutableStateFlow(true))
        sockets.stub { onBlocking { awaitConnected(any()) } doReturn true }
        val whistleLanes = mock<WhistleBlobLanes>()
        val monotonic = object : MonotonicClock {
            override fun elapsedRealtimeMs(): Long = System.nanoTime() / 1_000_000

            override fun bootCount(): Int = MonotonicClock.UNKNOWN_BOOT_COUNT
        }
        val downloader = ItemDownloader(downloadStore, grants, downloads, files, usable, Dispatchers.IO, BlobCipher(), whistleLanes, monotonic)
        val uploader = ItemUploader(store, grants, uploads, files, usable, mock<WhistleAttachmentsRepository>(), whistleLanes)
        val runner = TransferRunner(
            usable,
            dagger.Lazy { store },
            dagger.Lazy { error("nothing here needs preparing") },
            dagger.Lazy { uploader },
            dagger.Lazy {
                object : AttachmentDispatch {
                    override suspend fun dispatchUploaded(messageId: String): Message? = null.also { dispatched += messageId }

                    override suspend fun awaitsPeer(messageId: String): Boolean = false
                }
            },
            dagger.Lazy { sockets },
            dagger.Lazy { downloadStore },
            dagger.Lazy { downloader },
            tapped,
            failures,
            mock<MediatorRouteStore>(),
            mock<TorController>(),
            dagger.Lazy { DialTurns(ChatSpacing.None) },
        )
        val network = DesktopNetwork(scope, { setOf("en0") }, emptyFlow(), { }, 50)
        val conditions = DesktopDownloadConditions(focus, network, scope)
        val visibility = object : AppVisibility {
            override fun isVisible(): Boolean = focus.active

            override val starts = emptyFlow<Unit>()

            override val stops = emptyFlow<Unit>()
        }
        val settings = AutoDownloadSettingsRepositoryImpl(MemoryPreferences(), Dispatchers.IO)
        autoDownloads = AutoDownloads(usable, dagger.Lazy { downloadStore }, dagger.Lazy { downloader }, AutoDownloadPolicy(settings, AutoDownloadCounts(MemoryPreferences(), Dispatchers.IO)), tapped, conditions, sockets, scope, { null }, MailboxHold.None, dagger.Lazy { mock<MailboxLinks> { on { authentications } doReturn MutableSharedFlow() } })
        lateinit var transfers: TransferManager
        val scheduler = DesktopTransferScheduler(
            InProcessBackgroundWork(scope),
            dagger.Lazy { TransferJob(usable, dagger.Lazy { runner }, dagger.Lazy { transfers }, dagger.Lazy { store }) },
            dagger.Lazy { transfers },
        )
        transfers = TransferManager(
            scheduler,
            dagger.Lazy { runner },
            dagger.Lazy { store },
            dagger.Lazy { downloadStore },
            dagger.Lazy { autoDownloads },
            tapped,
            dagger.Lazy { grants },
            dagger.Lazy { mock<WhistleBlobDeletes>() },
            files,
            NoExports(),
            mock<AttachmentSources>(),
            failures,
            usable,
            sockets,
            visibility,
            scope,
            dagger.Lazy { mock<WhistleTransferDriver>() },
            dagger.Lazy { whistleLanes },
            mock<MediatorRouteRepository> { on { privacyLevel } doReturn MutableStateFlow(PrivacyLevel.STANDARD) },
            { false },
        )
        manager = transfers
    }

    @AfterTest
    fun tearDown() {
        scope.cancel()
        database.close()
        root.deleteRecursively()
    }

    @Test
    fun aQueuedSendIsUploadedAndDispatched() = runBlocking {
        // Given - an encrypted item of a message that is sending, and a relay that takes it
        val padded = BlobBuckets.pad(1_000)
        database.messageDao().insertMessage(message("sent", MessageStatus.SENDING, sender = "did:peer:2.Ez6LSour"))
        File(File(root, "no-backup/attachments"), "a.nyxb").apply { parentFile!!.mkdirs() }.writeBytes(Random(1).nextBytes(NyxBlob.ciphertextSize(padded).toInt()))
        database.attachmentDao().insertAttachments(listOf(item("sent-item", "sent", TransferState.ENCRYPTED, paddedSize = padded, localFile = "a.nyxb", key = ByteArray(32), digest = ByteArray(32))))
        grants.uploads += BlobControlResult.Success(BlobUploadGrant("0m2JeFP9JgrI1NtrYYWwSg", target(), validForSeconds = 518_400, retentionDays = 30))
        uploads.puts += BlobPutResult.Complete

        // When
        manager.enqueueSend("sent")

        // Then
        waitFor { dispatched.isNotEmpty() }
        assertEquals(TransferState.UPLOADED.name, database.attachmentDao().getAttachment("sent-item")?.transferState)
        assertEquals(1, uploads.lengths.size)
        assertEquals(listOf("sent"), dispatched)
    }

    @Test
    fun anIncomingDescriptorDownloadsOnceTheWindowHasFocusAndTheNetworkIsUp() = runBlocking {
        // Given - a received voice note, the PIN's reschedule done, and the window not focused
        val sealed = seal(Random(7).nextBytes(20_000))
        database.messageDao().insertMessage(message("received", MessageStatus.DELIVERED, sender = "did:peer:2.Ez6LSpeer"))
        database.attachmentDao().insertAttachments(
            listOf(item("received-item", "received", TransferState.REMOTE, kind = "VOICE", paddedSize = sealed.paddedSize, key = sealed.key, digest = sealed.digest, size = sealed.size, blobId = "0m2JeFP9JgrI1NtrYYWwSg")),
        )
        grants.downloads += BlobControlResult.Success(BlobDownloadGrant("0m2JeFP9JgrI1NtrYYWwSg", target(), sealed.bytes.size.toLong(), validForSeconds = 120, expiresInSeconds = 2_505_600))
        downloads.objects += sealed.bytes
        manager.rescheduleAfterPin()

        // When - its descriptor is stored
        manager.onDescriptorStored("received")
        delay(300)

        // Then - nothing moves while the window has no focus
        assertEquals(TransferState.REMOTE.name, database.attachmentDao().getAttachment("received-item")?.transferState)

        // When
        focus.active = true

        // Then
        waitFor { database.attachmentDao().getAttachment("received-item")?.transferState == TransferState.AVAILABLE.name }
        assertTrue(downloads.objects.isEmpty())
    }

    private suspend fun waitFor(condition: suspend () -> Boolean) = withTimeout(20_000) {
        while (!condition()) delay(50)
    }

    private fun target() = BlobTarget.Relay("Zq3k_9LmNoPqRsTuVwXy12", "ls4mZPN6trddg7k7TcC_39Rly5d0VH5zWJ1BNJo8lEo")

    private fun message(id: String, status: MessageStatus, sender: String) = MessageEntity(
        id = id,
        wireId = id,
        conversationId = CONVERSATION,
        senderId = sender,
        content = "",
        timestamp = 1_000,
        status = status.name,
        type = MessageType.FILE.name,
    )

    private fun item(
        id: String,
        messageId: String,
        state: TransferState,
        kind: String = "FILE",
        size: Long = 0,
        paddedSize: Long,
        localFile: String? = null,
        blobId: String? = null,
        key: ByteArray,
        digest: ByteArray,
    ) = AttachmentEntity(
        id = id,
        messageId = messageId,
        conversationId = CONVERSATION,
        messageTimestamp = 1_000,
        itemIndex = 0,
        kind = kind,
        mediaType = "application/octet-stream",
        size = size,
        paddedSize = paddedSize,
        blobId = blobId,
        blobKey = key,
        digest = digest,
        localFile = localFile,
        transferState = state.name,
    )

    private class Sealed(val bytes: ByteArray, val key: ByteArray, val size: Long, val paddedSize: Long, val digest: ByteArray)

    private fun seal(content: ByteArray): Sealed {
        val key = ByteArray(32) { 9 }
        val output = ByteArrayOutputStream()
        val sealed = BlobCipher().encrypt(ByteArrayInputStream(content), output, key, content.size.toLong(), BlobBuckets.pad(content.size.toLong()))
        return Sealed(output.toByteArray(), key, content.size.toLong(), sealed.paddedSize, sealed.digest)
    }

    private class FakeGrants : BlobGrants {
        val uploads = ArrayDeque<BlobControlResult<BlobUploadGrant>>()
        val downloads = ArrayDeque<BlobControlResult<BlobDownloadGrant>>()

        override suspend fun requestUpload(ciphertextSize: Long, transports: List<BlobTransport>) = uploads.removeFirst()

        override suspend fun requestDownload(blobId: String, ciphertextSize: Long, transports: List<BlobTransport>) = downloads.removeFirst()

        override suspend fun delete(blobId: String): BlobControlResult<Unit> = BlobControlResult.Success(Unit)
    }

    private class FakeUploads : BlobUploads {
        val puts = ArrayDeque<BlobPutResult>()
        val lengths = mutableListOf<Long>()

        override suspend fun put(target: BlobTarget, ciphertextSize: Long, file: File, offset: Long, length: Long): BlobPutResult {
            lengths += length
            return puts.removeFirst()
        }

        override suspend fun queryUpload(target: BlobTarget, ciphertextSize: Long): BlobPutResult = BlobPutResult.Incomplete(0)
    }

    private class FakeDownloads : BlobDownloads {
        val objects = ArrayDeque<ByteArray>()

        override suspend fun get(target: BlobTarget, blobId: String, ciphertextSize: Long, offset: Long, sink: OutputStream): BlobGetResult {
            val bytes = objects.removeFirst()
            sink.write(bytes, offset.toInt(), bytes.size - offset.toInt())
            return BlobGetResult.Received(bytes.size - offset)
        }
    }

    private class MemoryPreferences : AutoDownloadPreferences {
        private val values = mutableMapOf<String, String>()

        override fun getString(key: String): String? = values[key]

        override fun putString(key: String, value: String) {
            values[key] = value
        }
    }

    private companion object {
        const val CONVERSATION = "conversation-1"
    }
}
