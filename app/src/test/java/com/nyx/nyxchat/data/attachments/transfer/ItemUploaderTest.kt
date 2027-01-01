package com.nyx.nyxchat.data.attachments.transfer

import androidx.room.Room
import com.nyx.nyxchat.data.attachments.AttachmentFileStore
import com.nyx.nyxchat.data.attachments.control.BlobControlFailure
import com.nyx.nyxchat.data.attachments.control.BlobControlResult
import com.nyx.nyxchat.data.attachments.control.BlobUploadGrant
import com.nyx.nyxchat.data.attachments.crypto.NyxBlob
import com.nyx.nyxchat.data.local.database.TestAppDatabase
import com.nyx.nyxchat.data.local.database.entity.AttachmentEntity
import com.nyx.nyxchat.domain.attachment.model.AttachmentKind
import com.nyx.nyxchat.domain.attachment.model.PeerAttachmentSupport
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
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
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

/**
 * Step 3 of the send pipeline (`docs/protocols/attachments.md`, "On the device"), against fakes of the grant
 * requests and the HTTP calls: a grant, then the resumable upload, each step stored so it resumes
 * from what the host persisted; and every refusal sorted into permanent, transient, or a wait for
 * the next connection.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class ItemUploaderTest {

    private companion object {
        const val MESSAGE_ID = "message-1"
        const val WHISTLE_ID = "whistle-1"
        const val WHISTLE_MESSAGE_ID = "whistle-message-1"
        const val ITEM_ID = "item-1"
        const val LOCAL_FILE = "local.nyxb"
        const val NOW = 1_700_000_000_000L
        const val MIB = 1024L * 1024
    }

    @get:Rule
    val folder = TemporaryFolder()

    private lateinit var database: TestAppDatabase
    private lateinit var store: TransferStore
    private lateinit var noBackupDir: File
    private val grants = FakeBlobGrants()
    private val uploads = FakeBlobUploads()
    private val whistles = FakeWhistleAttachments()

    /** The whistle lane's own grants and PUTs, apart from the main account's [grants] and [uploads]. */
    private val whistleGrants = FakeBlobGrants()
    private val whistleUploads = FakeBlobUploads()
    private var whistleLane: BlobLane? = BlobLane(whistleGrants, whistleUploads, FakeBlobDownloads())
    private var mailboxChatId: String? = null
    private var usable = true

    @Before
    fun setUp() = runTest {
        database = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), TestAppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        store = TransferStore(database.attachmentDao(), database.messageDao(), database.transactionRunner())
        noBackupDir = folder.newFolder("no_backup")
        database.conversationDao().insertConversation(testConversation())
        database.messageDao().insertMessage(testMessage(MESSAGE_ID))
    }

    @After
    fun tearDown() {
        database.close()
    }

    private fun TestScope.uploader() = ItemUploader(
        store = store,
        grants = grants,
        uploads = uploads,
        files = AttachmentFileStore({ emptyList() }, StandardTestDispatcher(testScheduler), { noBackupDir }),
        session = { usable },
        whistles = whistles,
        whistleLanes = object : WhistleBlobLanes {
            override suspend fun laneOf(conversationId: String): BlobLane? = whistleLane?.takeIf { conversationId == WHISTLE_ID || conversationId == mailboxChatId }
        },
        clock = { NOW },
    )

    /** An `ENCRYPTED` item of [paddedSize] with its file on disk. */
    private suspend fun encrypted(paddedSize: Long = 30_720, messageId: String = MESSAGE_ID, kind: AttachmentKind = AttachmentKind.FILE): AttachmentEntity {
        ciphertextFile(File(noBackupDir, "attachments"), LOCAL_FILE, NyxBlob.ciphertextSize(paddedSize))
        val row = testItem(
            ITEM_ID,
            messageId,
            TransferState.ENCRYPTED,
            size = paddedSize - 10,
            paddedSize = paddedSize,
            localFile = LOCAL_FILE,
            blobKey = ByteArray(32) { 1 },
            digest = ByteArray(32) { 2 },
        ).copy(kind = kind.name, conversationId = if (messageId == WHISTLE_MESSAGE_ID) WHISTLE_ID else TEST_CONVERSATION_ID)
        database.attachmentDao().insertAttachments(listOf(row))
        return row
    }

    private suspend fun stored() = database.attachmentDao().getAttachment(ITEM_ID)!!

    @Test
    fun `should ask for a grant of the exact object size, put the object, and become UPLOADED`() = runTest {
        // Given
        val row = encrypted()
        val ciphertextSize = NyxBlob.ciphertextSize(row.paddedSize)
        grants.grant()
        uploads.putAnswers += BlobPutResult.Complete

        // When
        val outcome = uploader().upload(row)

        // Then - one grant for ct_size over the relay, one PUT of the whole small object
        assertEquals(listOf(ciphertextSize to listOf(BlobTransport.RELAY)), grants.uploadRequests)
        assertEquals(listOf(0L to ciphertextSize), uploads.calls)
        val item = stored()
        assertEquals(UploadOutcome.Uploaded(item), outcome)
        assertEquals(TransferState.UPLOADED.name, item.transferState)
        assertEquals(TEST_BLOB_ID, item.blobId)
        assertEquals(NOW, item.uploadedAt)
        assertEquals(ciphertextSize, item.transferredBytes)
        assertNull("the session is a capability, cleared once complete", item.uploadUrl)
    }

    // the note to self

    @Test
    fun `should never upload an item of the note to self, asking for no grant`() = runTest {
        // Given - an encrypted item that somehow reached the uploader from the note
        database.conversationDao().insertConversation(testConversation(id = "note-1", type = ConversationType.NOTE_TO_SELF))
        database.messageDao().insertMessage(testMessage("note-message", conversationId = "note-1"))
        val row = encrypted(messageId = "note-message")
        grantRelay()

        // When
        val outcome = uploader().upload(row)

        // Then - nothing leaves the device
        assertEquals(UploadOutcome.Gone, outcome)
        assertEquals(emptyList<Any>(), grants.uploadRequests)
        assertEquals(emptyList<Any>(), uploads.calls)
    }

    // whistle threads

    @Test
    fun `should ask a whistle thread's upload on its own lane over the relay only, and the main lane nothing`() = runTest {
        // Given - an item of a whistle thread whose organisation takes it
        givenWhistleMessage(PeerAttachmentSupport.Supported(setOf(AttachmentKind.FILE), 104_857_600L))
        val row = encrypted(messageId = WHISTLE_MESSAGE_ID)
        grantRelay(whistleGrants)
        whistleUploads.putAnswers += BlobPutResult.Complete

        // When
        val outcome = uploader().upload(row)

        // Then the grant and the bytes went by the whistle lane, and the main account's lane was not touched
        assertEquals(listOf(NyxBlob.ciphertextSize(row.paddedSize) to listOf(BlobTransport.RELAY)), whistleGrants.uploadRequests)
        assertEquals(TransferState.UPLOADED.name, (outcome as UploadOutcome.Uploaded).item.transferState)
        assertEquals(emptyList<Any>(), grants.uploadRequests)
        assertEquals(emptyList<Any>(), uploads.calls)
    }

    @Test
    fun `should ask a mailbox chat's upload on its own lane, and the main lane nothing`() = runTest {
        // Given - an item of a normal chat that the lanes name as on a mailbox
        val row = encrypted()
        mailboxChatId = TEST_CONVERSATION_ID
        grantRelay(whistleGrants)
        whistleUploads.putAnswers += BlobPutResult.Complete

        // When
        val outcome = uploader().upload(row)

        // Then - the grant and the bytes went by the mailbox lane
        assertEquals(listOf(NyxBlob.ciphertextSize(row.paddedSize) to listOf(BlobTransport.RELAY)), whistleGrants.uploadRequests)
        assertEquals(TransferState.UPLOADED.name, (outcome as UploadOutcome.Uploaded).item.transferState)
        assertEquals(emptyList<Any>(), grants.uploadRequests)
        assertEquals(emptyList<Any>(), uploads.calls)
    }

    @Test
    fun `should mark what a mailbox was granted, through the upload and after it`() = runTest {
        // Given - a mailbox chat's item, whose first bytes do not arrive
        mailboxChatId = TEST_CONVERSATION_ID
        whistleLane = BlobLane(whistleGrants, whistleUploads, FakeBlobDownloads(), mailbox = true)
        val row = encrypted()
        whistleGrants.grant()
        whistleUploads.putAnswers += BlobPutResult.Failed(BlobHttpFailure.Network)

        // When
        uploader().upload(row)

        // Then - the stored target says whose it is, and is still read as a target
        val uploading = stored()
        assertTrue(UploadSession.byMailbox(uploading.uploadUrl))
        assertNotNull(UploadSession.decode(uploading.uploadUrl))

        // When - the next attempt finds the object complete
        whistleUploads.queryAnswers += BlobPutResult.Complete
        uploader().upload(uploading)

        // Then - the target is gone, and the mark stays
        val done = stored()
        assertEquals(TransferState.UPLOADED.name, done.transferState)
        assertTrue(UploadSession.byMailbox(done.uploadUrl))
        assertNull(UploadSession.decode(done.uploadUrl))
    }

    @Test
    fun `should upload nothing for a whistle item whose thread has no lane`() = runTest {
        // Given an item of a whistle thread whose account cannot be named
        givenWhistleMessage(PeerAttachmentSupport.Supported(setOf(AttachmentKind.FILE), 104_857_600L))
        val row = encrypted(messageId = WHISTLE_MESSAGE_ID)
        whistleLane = null
        grantRelay()
        uploads.putAnswers += BlobPutResult.Complete

        // When
        val outcome = uploader().upload(row)

        // Then no grant is asked on the main socket and no byte leaves the phone
        assertEquals(UploadOutcome.Failed(SendFailure.NOT_ACCEPTED), outcome)
        assertEquals(emptyList<Any>(), grants.uploadRequests)
        assertEquals(emptyList<Any>(), uploads.calls)
    }

    @Test
    fun `should fail for good a whistle upload resumed from its stored target when the lane refuses its bytes`() = runTest {
        // Given - an item stored UPLOADING with its target, whose whistle was closed since: the lane's calls are refused
        givenWhistleMessage(PeerAttachmentSupport.Supported(setOf(AttachmentKind.FILE), 104_857_600L))
        val row = encrypted(messageId = WHISTLE_MESSAGE_ID).copy(
            transferState = TransferState.UPLOADING.name,
            blobId = TEST_BLOB_ID,
            uploadUrl = UploadSession.encode(testRelayTarget()),
        )
        database.attachmentDao().updateAttachment(row)
        whistleUploads.queryAnswers += BlobPutResult.Failed(BlobHttpFailure.Refused)

        // When
        val outcome = uploader().upload(row)

        // Then - failed for good, with no grant asked and no further call, on this lane or the main one
        assertEquals(UploadOutcome.Failed(SendFailure.UPLOAD_REFUSED), outcome)
        assertEquals(emptyList<Any>(), whistleGrants.uploadRequests)
        assertEquals(listOf(-1L to 0L), whistleUploads.calls)
        assertEquals(emptyList<Any>(), grants.uploadRequests)
        assertEquals(emptyList<Any>(), uploads.calls)
    }

    @Test
    fun `should still ask a direct conversation's upload on the main lane`() = runTest {
        // Given
        val row = encrypted()
        grantRelay()
        uploads.putAnswers += BlobPutResult.Complete

        // When
        val outcome = uploader().upload(row)

        // Then
        assertTrue(outcome is UploadOutcome.Uploaded)
        assertEquals(1, grants.uploadRequests.size)
        assertEquals(emptyList<Any>(), whistleGrants.uploadRequests)
    }

    @Test
    fun `should fail a whistle item its organisation does not take, before any grant`() = runTest {
        // A kind the thread does not receive, a padded size over its max_bytes, a thread that lists no attachments, a thread with nothing on record
        val cases = listOf(
            PeerAttachmentSupport.Supported(setOf(AttachmentKind.IMAGE), 104_857_600L) to AttachmentKind.FILE,
            PeerAttachmentSupport.Supported(setOf(AttachmentKind.IMAGE), 30_719L) to AttachmentKind.IMAGE,
            PeerAttachmentSupport.Unsupported to AttachmentKind.IMAGE,
            PeerAttachmentSupport.Unknown to AttachmentKind.IMAGE,
        )
        cases.forEach { (support, kind) ->
            database.attachmentDao().deleteForMessage(WHISTLE_MESSAGE_ID)
            givenWhistleMessage(support)
            val row = encrypted(paddedSize = 30_720, messageId = WHISTLE_MESSAGE_ID, kind = kind)

            // When
            val outcome = uploader().upload(row)

            // Then
            assertEquals("$support, $kind", UploadOutcome.Failed(SendFailure.NOT_ACCEPTED), outcome)
        }
        assertEquals(emptyList<Pair<Long, List<BlobTransport>>>(), grants.uploadRequests)
    }

    @Test
    fun `should upload a whistle image whose padded size is exactly the thread's max_bytes`() = runTest {
        // Given
        givenWhistleMessage(PeerAttachmentSupport.Supported(setOf(AttachmentKind.IMAGE), 30_720L))
        val row = encrypted(paddedSize = 30_720, messageId = WHISTLE_MESSAGE_ID, kind = AttachmentKind.IMAGE)
        grantRelay(whistleGrants)
        whistleUploads.putAnswers += BlobPutResult.Complete

        // When
        val outcome = uploader().upload(row)

        // Then
        assertEquals(listOf(BlobTransport.RELAY), whistleGrants.uploadRequests.single().second)
        assertTrue(outcome is UploadOutcome.Uploaded)
    }

    /** A relay upload grant: a handle and a token for a day. */
    private fun grantRelay(on: FakeBlobGrants = grants) {
        on.uploadAnswers += BlobControlResult.Success(BlobUploadGrant(TEST_BLOB_ID, BlobTarget.Relay("AAAAAAAAAAAAAAAAAAAAAA", "token"), validForSeconds = 86_400, retentionDays = 30))
    }

    private suspend fun givenWhistleMessage(support: PeerAttachmentSupport) {
        if (database.conversationDao().getConversationById(WHISTLE_ID) == null) {
            database.conversationDao().insertConversation(testConversation(id = WHISTLE_ID, type = ConversationType.WHISTLE))
            database.messageDao().insertMessage(testMessage(WHISTLE_MESSAGE_ID, conversationId = WHISTLE_ID))
        }
        whistles.supports[WHISTLE_ID] = support
    }

    @Test
    fun `should upload a large object in chunks and go on from the offset each 308 reports`() = runTest {
        // Given - over 16 MiB, so three chunks; the host keeps only 5 MiB of the first
        val row = encrypted(paddedSize = 20 * MIB)
        val ciphertextSize = NyxBlob.ciphertextSize(row.paddedSize)
        grants.grant()
        uploads.putAnswers += BlobPutResult.Incomplete(5 * MIB)
        uploads.putAnswers += BlobPutResult.Incomplete(5 * MIB + 8 * MIB)
        uploads.putAnswers += BlobPutResult.Complete

        // When
        val outcome = uploader().upload(row)

        // Then - each chunk starts where the host said it stands
        assertEquals(
            listOf(0L to 8 * MIB, 5 * MIB to 8 * MIB, 13 * MIB to ciphertextSize - 13 * MIB),
            uploads.calls,
        )
        assertEquals(TransferState.UPLOADED.name, (outcome as UploadOutcome.Uploaded).item.transferState)
    }

    @Test
    fun `should resume an upload stored as UPLOADING from the offset the status query reports`() = runTest {
        // Given - a process death after the grant and part of the upload
        val row = encrypted(paddedSize = 10 * MIB).copy(
            transferState = TransferState.UPLOADING.name,
            blobId = TEST_BLOB_ID,
            uploadUrl = UploadSession.encode(testRelayTarget()),
            transferredBytes = 8 * MIB,
        )
        database.attachmentDao().updateAttachment(row)
        val ciphertextSize = NyxBlob.ciphertextSize(row.paddedSize)
        uploads.queryAnswers += BlobPutResult.Incomplete(6 * MIB)
        uploads.putAnswers += BlobPutResult.Complete

        // When
        val outcome = uploader().upload(row)

        // Then - no new grant; the status query first, then the rest from the persisted offset
        assertEquals(emptyList<Pair<Long, List<BlobTransport>>>(), grants.uploadRequests)
        assertEquals(listOf(-1L to 0L, 6 * MIB to ciphertextSize - 6 * MIB), uploads.calls)
        assertEquals(TransferState.UPLOADED.name, (outcome as UploadOutcome.Uploaded).item.transferState)
    }

    @Test
    fun `should store the offset after a chunk, so a network failure resumes from it`() = runTest {
        // Given
        val row = encrypted(paddedSize = 10 * MIB)
        grants.grant()
        uploads.putAnswers += BlobPutResult.Incomplete(8 * MIB)
        uploads.putAnswers += BlobPutResult.Failed(BlobHttpFailure.Network)

        // When
        val outcome = uploader().upload(row)

        // Then - transient, with the grant and the offset kept
        assertEquals(true, outcome is UploadOutcome.Retry)
        val item = stored()
        assertEquals(TransferState.UPLOADING.name, item.transferState)
        assertEquals(8 * MIB, item.transferredBytes)
        assertEquals(TEST_BLOB_ID, item.blobId)
        val stored = UploadSession.decode(item.uploadUrl) as BlobTarget.Relay
        assertEquals(TEST_RELAY_HANDLE, stored.handle)
        assertEquals(TEST_RELAY_TOKEN, stored.token)
    }

    @Test
    fun `should wait for the next connection while blob-1 is missing on this one`() = runTest {
        // Given
        val row = encrypted()
        grants.fail(BlobControlFailure.FeatureMissing(permanent = false))

        // When
        val outcome = uploader().upload(row)

        // Then - nothing changed but the request
        assertEquals(UploadOutcome.WaitForConnection, outcome)
        assertEquals(TransferState.ENCRYPTED.name, stored().transferState)
        assertEquals(emptyList<Pair<Long, Long>>(), uploads.calls)
    }

    @Test
    fun `should wait for the next connection when no socket is there to ask on`() = runTest {
        // Given - the job never dials
        val row = encrypted()
        grants.fail(BlobControlFailure.NotSent(ControlResult.NotSent.Reason.NOT_CONNECTED))

        // When / Then
        assertEquals(UploadOutcome.WaitForConnection, uploader().upload(row))
    }

    @Test
    fun `should fail for good once blob-1 was missing on two connections in a row`() = runTest {
        // Given
        val row = encrypted()
        grants.fail(BlobControlFailure.FeatureMissing(permanent = true))

        // When / Then
        assertEquals(UploadOutcome.Failed(SendFailure.ATTACHMENTS_UNAVAILABLE), uploader().upload(row))
    }

    @Test
    fun `should fail for good on a rate limit above 60 seconds, keeping its wait`() = runTest {
        // Given - a daily limit
        val row = encrypted()
        grants.fail(BlobControlFailure.Refused(NackCode.RATE_LIMITED, retryAfterSeconds = 3_600))

        // When / Then
        assertEquals(UploadOutcome.Failed(SendFailure.DAILY_LIMIT, retryAfterSeconds = 3_600), uploader().upload(row))
    }

    @Test
    fun `should retry after the wait a rate limit of 60 seconds or less names`() = runTest {
        // Given
        val row = encrypted()
        grants.fail(BlobControlFailure.Refused(NackCode.RATE_LIMITED, retryAfterSeconds = 60))

        // When / Then
        assertEquals(UploadOutcome.Retry(60_000), uploader().upload(row))
    }

    @Test
    fun `should fail for good when the mediator refuses the size`() = runTest {
        // Given
        val row = encrypted()
        grants.fail(BlobControlFailure.Refused(NackCode.TOO_LARGE, retryAfterSeconds = null))

        // When / Then
        assertEquals(UploadOutcome.Failed(SendFailure.TOO_LARGE), uploader().upload(row))
    }

    @Test
    fun `should retry with a fresh request after stale_session, replayed and unavailable`() = runTest {
        // Given
        val row = encrypted()
        grants.fail(BlobControlFailure.Refused(NackCode.REPLAYED, retryAfterSeconds = null))

        // When / Then - transient
        assertEquals(true, uploader().upload(row) is UploadOutcome.Retry)
        grants.fail(BlobControlFailure.Refused(NackCode.STALE_SESSION, retryAfterSeconds = null))
        assertEquals(UploadOutcome.WaitForConnection, uploader().upload(row))
        grants.fail(BlobControlFailure.Refused(NackCode.UNAVAILABLE, retryAfterSeconds = 30))
        assertEquals(UploadOutcome.Retry(30_000), uploader().upload(row))
    }

    @Test
    fun `should start again with a new grant when the session is gone`() = runTest {
        // Given - the session outlived its valid_for
        val row = encrypted().copy(
            transferState = TransferState.UPLOADING.name,
            blobId = TEST_BLOB_ID,
            uploadUrl = UploadSession.encode(testRelayTarget()),
        )
        database.attachmentDao().updateAttachment(row)
        uploads.queryAnswers += BlobPutResult.Failed(BlobHttpFailure.Status(410, null))
        grants.grant(blobId = "iy7Z1u_E9jHEhjwiMU7tpg")
        uploads.putAnswers += BlobPutResult.Complete

        // When
        val outcome = uploader().upload(row)

        // Then
        assertEquals(1, grants.uploadRequests.size)
        assertEquals("iy7Z1u_E9jHEhjwiMU7tpg", (outcome as UploadOutcome.Uploaded).item.blobId)
    }

    @Test
    fun `should ask for a new grant, not fail the item, when the route changed and the other relay answers 401 to the stored one`() = runTest {
        // Given - an upload half done on a grant of the clearnet relay; the person turned Tor on,
        // and the onion relay answers 401 to the token of the other
        val row = encrypted().copy(
            transferState = TransferState.UPLOADING.name,
            blobId = TEST_BLOB_ID,
            uploadUrl = UploadSession.encode(testRelayTarget()),
            transferredBytes = 4_096,
        )
        database.attachmentDao().updateAttachment(row)
        // A stored target is resumed by asking the relay where it stands; the onion relay answers 401
        uploads.queryAnswers += BlobPutResult.Failed(BlobHttpFailure.Status(401, null))
        grants.grant(blobId = "iy7Z1u_E9jHEhjwiMU7tpg")
        uploads.putAnswers += BlobPutResult.Complete

        // When
        val outcome = uploader().upload(row)

        // Then - the item went on with a grant of the new route and is uploaded in full
        assertEquals(1, grants.uploadRequests.size)
        assertEquals("iy7Z1u_E9jHEhjwiMU7tpg", (outcome as UploadOutcome.Uploaded).item.blobId)
    }

    @Test
    fun `should fail for good when the item's own file is missing`() = runTest {
        // Given
        val row = encrypted()
        File(File(noBackupDir, "attachments"), LOCAL_FILE).delete()

        // When / Then - before any grant is asked for
        assertEquals(UploadOutcome.Failed(SendFailure.LOCAL_FILE), uploader().upload(row))
        assertEquals(emptyList<Pair<Long, List<BlobTransport>>>(), grants.uploadRequests)
    }

    @Test
    fun `should report a cancelled item as gone`() = runTest {
        // Given - the message was cancelled while its grant was on its way
        val row = encrypted()
        grants.grant()
        database.messageDao().getMessageById(MESSAGE_ID)?.let { database.messageDao().deleteMessage(it) }

        // When / Then
        assertEquals(UploadOutcome.Gone, uploader().upload(row))
        assertEquals(emptyList<Pair<Long, Long>>(), uploads.calls)
    }

    @Test
    fun `should fail an item whose conversation type is unknown, so it is not offered again`() = runTest {
        // Given - the message exists, its conversation's kind is one this build does not know
        val row = encrypted()
        grants.grant()
        database.conversationDao().updateConversation(testConversation().copy(type = "FROM_A_NEWER_BUILD"))

        // When / Then
        assertEquals(UploadOutcome.Failed(SendFailure.NOT_ACCEPTED), uploader().upload(row))
        assertEquals(emptyList<Pair<Long, Long>>(), uploads.calls)
    }

    @Test
    fun `should send no further chunk once the session is no longer usable, keeping the offset`() = runTest {
        // Given - a logout, or the lock deadline, while the first chunk is out
        val row = encrypted(paddedSize = 20 * MIB)
        grants.grant()
        uploads.onPut = { usable = false }
        uploads.putAnswers += BlobPutResult.Incomplete(8 * MIB)

        // When
        val stopped = runCatching { uploader().upload(row) }.exceptionOrNull()

        // Then - stopped, with what resumes it after the next PIN
        assertEquals(true, stopped is CancellationException)
        assertEquals(listOf(0L to 8 * MIB), uploads.calls)
        val item = stored()
        assertEquals(TransferState.UPLOADING.name, item.transferState)
        assertEquals(8 * MIB, item.transferredBytes)
    }

    @Test
    fun `should report an item a permanent failure moved as gone, with nothing written over it`() = runTest {
        // Given - the message failed for good while the grant was on its way
        val row = encrypted()
        grants.grant()
        store.failMessage(MESSAGE_ID)

        // When / Then
        assertEquals(UploadOutcome.Gone, uploader().upload(row))
        assertEquals(emptyList<Pair<Long, Long>>(), uploads.calls)
        assertEquals(TransferState.FAILED.name, stored().transferState)
        assertNull(stored().blobId)
    }
}
