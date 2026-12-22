package com.nyx.nyxchat.data.attachments.transfer

import androidx.room.withTransaction
import com.nyx.nyxchat.data.attachments.AttachmentSources
import com.nyx.nyxchat.data.attachments.SourceDescription
import com.nyx.nyxchat.data.attachments.SourceGoneException
import com.nyx.nyxchat.data.attachments.control.BlobControlFailure
import com.nyx.nyxchat.data.attachments.control.BlobControlResult
import com.nyx.nyxchat.data.attachments.control.BlobDownloadGrant
import com.nyx.nyxchat.data.attachments.control.BlobGrants
import com.nyx.nyxchat.data.attachments.control.BlobUploadGrant
import com.nyx.nyxchat.data.attachments.crypto.BlobBuckets
import com.nyx.nyxchat.data.attachments.crypto.BlobCipher
import com.nyx.nyxchat.data.local.database.TestAppDatabase
import com.nyx.nyxchat.data.local.database.entity.AttachmentEntity
import com.nyx.nyxchat.data.local.database.entity.ConversationEntity
import com.nyx.nyxchat.data.local.database.entity.MessageEntity
import com.nyx.nyxchat.data.local.database.transaction.DatabaseTransactionRunner
import com.nyx.nyxchat.data.local.preferences.AutoDownloadPreferences
import com.nyx.nyxchat.data.repository.AutoDownloadSettingsRepositoryImpl
import com.nyx.nyxchat.domain.attachment.model.PeerAttachmentSupport
import com.nyx.nyxchat.domain.attachment.model.TransferState
import com.nyx.nyxchat.domain.attachment.repository.WhistleAttachmentsRepository
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.model.MessageStatus
import com.nyx.nyxchat.domain.model.MessageType
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.SecureRandom
import java.util.ArrayDeque

/** The automatic downloads' preferences in memory: each value as it was stored, by key. */
internal class InMemoryAutoDownloadPreferences : AutoDownloadPreferences {
    val values = mutableMapOf<String, String>()

    override fun getString(key: String): String? = values[key]

    override fun putString(key: String, value: String) {
        values[key] = value
    }
}

/** The automatic downloads' policy over [preferences], with the counts' day by [clock]. */
internal fun testAutoDownloadPolicy(
    preferences: InMemoryAutoDownloadPreferences = InMemoryAutoDownloadPreferences(),
    dispatcher: CoroutineDispatcher = Dispatchers.Unconfined,
    clock: () -> Long,
) = AutoDownloadPolicy(
    settings = AutoDownloadSettingsRepositoryImpl(preferences, dispatcher),
    counts = AutoDownloadCounts(preferences, dispatcher, clock, SecureRandom()),
)

/** A transaction runner over the in-memory test database. */
internal fun TestAppDatabase.transactionRunner() = object : DatabaseTransactionRunner {
    override suspend fun <R> invoke(block: suspend () -> R): R = withTransaction { block() }
}

/**
 * A runner that runs the block as it is, for a database whose queries run on the calling thread:
 * a test that waits for work in the background with `advanceUntilIdle` needs Room off its own
 * threads, which a real transaction would take it back to.
 */
internal object InlineTransactionRunner : DatabaseTransactionRunner {
    override suspend fun <R> invoke(block: suspend () -> R): R = block()
}

internal const val TEST_CONVERSATION_ID = "conversation-1"
internal const val TEST_RELAY_HANDLE = "Zq3k_9LmNoPqRsTuVwXy12"
internal const val TEST_RELAY_TOKEN = "ls4mZPN6trddg7k7TcC_39Rly5d0VH5zWJ1BNJo8lEo"

/** The relay target every fake grant names. */
internal fun testRelayTarget() = BlobTarget.Relay(TEST_RELAY_HANDLE, TEST_RELAY_TOKEN)
internal const val TEST_BLOB_ID = "0m2JeFP9JgrI1NtrYYWwSg"

internal fun testConversation(id: String = TEST_CONVERSATION_ID, type: ConversationType = ConversationType.DIRECT) = ConversationEntity(
    id = id,
    displayName = null,
    participants = "[]",
    timestamp = 0,
    type = type.name,
    status = ConversationStatus.ACTIVE.name,
)

internal fun testMessage(id: String, status: MessageStatus = MessageStatus.SENDING, timestamp: Long = 1_000, conversationId: String = TEST_CONVERSATION_ID) = MessageEntity(
    id = id,
    wireId = id,
    conversationId = conversationId,
    senderId = "did:peer:2.Ez6LSour",
    content = "",
    timestamp = timestamp,
    status = status.name,
    type = MessageType.FILE.name,
)

internal fun testItem(
    id: String,
    messageId: String,
    state: TransferState,
    index: Int = 0,
    size: Long = 0,
    paddedSize: Long = 0,
    localFile: String? = null,
    sourceUri: String? = null,
    blobId: String? = null,
    blobKey: ByteArray? = null,
    digest: ByteArray? = null,
    uploadUrl: String? = null,
    transferredBytes: Long = 0,
    uploadedAt: Long? = null,
) = AttachmentEntity(
    id = id,
    messageId = messageId,
    conversationId = TEST_CONVERSATION_ID,
    messageTimestamp = 1_000,
    itemIndex = index,
    kind = "FILE",
    mediaType = "application/pdf",
    filename = "report.pdf",
    size = size,
    paddedSize = paddedSize,
    blobId = blobId,
    blobKey = blobKey,
    digest = digest,
    localFile = localFile,
    sourceUri = sourceUri,
    transferState = state.name,
    transferredBytes = transferredBytes,
    uploadUrl = uploadUrl,
    uploadedAt = uploadedAt,
)

internal const val TEST_PEER_DID = "did:peer:2.Ez6LSpeer"

/** A message a peer sent us, as the receive path stores it. */
internal fun testReceivedMessage(
    id: String,
    conversationId: String = TEST_CONVERSATION_ID,
    senderId: String = TEST_PEER_DID,
    timestamp: Long = 1_000,
) = MessageEntity(
    id = id,
    wireId = id,
    conversationId = conversationId,
    senderId = senderId,
    content = "",
    timestamp = timestamp,
    status = MessageStatus.DELIVERED.name,
    type = MessageType.FILE.name,
)

/** A `nyx-blob-1` object sealed by the real cipher, with what its descriptor says about it. */
internal class SealedObject(val bytes: ByteArray, val key: ByteArray, val size: Long, val paddedSize: Long, val digest: ByteArray) {
    val ciphertextSize: Long get() = bytes.size.toLong()
}

internal fun sealObject(content: ByteArray, key: ByteArray = ByteArray(32) { 9 }, paddedSize: Long = BlobBuckets.pad(content.size.toLong())): SealedObject {
    val output = ByteArrayOutputStream()
    val sealed = BlobCipher().encrypt(ByteArrayInputStream(content), output, key, content.size.toLong(), paddedSize)
    return SealedObject(output.toByteArray(), key, content.size.toLong(), sealed.paddedSize, sealed.digest)
}

/** A received item of [sealed]'s object, in [state]. */
internal fun testReceivedItem(
    id: String,
    messageId: String,
    state: TransferState,
    sealed: SealedObject,
    index: Int = 0,
    kind: String = "FILE",
    blobId: String = TEST_BLOB_ID,
    localFile: String? = null,
    size: Long = sealed.size,
    digest: ByteArray = sealed.digest,
    key: ByteArray = sealed.key,
) = AttachmentEntity(
    id = id,
    messageId = messageId,
    conversationId = TEST_CONVERSATION_ID,
    messageTimestamp = 1_000,
    itemIndex = index,
    kind = kind,
    mediaType = if (kind == "IMAGE") "image/jpeg" else "application/pdf",
    size = size,
    paddedSize = sealed.paddedSize,
    blobId = blobId,
    blobKey = key,
    digest = digest,
    localFile = localFile,
    transferState = state.name,
)

/** A ciphertext file of [length] bytes, as an `ENCRYPTED` item's file would be. */
internal fun ciphertextFile(directory: File, name: String, length: Long): File = File(directory, name).apply {
    parentFile?.mkdirs()
    outputStream().use { out ->
        val chunk = ByteArray(64 * 1024) { 7 }
        var left = length
        while (left > 0) {
            val n = minOf(left, chunk.size.toLong()).toInt()
            out.write(chunk, 0, n)
            left -= n
        }
    }
}

/** Sources in memory: each URI has bytes and a description, and a grant that tests can take away. */
internal class FakeAttachmentSources : AttachmentSources {
    val contents = mutableMapOf<String, ByteArray>()
    val descriptions = mutableMapOf<String, SourceDescription>()
    val granted = mutableSetOf<String>()
    val kept = mutableListOf<String>()
    val released = mutableListOf<String>()
    val shownSizes = mutableMapOf<String, Pair<Int, Int>>()
    var persistable = true

    /** Wraps each stream as it is opened, with its URI: lets a test fail an open or watch the reads. */
    var onOpen: (String, InputStream) -> InputStream = { _, stream -> stream }

    fun add(uri: String, bytes: ByteArray, mediaType: String? = "application/pdf", name: String? = "report.pdf", reportSize: Boolean = true) {
        contents[uri] = bytes
        descriptions[uri] = SourceDescription(name, mediaType, if (reportSize) bytes.size.toLong() else null)
        granted += uri
    }

    override fun keepGrant(uri: String): Boolean {
        kept += uri
        return persistable
    }

    override fun releaseGrant(uri: String) {
        released += uri
    }

    override fun isGranted(uri: String): Boolean = uri in granted

    override fun describe(uri: String): SourceDescription = descriptions[uri] ?: SourceDescription(null, null, null)

    override fun shownSize(uri: String, kind: com.nyx.nyxchat.domain.attachment.model.AttachmentKind): Pair<Int, Int>? = shownSizes[uri].takeIf { kind == com.nyx.nyxchat.domain.attachment.model.AttachmentKind.IMAGE || kind == com.nyx.nyxchat.domain.attachment.model.AttachmentKind.VIDEO }

    override fun open(uri: String): InputStream {
        if (uri !in granted) throw SourceGoneException()
        return onOpen(uri, ByteArrayInputStream(contents[uri] ?: throw SourceGoneException()))
    }
}

/** Counts the reads that reach [source], and runs [onRead] with the count after each one. */
internal class CountingInputStream(source: InputStream, private val onRead: (Int) -> Unit = {}) : FilterInputStream(source) {
    var reads = 0
        private set

    override fun read(): Int = super.read().also { onRead(++reads) }

    override fun read(b: ByteArray, off: Int, len: Int): Int = super.read(b, off, len).also { onRead(++reads) }
}

/** Upload and download grants answered from queues; each request is recorded. */
internal class FakeBlobGrants : BlobGrants {
    val uploadAnswers = ArrayDeque<BlobControlResult<BlobUploadGrant>>()
    val uploadRequests = mutableListOf<Pair<Long, List<BlobTransport>>>()
    val downloadAnswers = ArrayDeque<BlobControlResult<BlobDownloadGrant>>()
    val downloadRequests = mutableListOf<Triple<String, Long, List<BlobTransport>>>()
    val deleted = mutableListOf<String>()
    var deleteAnswer: BlobControlResult<Unit> = BlobControlResult.Success(Unit)

    /** Answers to the next deletes, in order, ahead of [deleteAnswer]. */
    val deleteAnswers = ArrayDeque<BlobControlResult<Unit>>()

    /** Called inside each download request, before an answer is taken: lets a test hold one in flight. */
    var onDownloadRequest: suspend () -> Unit = {}

    fun grantDownload(ciphertextSize: Long, blobId: String = TEST_BLOB_ID) {
        downloadAnswers += BlobControlResult.Success(BlobDownloadGrant(blobId, testRelayTarget(), ciphertextSize, validForSeconds = 120, expiresInSeconds = 2_505_600))
    }

    /** A relay download grant: a token valid for 30 minutes. */
    fun grantRelayDownload(ciphertextSize: Long, blobId: String = TEST_BLOB_ID) {
        downloadAnswers += BlobControlResult.Success(BlobDownloadGrant(blobId, BlobTarget.Relay("AAAAAAAAAAAAAAAAAAAAAA", "token"), ciphertextSize, validForSeconds = 1_800, expiresInSeconds = 2_505_600))
    }

    fun failDownload(failure: BlobControlFailure) {
        downloadAnswers += BlobControlResult.Failed(failure)
    }

    override suspend fun requestDownload(blobId: String, ciphertextSize: Long, transports: List<BlobTransport>): BlobControlResult<BlobDownloadGrant> {
        downloadRequests += Triple(blobId, ciphertextSize, transports)
        onDownloadRequest()
        return downloadAnswers.pollFirst() ?: error("no download grant answer queued")
    }

    /** Called with each deleted blob id, before the answer: lets a test see what is stored at that moment. */
    var onDelete: suspend (String) -> Unit = {}

    /** Called with the index of each upload request, before an answer is taken: lets a test throw one. */
    var onRequest: suspend (Int) -> Unit = {}

    fun grant(blobId: String = TEST_BLOB_ID) {
        uploadAnswers += BlobControlResult.Success(BlobUploadGrant(blobId, testRelayTarget(), validForSeconds = 518_400, retentionDays = 30))
    }

    fun fail(failure: BlobControlFailure) {
        uploadAnswers += BlobControlResult.Failed(failure)
    }

    override suspend fun requestUpload(ciphertextSize: Long, transports: List<BlobTransport>): BlobControlResult<BlobUploadGrant> {
        uploadRequests += ciphertextSize to transports
        onRequest(uploadRequests.size - 1)
        return uploadAnswers.pollFirst() ?: error("no grant answer queued")
    }

    override suspend fun delete(blobId: String): BlobControlResult<Unit> {
        onDelete(blobId)
        deleted += blobId
        return deleteAnswers.pollFirst() ?: deleteAnswer
    }
}

/** What each whistle thread takes, by conversation id: [PeerAttachmentSupport.Unknown] for one with nothing set. */
internal class FakeWhistleAttachments : WhistleAttachmentsRepository {
    val supports = mutableMapOf<String, PeerAttachmentSupport>()

    override fun observeSupport(conversationId: String): Flow<PeerAttachmentSupport> = flowOf(supports[conversationId] ?: PeerAttachmentSupport.Unknown)

    override suspend fun support(conversationId: String): PeerAttachmentSupport = supports[conversationId] ?: PeerAttachmentSupport.Unknown

    override suspend fun storeFromAccept(conversationId: String, acceptBody: JSONObject) = error("not stored here")

    override suspend fun hasSentImage(conversationId: String): Boolean = false
}

/**
 * GETs answered from a queue, each answer writing into the sink the way [BlobHttpClient] does: a
 * sink that throws ends the call as [BlobHttpFailure.LocalIo]. Each call's offset is recorded.
 */
internal class FakeBlobDownloads : BlobDownloads {
    val answers = ArrayDeque<suspend (offset: Long, sink: OutputStream) -> BlobGetResult>()
    val offsets = mutableListOf<Long>()

    /** Called inside each GET, before it answers: lets a test hold a download in flight. */
    var onGet: suspend () -> Unit = {}

    /** Answers the next GET with [objectBytes] from its offset, at most [limit] bytes of it. */
    fun serve(objectBytes: ByteArray, limit: Int = Int.MAX_VALUE) {
        answers += { offset, sink -> write(sink, objectBytes.copyOfRange(offset.toInt(), minOf(objectBytes.size.toLong(), offset + limit).toInt())) }
    }

    /** Answers the next GET with exactly [bytes], whatever its offset. */
    fun serveBytes(bytes: ByteArray) {
        answers += { _, sink -> write(sink, bytes) }
    }

    /** Answers the next GET with [bytes] written, then a failure, as a connection cut mid-body. */
    fun serveThenFail(bytes: ByteArray, failure: BlobHttpFailure) {
        answers += { _, sink ->
            when (val written = write(sink, bytes)) {
                is BlobGetResult.Received -> BlobGetResult.Failed(failure)
                is BlobGetResult.Failed -> written
            }
        }
    }

    fun fail(failure: BlobHttpFailure) {
        answers += { _, _ -> BlobGetResult.Failed(failure) }
    }

    override suspend fun get(target: BlobTarget, blobId: String, ciphertextSize: Long, offset: Long, sink: OutputStream): BlobGetResult {
        offsets += offset
        onGet()
        return (answers.pollFirst() ?: error("no GET answer queued"))(offset, sink)
    }

    private fun write(sink: OutputStream, bytes: ByteArray): BlobGetResult {
        var written = 0
        while (written < bytes.size) {
            val length = minOf(PIECE, bytes.size - written)
            try {
                sink.write(bytes, written, length)
            } catch (e: IOException) {
                return BlobGetResult.Failed(BlobHttpFailure.LocalIo)
            }
            written += length
        }
        return BlobGetResult.Received(written.toLong())
    }

    private companion object {
        /** What the real client copies per read. */
        const val PIECE = 64 * 1024
    }
}

/** PUTs and status queries answered from queues; each call is recorded as (offset, length), a query as (-1, 0). */
internal class FakeBlobUploads : BlobUploads {
    val putAnswers = ArrayDeque<BlobPutResult>()
    val queryAnswers = ArrayDeque<BlobPutResult>()
    val calls = mutableListOf<Pair<Long, Long>>()

    /** Called inside each PUT, before it answers: lets a test hold an upload in flight. */
    var onPut: suspend () -> Unit = {}

    override suspend fun put(target: BlobTarget, ciphertextSize: Long, file: File, offset: Long, length: Long): BlobPutResult {
        calls += offset to length
        onPut()
        return putAnswers.pollFirst() ?: error("no PUT answer queued")
    }

    override suspend fun queryUpload(target: BlobTarget, ciphertextSize: Long): BlobPutResult {
        calls += -1L to 0L
        return queryAnswers.pollFirst() ?: error("no status answer queued")
    }
}
