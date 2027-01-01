package com.nyx.nyxchat.data.repository

import androidx.room.Room
import com.nyx.nyxchat.data.attachments.AttachmentDescriptorCodec
import com.nyx.nyxchat.data.attachments.AttachmentFileStore
import com.nyx.nyxchat.data.attachments.export.ExportDirectory
import com.nyx.nyxchat.data.attachments.transfer.AutoDownloads
import com.nyx.nyxchat.data.attachments.transfer.DownloadStore
import com.nyx.nyxchat.data.attachments.transfer.FakeAttachmentSources
import com.nyx.nyxchat.data.attachments.transfer.FakeBlobGrants
import com.nyx.nyxchat.data.attachments.transfer.ResendStep
import com.nyx.nyxchat.data.attachments.transfer.RoomOutgoingAttachments
import com.nyx.nyxchat.data.attachments.transfer.ScheduleResult
import com.nyx.nyxchat.data.attachments.transfer.TEST_BLOB_ID
import com.nyx.nyxchat.data.attachments.transfer.TappedDownloads
import com.nyx.nyxchat.data.attachments.transfer.TransferFailures
import com.nyx.nyxchat.data.attachments.transfer.TransferManager
import com.nyx.nyxchat.data.attachments.transfer.TransferRunner
import com.nyx.nyxchat.data.attachments.transfer.TransferScheduler
import com.nyx.nyxchat.data.attachments.transfer.TransferStore
import com.nyx.nyxchat.data.attachments.transfer.WhistleBlobDeletes
import com.nyx.nyxchat.data.attachments.transfer.ciphertextFile
import com.nyx.nyxchat.data.attachments.transfer.testItem
import com.nyx.nyxchat.data.attachments.transfer.transactionRunner
import com.nyx.nyxchat.data.local.database.TestAppDatabase
import com.nyx.nyxchat.data.local.database.entity.AttachmentPreviewEntity
import com.nyx.nyxchat.data.local.database.mapper.ConversationMapper
import com.nyx.nyxchat.data.local.database.mapper.MessageMapper
import com.nyx.nyxchat.data.navia.MediatorAuthAdvertiser
import com.nyx.nyxchat.data.navia.NaviaManager
import com.nyx.nyxchat.domain.attachment.model.AttachmentKind
import com.nyx.nyxchat.domain.attachment.model.OutboxReplay
import com.nyx.nyxchat.domain.attachment.model.TransferState
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.model.Message
import com.nyx.nyxchat.domain.model.MessageStatus
import com.nyx.nyxchat.domain.model.MessageType
import com.nyx.nyxchat.domain.model.Participant
import com.nyx.nyxchat.domain.model.ParticipantRole
import com.nyx.nyxchat.domain.repository.GroupRepository
import com.nyx.nyxchat.domain.repository.WebSocketRepository
import com.nyx.nyxchat.domain.tor.model.PrivacyLevel
import com.nyx.nyxchat.routed
import com.nyx.nyxchat.utils.Base64Url
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.doSuspendableAnswer
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.stub
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

/**
 * The descriptor dispatch of [MessageRepositoryImpl] (`docs/protocols/attachments.md`, "On the device" step 4) over the
 * real tables: the descriptor of the uploaded items goes as the body under the message's id,
 * hinted like a text of its conversation and never backed up; in a group each member that cannot
 * take it gets the fallback text under the same id. Also what the stale sweep, a resend within and
 * past the replay window, a group replay, and a message or conversation delete do with an
 * attachment message.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class MessageRepositoryImplAttachmentTest {

    private companion object {
        const val DIRECT_ID = "direct-1"
        const val GROUP_ID = "group-1"
        const val WHISTLE_ID = "whistle-1"
        const val DESCRIPTOR_TYPE = "https://didcomm.org/navia-media/1.0/attachment"
        const val MESSAGE_ID = "message-1"
        const val ITEM_ID = "item-1"
        const val OUR_DID = "did:peer:2.Ez6LSourPairwise"
        const val BOB_DID = "did:peer:2.Ez6LSbobPairwise"
        const val OUR_GROUP_DID = "did:peer:2.Ez6LSourGroup"
        const val CAROL_DID = "did:peer:2.Ez6LScarolGroup"
        const val DAVE_DID = "did:peer:2.Ez6LSdaveGroup"
        const val ERIN_DID = "did:peer:2.Ez6LSerinGroup"
        const val DAY = 86_400_000L
        const val ATTACHMENT_TYPE = "https://didcomm.org/navia-media/1.0/attachment"
        const val BASIC_TYPE = "https://example.org/protocols/basic/1.0/message"
        const val FALLBACK_LINE = "Sent a file that couldn't be delivered to this device. Updating Nyx may help."
        const val PADDED = 30_720L
        const val CAMERA_VIDEO_URI = "file:///data/user/0/com.nyx.nyxchat/no_backup/tmp/3f1c2a.mp4"
    }

    @get:Rule
    val folder = TemporaryFolder()

    private lateinit var database: TestAppDatabase
    private lateinit var repository: MessageRepositoryImpl
    private lateinit var noBackupDir: File
    private val naviaManager: NaviaManager = mock { onBlocking { awaitsRatchetSession(any(), any()) } doReturn false }
    private val webSocketRepository: WebSocketRepository = mock()
    private val whistleWire = com.nyx.nyxchat.data.whistle.FakeWhistleWire()
    private val groupRepository: GroupRepository = mock {
        // Every member a test lists was in the group when its messages were written
        onBlocking { getMembersJoinedAfter(any(), any()) } doReturn emptyList()
    }
    private val transfers: TransferManager = mock()
    private val sources = FakeAttachmentSources()

    /** Each plaintext packed, with its recipient. */
    private val packed = mutableListOf<Pair<String, JSONObject>>()

    private lateinit var store: TransferStore
    private lateinit var files: AttachmentFileStore

    @Before
    fun setUp() = runTest {
        database = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), TestAppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        noBackupDir = folder.newFolder("no_backup")
        files = AttachmentFileStore({ emptyList() }, kotlinx.coroutines.Dispatchers.Unconfined, { noBackupDir })
        store = TransferStore(database.attachmentDao(), database.messageDao(), database.transactionRunner())
        whenever(transfers.failForLostSource(any())).doSuspendableAnswer { store.failMessage(it.getArgument(0)) }
        whenever(transfers.replayOf(any())).thenReturn(OutboxReplay.SEND)
        repository = repository(transfers)

        whenever(webSocketRepository.isConnected).thenReturn(MutableStateFlow(true))

        runBlocking { whenever(webSocketRepository.hasMailboxRoute(anyOrNull())).thenReturn(false) }
        whenever(webSocketRepository.updateRequired).thenReturn(MutableStateFlow(null))
        whenever(webSocketRepository.awaitConnected(any())).thenReturn(true)
        whenever(naviaManager.packRouted(any(), any(), any())).thenAnswer { invocation ->
            val plaintext = JSONObject(invocation.getArgument<String>(0))
            val to = invocation.getArgument<String>(2)
            packed += to to plaintext
            routed("forward:$to")
        }
        whenever(groupRepository.getOurGroupDid(GROUP_ID)).thenReturn(OUR_GROUP_DID)
        whenever(groupRepository.getOtherMemberDids(GROUP_ID)).thenReturn(listOf(CAROL_DID, DAVE_DID))

        database.conversationDao().insertConversation(pairwise(DIRECT_ID, ConversationType.DIRECT))
        database.conversationDao().insertConversation(pairwise(WHISTLE_ID, ConversationType.WHISTLE))
        database.conversationDao().insertConversation(group())
    }

    @After
    fun tearDown() {
        database.close()
    }

    /** The repository over the test tables, with [transfers] as its transfer layer. */
    private fun repository(transfers: TransferManager): MessageRepositoryImpl {
        val transaction = database.transactionRunner()
        val outgoing = RoomOutgoingAttachments(
            attachmentDao = database.attachmentDao(),
            codec = AttachmentDescriptorCodec(),
            sources = sources,
            files = files,
            transfers = dagger.Lazy { transfers },
            fallbackLine = { kind -> if (kind == AttachmentKind.FILE) FALLBACK_LINE else "other" },
        )
        return MessageRepositoryImpl(
            messageDao = database.messageDao(),
            conversationDao = database.conversationDao(),
            groupMemberDao = database.groupMemberDao(),
            groupInviteDao = mock(),
            groupRosterOutboxDao = database.groupRosterOutboxDao(),
            contactDao = database.contactDao(),
            naviaManager = naviaManager,
            webSocketRepository = webSocketRepository,
            groupRepository = groupRepository,
            transaction = transaction,
            mediatorAuthAdvertiser = mock<MediatorAuthAdvertiser>(),
            chatDeleteOutboxDao = org.mockito.kotlin.mock(),
            outgoingAttachments = outgoing,
            whistleWire = whistleWire,
        )
    }

    /** What the real transfer layer asked the platform for. */
    private class CountingScheduler : TransferScheduler {
        var scheduled = 0
        override fun schedule(prepare: Boolean, upload: Boolean, estimatedUploadBytes: Long): ScheduleResult = ScheduleResult.SCHEDULED.also { scheduled++ }
        override fun scheduleLocal(): ScheduleResult = ScheduleResult.SCHEDULED
        override fun scheduleDownload(estimatedDownloadBytes: Long): ScheduleResult = ScheduleResult.SCHEDULED
        override fun cancelAll() = Unit
    }

    /** The real transfer layer over the test tables, the local clock at [now], its jobs counted by [scheduler]. */
    private fun TestScope.realTransfers(now: Long, scheduler: TransferScheduler) = TransferManager(
        scheduler = scheduler,
        runner = dagger.Lazy { mock<TransferRunner>() },
        store = dagger.Lazy { store },
        downloads = dagger.Lazy { mock<DownloadStore>() },
        autoDownloads = dagger.Lazy { mock<AutoDownloads>() },
        tapped = TappedDownloads(),
        grants = dagger.Lazy { FakeBlobGrants() },
        blobDeletes = dagger.Lazy { mock<WhistleBlobDeletes>() },
        files = files,
        exports = ExportDirectory({ File(noBackupDir, "cache") }, backgroundScope, StandardTestDispatcher(testScheduler), { now }, { testScheduler.currentTime }),
        sources = sources,
        failures = TransferFailures(),
        session = { true },
        triggers = emptyFlow(),
        scope = backgroundScope,
        clock = { now },
        visible = { true },
        connected = { true },
        level = MutableStateFlow(PrivacyLevel.STANDARD),
        linkedDevice = { false },
    )

    private suspend fun uploadedMessage(conversationId: String, status: MessageStatus = MessageStatus.SENDING, caption: String = "The second page") {
        database.messageDao().insertMessage(MessageMapper.toEntity(message(conversationId, status, caption)))
        database.attachmentDao().insertAttachments(listOf(uploadedItem()))
    }

    private fun uploadedItem() = testItem(
        ITEM_ID,
        MESSAGE_ID,
        TransferState.UPLOADED,
        size = 30_000,
        paddedSize = PADDED,
        localFile = "a.nyxb",
        blobId = TEST_BLOB_ID,
        blobKey = ByteArray(32) { 1 },
        digest = ByteArray(32) { 2 },
        uploadedAt = 1L,
    )

    private suspend fun status() = database.messageDao().getMessageById(MESSAGE_ID)?.status

    // direct

    @Test
    fun `should send a descriptor under the message's wire id, not its local id`() = runTest {
        // Given - a row whose wire id is not its local id
        database.messageDao().insertMessage(MessageMapper.toEntity(message(DIRECT_ID, MessageStatus.SENDING, "The second page").copy(wireId = "wire-id-of-the-descriptor")))
        database.attachmentDao().insertAttachments(listOf(uploadedItem()))

        // When
        repository.dispatchUploaded(MESSAGE_ID)

        // Then - the frame names the wire id, and the local id never leaves the device
        assertEquals("wire-id-of-the-descriptor", packed.single().second.getString("id"))
        assertEquals(MessageStatus.SENT.name, status())
    }

    @Test
    fun `should send the descriptor of the uploaded items as the body, under the message id and never backed up`() = runTest {
        // Given
        uploadedMessage(DIRECT_ID)

        // When
        val sent = repository.dispatchUploaded(MESSAGE_ID)

        // Then - one frame for Bob: the descriptor, with the caption and the item
        assertEquals(MessageStatus.SENT, sent?.status)
        assertEquals(MessageStatus.SENT.name, status())
        val (to, plaintext) = packed.single()
        assertEquals(BOB_DID, to)
        assertEquals(MESSAGE_ID, plaintext.getString("id"))
        assertEquals(ATTACHMENT_TYPE, plaintext.getString("type"))
        val body = plaintext.getJSONObject("body")
        assertEquals(1, body.getInt("v"))
        assertEquals("The second page", body.getString("text"))
        val item = body.getJSONArray("items").getJSONObject(0)
        assertEquals("file", item.getString("kind"))
        assertEquals(TEST_BLOB_ID, item.getString("blob"))
        assertEquals("nyx-blob-1", item.getString("alg"))
        assertEquals(Base64Url.encode(ByteArray(32) { 1 }), item.getString("key"))
        assertEquals(Base64Url.encode(ByteArray(32) { 2 }), item.getString("digest"))
        assertEquals(30_000, item.getInt("size"))
        assertEquals(PADDED.toInt(), item.getInt("padded_size"))
        // ...written alone, and no packed copy in the Navia store
        verify(webSocketRepository).sendRouted(routed("forward:$BOB_DID"))
        verify(naviaManager, never()).packDirect(any(), any(), any())
        verify(naviaManager, never()).insert(any(), any(), any())
        // ...while the row keeps the caption in content
        assertEquals("The second page", database.messageDao().getMessageById(MESSAGE_ID)!!.content)
    }

    @Test
    fun `should send a voice note's descriptor with its duration and waveform`() = runTest {
        // Given - the item and preview the voice path stores, uploaded
        database.messageDao().insertMessage(MessageMapper.toEntity(message(DIRECT_ID, MessageStatus.SENDING, caption = "")))
        database.attachmentDao().insertAttachments(listOf(uploadedItem().copy(kind = AttachmentKind.VOICE.name, mediaType = "audio/mp4", filename = null, durationMs = 7_400)))
        database.attachmentDao().insertPreview(AttachmentPreviewEntity(attachmentId = ITEM_ID, waveform = byteArrayOf(4, 80, 160.toByte())))

        // When
        val sent = repository.dispatchUploaded(MESSAGE_ID)

        // Then - an item the receivers' table takes: kind, type, duration and waveform
        assertEquals(MessageStatus.SENT, sent?.status)
        val body = packed.single().second.getJSONObject("body")
        assertFalse(body.has("text"))
        val item = body.getJSONArray("items").getJSONObject(0)
        assertEquals("voice", item.getString("kind"))
        assertEquals("audio/mp4", item.getString("media_type"))
        assertEquals(7_400, item.getInt("duration_ms"))
        assertEquals(Base64Url.encode(byteArrayOf(4, 80, 160.toByte())), item.getString("waveform"))
        assertFalse(item.has("filename"))
    }

    @Test
    fun `should send nothing for a message that is no longer SENDING`() = runTest {
        // Given - a receipt settled it already
        uploadedMessage(DIRECT_ID, status = MessageStatus.DELIVERED)

        // When
        val returned = repository.dispatchUploaded(MESSAGE_ID)

        // Then
        assertEquals(MessageStatus.DELIVERED, returned?.status)
        assertTrue(packed.isEmpty())
    }

    // whistle threads

    @Test
    fun `should send a whistle attachment's descriptor on the whistle account's own link, and nothing on the main socket`() = runTest {
        // Given - an uploaded file of an accepted whistle, ready to go
        database.messageDao().insertMessage(MessageMapper.toEntity(message(WHISTLE_ID, MessageStatus.SENDING, "")))
        database.attachmentDao().insertAttachments(listOf(uploadedItem()))

        // When
        val sent = repository.dispatchUploaded(MESSAGE_ID)

        // Then - the descriptor went on the account's link, packed by the whistle wire, and the main socket was not used
        assertEquals(MessageStatus.SENT, sent?.status)
        val frame = whistleWire.sent.single()
        assertEquals(OUR_DID, frame.whistleDid)
        assertEquals(BOB_DID, frame.to)
        assertEquals(DESCRIPTOR_TYPE, JSONObject(frame.envelope).getString("type"))
        assertTrue(packed.isEmpty())
        verify(webSocketRepository, never()).sendRouted(any())
    }

    @Test
    fun `should leave a whistle attachment's message sending when its link is down`() = runTest {
        // Given - the account's link is not up
        whistleWire.up = false
        database.messageDao().insertMessage(MessageMapper.toEntity(message(WHISTLE_ID, MessageStatus.SENDING, "")))
        database.attachmentDao().insertAttachments(listOf(uploadedItem()))

        // When
        repository.dispatchUploaded(MESSAGE_ID)

        // Then - nothing was sent on any socket
        assertTrue(whistleWire.sent.isEmpty())
        assertTrue(packed.isEmpty())
        verify(webSocketRepository, never()).sendRouted(any())
    }

    @Test
    fun `should keep a direct file's picked name and leave a direct file with none unnamed`() = runTest {
        // Given
        database.messageDao().insertMessage(MessageMapper.toEntity(message(DIRECT_ID, MessageStatus.SENDING, "")))
        database.attachmentDao().insertAttachments(listOf(uploadedItem(), uploadedItem().copy(id = "item-2", itemIndex = 1, filename = null, sniffedType = "application/pdf")))

        // When
        repository.dispatchUploaded(MESSAGE_ID)

        // Then
        val items = packed.single().second.getJSONObject("body").getJSONArray("items")
        assertEquals("report.pdf", items.getJSONObject(0).getString("filename"))
        assertFalse(items.getJSONObject(1).has("filename"))
    }

    // groups

    @Test
    fun `should send the descriptor to every member whatever features they have announced, under one id`() = runTest {
        // Given - nothing is known about Carol or Dave
        uploadedMessage(GROUP_ID)

        // When
        val sent = repository.dispatchUploaded(MESSAGE_ID)

        // Then
        assertEquals(MessageStatus.SENT, sent?.status)
        val byRecipient = packed.toMap()
        assertEquals(ATTACHMENT_TYPE, byRecipient.getValue(CAROL_DID).getString("type"))
        assertEquals(ATTACHMENT_TYPE, byRecipient.getValue(DAVE_DID).getString("type"))
        assertEquals(setOf(MESSAGE_ID), packed.map { it.second.getString("id") }.toSet())
        verify(naviaManager, never()).insert(any(), any(), any())
    }

    // the stale sweep

    @Test
    fun `should leave a stale message with an item in transfer to the transfer layer`() = runTest {
        // Given - a SENDING row long past the cutoff, its item still uploading
        database.messageDao().insertMessage(MessageMapper.toEntity(message(DIRECT_ID, MessageStatus.SENDING, "")))
        database.attachmentDao().insertAttachments(listOf(uploadedItem().copy(transferState = TransferState.UPLOADING.name, uploadedAt = null)))

        // When
        val settled = repository.failStaleSendingMessages(olderThan = Long.MAX_VALUE)

        // Then
        assertEquals(0, settled)
        assertEquals(MessageStatus.SENDING.name, status())
    }

    @Test
    fun `should fail a stale message whose preparing item lost its source grant, with its items`() = runTest {
        // Given - a GET_CONTENT grant that went with the process that picked the file
        database.messageDao().insertMessage(MessageMapper.toEntity(message(DIRECT_ID, MessageStatus.SENDING, "")))
        database.attachmentDao().insertAttachments(listOf(testItem(ITEM_ID, MESSAGE_ID, TransferState.PREPARING, sourceUri = "content://x/1")))

        // When
        val settled = repository.failStaleSendingMessages(olderThan = Long.MAX_VALUE)

        // Then
        assertEquals(1, settled)
        assertEquals(MessageStatus.FAILED.name, status())
        assertEquals(TransferState.FAILED.name, database.attachmentDao().getAttachment(ITEM_ID)!!.transferState)
    }

    @Test
    fun `should keep a stale message whose preparing item still holds its grant`() = runTest {
        // Given
        sources.granted += "content://x/1"
        database.messageDao().insertMessage(MessageMapper.toEntity(message(DIRECT_ID, MessageStatus.SENDING, "")))
        database.attachmentDao().insertAttachments(listOf(testItem(ITEM_ID, MESSAGE_ID, TransferState.PREPARING, sourceUri = "content://x/1")))

        // When / Then
        assertEquals(0, repository.failStaleSendingMessages(olderThan = Long.MAX_VALUE))
        assertEquals(MessageStatus.SENDING.name, status())
    }

    @Test
    fun `should keep a stale message whose item is encrypted again from this device's copy only while the copy is there`() = runTest {
        // Given - a message sent again past its window, its item still to encrypt from the copy
        database.messageDao().insertMessage(MessageMapper.toEntity(message(DIRECT_ID, MessageStatus.SENDING, "")))
        database.attachmentDao().insertAttachments(listOf(testItem(ITEM_ID, MESSAGE_ID, TransferState.PREPARING, size = 30_000, paddedSize = PADDED, sourceUri = "a.nyxb", blobKey = ByteArray(32) { 1 })))
        val copy = File(File(noBackupDir, "attachments").apply { mkdirs() }, "a.nyxb").apply { writeBytes(ByteArray(10)) }

        // When / Then - the copy there: the transfer layer's
        assertEquals(0, repository.failStaleSendingMessages(olderThan = Long.MAX_VALUE))
        assertEquals(MessageStatus.SENDING.name, status())

        // When / Then - the copy gone: failed, as a lost source is
        copy.delete()
        assertEquals(1, repository.failStaleSendingMessages(olderThan = Long.MAX_VALUE))
        assertEquals(MessageStatus.FAILED.name, status())
    }

    @Test
    fun `should settle a stale message whose items are all uploaded as a text, for the outbox`() = runTest {
        // Given - a process death between the last upload and the dispatch
        uploadedMessage(DIRECT_ID)

        // When / Then
        assertEquals(1, repository.failStaleSendingMessages(olderThan = Long.MAX_VALUE))
        assertEquals(MessageStatus.FAILED.name, status())
        assertEquals(TransferState.UPLOADED.name, database.attachmentDao().getAttachment(ITEM_ID)!!.transferState)
    }

    // resend

    @Test
    fun `should send the descriptor at once on a resend whose items are uploaded`() = runTest {
        // Given
        uploadedMessage(DIRECT_ID, status = MessageStatus.FAILED)
        whenever(transfers.resend(MESSAGE_ID)).thenReturn(ResendStep.DISPATCH)

        // When
        val resent = repository.resendMessage(MESSAGE_ID)

        // Then - claimed, then the descriptor, not the caption as a text
        assertEquals(MessageStatus.SENT, resent?.status)
        assertEquals(ATTACHMENT_TYPE, packed.single().second.getString("type"))
    }

    @Test
    fun `should send the descriptor once when the transfer layer dispatches while a resend is sending it`() = runTest {
        // Given - a resend of an uploaded message, held mid-pack
        uploadedMessage(DIRECT_ID, status = MessageStatus.FAILED)
        whenever(transfers.resend(MESSAGE_ID)).thenReturn(ResendStep.DISPATCH)
        val packing = CompletableDeferred<Unit>()
        val gate = CompletableDeferred<Unit>()
        naviaManager.stub {
            onBlocking { packRouted(any(), any(), any()) } doSuspendableAnswer { invocation ->
                val plaintext = JSONObject(invocation.getArgument<String>(0))
                val to = invocation.getArgument<String>(2)
                packing.complete(Unit)
                gate.await()
                packed += to to plaintext
                routed("forward:$to")
            }
        }
        val resend = async { repository.resendMessage(MESSAGE_ID) }
        packing.await()

        // When - a transfer pass finds the row SENDING with every item uploaded while the resend
        // still holds it (the gate keeps the resend mid-pack until the pass has answered)
        val dispatched = async { repository.dispatchUploaded(MESSAGE_ID) }

        // Then - the pass sends nothing and leaves the row to the resend
        assertEquals(MessageStatus.SENDING, dispatched.await()?.status)
        gate.complete(Unit)

        // And - one descriptor on the wire, from the resend
        assertEquals(MessageStatus.SENT, resend.await()?.status)
        assertEquals(1, packed.size)
        assertEquals(ATTACHMENT_TYPE, packed.single().second.getString("type"))
    }

    @Test
    fun `should hand a resend with an item still to upload to the transfer layer, sending nothing now`() = runTest {
        // Given
        uploadedMessage(DIRECT_ID, status = MessageStatus.FAILED)
        whenever(transfers.resend(MESSAGE_ID)).thenReturn(ResendStep.TRANSFER)

        // When
        val resent = repository.resendMessage(MESSAGE_ID)

        // Then
        assertEquals(MessageStatus.SENDING, resent?.status)
        assertTrue(packed.isEmpty())
        verify(transfers).resend(MESSAGE_ID)
    }

    @Test
    fun `should put a resend whose blob passed its replay window after the check back to FAILED`() = runTest {
        // Given - the window runs out between the check and the claim
        uploadedMessage(DIRECT_ID, status = MessageStatus.FAILED)
        whenever(transfers.resend(MESSAGE_ID)).thenReturn(ResendStep.EXPIRED)

        // When
        val resent = repository.resendMessage(MESSAGE_ID)

        // Then - the same message, FAILED, and nothing sent
        assertEquals(MESSAGE_ID, resent?.id)
        assertEquals(MessageStatus.FAILED, resent?.status)
        assertTrue(packed.isEmpty())
        verify(transfers, never()).resendAsNew(any())
    }

    @Test
    fun `should send a message again as a new one when its blob lapsed while it waited for the other side`() = runTest {
        uploadedMessage(DIRECT_ID, status = MessageStatus.SENDING)
        whenever(transfers.resend(MESSAGE_ID)).thenReturn(ResendStep.EXPIRED)

        repository.resend(MESSAGE_ID, MessageRepositoryImpl.FLUSH_FROM)

        verify(transfers).resendAsNew(MESSAGE_ID)
    }

    /** A `FAILED` message whose item was uploaded 30 days before [now], as the app leaves it: no source, this device's copy on disk. */
    private suspend fun expiredMessage(now: Long) {
        database.messageDao().insertMessage(MessageMapper.toEntity(message(DIRECT_ID, MessageStatus.FAILED, "The second page")))
        database.attachmentDao().insertAttachments(listOf(uploadedItem().copy(uploadedAt = now - 30 * DAY)))
        File(File(noBackupDir, "attachments").apply { mkdirs() }, "a.nyxb").writeBytes(ByteArray(10))
    }

    @Test
    fun `should send a resend past its replay window as a new message in the old one's place`() = runTest {
        // Given - uploaded 30 days ago; its source went at encryption, and this device kept its copy
        val now = 1L + 30 * DAY
        expiredMessage(now)
        val scheduler = CountingScheduler()
        val repository = repository(realTransfers(now, scheduler))

        // When
        val resent = repository.resendMessage(MESSAGE_ID)

        // Then - a new message, with a new id and new items, handed to a new preparation and upload
        assertNotNull(resent)
        assertNotEquals(MESSAGE_ID, resent!!.id)
        assertEquals(MessageStatus.SENDING, resent.status)
        assertEquals("The second page", resent.content)
        assertEquals(now, resent.timestamp)
        val item = database.attachmentDao().getAttachmentsForMessage(resent.id).single()
        assertNotEquals(ITEM_ID, item.id)
        assertEquals(TransferState.PREPARING.name, item.transferState)
        assertEquals("encrypted again from this device's copy", "a.nyxb", item.sourceUri)
        assertEquals(null, item.digest)
        assertEquals(null, item.blobId)
        assertEquals(1, scheduler.scheduled)
        // ...the conversation moved to it, as for any new message
        assertEquals(now, database.conversationDao().getConversationById(DIRECT_ID)!!.timestamp)
        // ...the old one gone, and nothing on the wire
        assertEquals(null, status())
        assertEquals(listOf(resent.id), database.messageDao().getMessagesForConversation(DIRECT_ID).first().map { it.id })
        assertTrue(packed.isEmpty())
    }

    @Test
    fun `should make one new message however often a message past its window is resent`() = runTest {
        // Given
        val now = 1L + 30 * DAY
        expiredMessage(now)
        val scheduler = CountingScheduler()
        val repository = repository(realTransfers(now, scheduler))

        // When - Retry, then Retry again on the same bubble
        val first = repository.resendMessage(MESSAGE_ID)
        val second = repository.resendMessage(MESSAGE_ID)

        // Then - one new message, one upload, and nothing for the second tap
        assertNotNull(first)
        assertEquals(null, second)
        assertEquals(listOf(first!!.id), database.messageDao().getMessagesForConversation(DIRECT_ID).first().map { it.id })
        assertEquals(1, scheduler.scheduled)
        assertTrue(packed.isEmpty())
    }

    @Test
    fun `should leave a failed attachment message in a group we left as it is on a resend, uploading nothing`() = runTest {
        // Given - the group was left after the message failed
        uploadedMessage(GROUP_ID, status = MessageStatus.FAILED)
        database.conversationDao().updateStatus(GROUP_ID, ConversationStatus.CLOSED.name)
        whenever(transfers.resend(MESSAGE_ID)).thenReturn(ResendStep.TRANSFER)

        // When - Retry on its tile
        val resent = repository.resendMessage(MESSAGE_ID)

        // Then - the same message, still FAILED, and the transfer layer never asked to upload
        assertEquals(MESSAGE_ID, resent?.id)
        assertEquals(MessageStatus.FAILED, resent?.status)
        assertEquals(MessageStatus.FAILED.name, status())
        verify(transfers, never()).resend(any())
        verify(transfers, never()).resendAsNew(any())
        assertTrue(packed.isEmpty())
    }

    @Test
    fun `should make no new message for a resend past its replay window in a group we left`() = runTest {
        // Given - uploaded 30 days ago into a group we have since left
        val now = 1L + 30 * DAY
        database.messageDao().insertMessage(MessageMapper.toEntity(message(GROUP_ID, MessageStatus.FAILED, "The second page")))
        database.attachmentDao().insertAttachments(listOf(uploadedItem().copy(uploadedAt = now - 30 * DAY)))
        File(File(noBackupDir, "attachments").apply { mkdirs() }, "a.nyxb").writeBytes(ByteArray(10))
        database.conversationDao().updateStatus(GROUP_ID, ConversationStatus.CLOSED.name)
        val listedAt = database.conversationDao().getConversationById(GROUP_ID)!!.timestamp
        val scheduler = CountingScheduler()
        val repository = repository(realTransfers(now, scheduler))

        // When
        val resent = repository.resendMessage(MESSAGE_ID)

        // Then - the old message stays, FAILED, alone in the conversation, and nothing is prepared
        assertEquals(MESSAGE_ID, resent?.id)
        assertEquals(MessageStatus.FAILED, resent?.status)
        assertEquals(listOf(MESSAGE_ID), database.messageDao().getMessagesForConversation(GROUP_ID).first().map { it.id })
        assertEquals(0, scheduler.scheduled)
        assertEquals(listedAt, database.conversationDao().getConversationById(GROUP_ID)!!.timestamp)
        assertTrue(packed.isEmpty())
    }

    // group replays

    @Test
    fun `should replay a group message to every member under its id`() = runTest {
        whenever(groupRepository.getOtherMemberDids(GROUP_ID)).thenReturn(listOf(CAROL_DID, DAVE_DID, ERIN_DID))
        uploadedMessage(GROUP_ID, status = MessageStatus.FAILED)
        whenever(transfers.resend(MESSAGE_ID)).thenReturn(ResendStep.DISPATCH)

        // When - the outbox replays it within its window
        val resent = repository.resendMessage(MESSAGE_ID)

        // Then - every member, under the one id, through the group fan-out
        assertEquals(MessageStatus.SENT, resent?.status)
        val byRecipient = packed.toMap()
        assertEquals(setOf(CAROL_DID, DAVE_DID, ERIN_DID), byRecipient.keys)
        assertEquals(setOf(MESSAGE_ID), packed.map { it.second.getString("id") }.toSet())
        assertEquals(ATTACHMENT_TYPE, byRecipient.getValue(CAROL_DID).getString("type"))
        listOf(CAROL_DID, DAVE_DID, ERIN_DID).forEach { member ->
            assertEquals(ATTACHMENT_TYPE, byRecipient.getValue(member).getString("type"))
            assertEquals(TEST_BLOB_ID, byRecipient.getValue(member).getJSONObject("body").getJSONArray("items").getJSONObject(0).getString("blob"))
        }
        listOf(CAROL_DID, DAVE_DID, ERIN_DID).forEach { verify(webSocketRepository).sendRouted(routed("forward:$it")) }
        verify(naviaManager, never()).insert(any(), any(), any())
    }

    @Test
    fun `should resend a text as a text`() = runTest {
        // Given - no attachment rows
        database.messageDao().insertMessage(MessageMapper.toEntity(message(DIRECT_ID, MessageStatus.FAILED, "zdravo").copy(type = MessageType.TEXT)))

        // When
        repository.resendMessage(MESSAGE_ID)

        // Then
        assertEquals(BASIC_TYPE, packed.single().second.getString("type"))
        verify(transfers, never()).resend(any())
    }

    // delete

    @Test
    fun `should delete the conversation's attachment files once its rows are gone`() = runTest {
        // Given
        uploadedMessage(DIRECT_ID)
        val file = ciphertextFile(File(noBackupDir, "attachments"), "a.nyxb", 100)
        val other = ciphertextFile(File(noBackupDir, "attachments"), "other.nyxb", 100)

        // When
        repository.deleteConversation(DIRECT_ID)

        // Then - its files only, and no blob deleted on the mediator
        assertFalse(file.exists())
        assertTrue(other.exists())
        assertEquals(null, database.attachmentDao().getAttachment(ITEM_ID))
        verify(transfers, never()).cancel(any())
        verify(naviaManager, never()).packRouted(any(), any(), any())
    }

    @Test
    fun `should let go of the picked sources of the conversation's items not yet encrypted once its rows are gone`() = runTest {
        // Given - a camera recording and a picked photo still preparing, an item encrypted, and an
        // item of another conversation still preparing
        database.messageDao().insertMessage(MessageMapper.toEntity(message(DIRECT_ID, MessageStatus.SENDING, "")))
        database.messageDao().insertMessage(MessageMapper.toEntity(message(WHISTLE_ID, MessageStatus.SENDING, "").copy(id = "message-2", wireId = "message-2")))
        database.attachmentDao().insertAttachments(
            listOf(
                testItem("recording", MESSAGE_ID, TransferState.PREPARING, index = 0, sourceUri = CAMERA_VIDEO_URI),
                testItem("photo", MESSAGE_ID, TransferState.PREPARING, index = 1, sourceUri = "content://x/1"),
                testItem("encrypted", MESSAGE_ID, TransferState.ENCRYPTED, index = 2, localFile = "a.nyxb", blobKey = ByteArray(32) { 1 }, digest = ByteArray(32) { 2 }),
                testItem("elsewhere", "message-2", TransferState.PREPARING, sourceUri = "content://x/2"),
            ),
        )

        // When
        repository.deleteConversation(DIRECT_ID)

        // Then - this conversation's sources only
        assertEquals(setOf(CAMERA_VIDEO_URI, "content://x/1"), sources.released.toSet())
        assertEquals(null, database.attachmentDao().getAttachment("recording"))
    }

    private fun message(conversationId: String, status: MessageStatus, caption: String) = Message(
        id = MESSAGE_ID,
        conversationId = conversationId,
        senderId = if (conversationId == GROUP_ID) OUR_GROUP_DID else OUR_DID,
        content = caption,
        timestamp = 1_000L,
        status = status,
        type = MessageType.FILE,
    )

    private fun pairwise(id: String, type: ConversationType) = ConversationMapper.toEntity(
        Conversation(
            id = id,
            name = "Bob",
            participants = listOf(participant(OUR_DID, isCurrentUser = true), participant(BOB_DID, isCurrentUser = false)),
            lastMessage = null,
            unreadCount = 0,
            isPinned = false,
            createdAt = 0L,
            updatedAt = 0L,
            type = type,
            status = ConversationStatus.ACTIVE,
            avatarUrl = null,
        ),
    )

    private fun group() = ConversationMapper.toEntity(
        Conversation(
            id = GROUP_ID,
            name = "Projekat",
            participants = listOf(participant(OUR_GROUP_DID, isCurrentUser = true)),
            lastMessage = null,
            unreadCount = 0,
            isPinned = false,
            createdAt = 0L,
            updatedAt = 0L,
            type = ConversationType.GROUP,
            status = ConversationStatus.ACTIVE,
            avatarUrl = null,
        ),
    )

    private fun participant(did: String, isCurrentUser: Boolean) = Participant(
        userId = did,
        displayName = if (isCurrentUser) "Alice" else "Bob",
        avatarUrl = null,
        role = ParticipantRole.MEMBER,
        joinedAt = 0L,
        isCurrentUser = isCurrentUser,
    )
}
