package com.nyx.nyxchat.data.attachments.transfer

import androidx.room.Room
import com.nyx.nyxchat.BuildConfig
import com.nyx.nyxchat.constants.AppConstants
import com.nyx.nyxchat.data.attachments.AttachmentFileStore
import com.nyx.nyxchat.data.attachments.control.BlobFeatureJudge
import com.nyx.nyxchat.data.attachments.control.BlobGrants
import com.nyx.nyxchat.data.attachments.control.WhistleBlobControl
import com.nyx.nyxchat.data.attachments.crypto.NyxBlob
import com.nyx.nyxchat.data.devices.NewMailboxWait
import com.nyx.nyxchat.data.local.database.TestAppDatabase
import com.nyx.nyxchat.data.local.database.dao.MailboxDao
import com.nyx.nyxchat.data.navia.NaviaManager
import com.nyx.nyxchat.data.tor.TorBridgeStore
import com.nyx.nyxchat.data.tor.TorController
import com.nyx.nyxchat.data.tor.TorStatus
import com.nyx.nyxchat.data.whistle.ControlReply
import com.nyx.nyxchat.data.whistle.MailboxLinks
import com.nyx.nyxchat.data.whistle.MailboxRegistry
import com.nyx.nyxchat.data.whistle.RecordingDeliveries
import com.nyx.nyxchat.data.whistle.RecordingPow
import com.nyx.nyxchat.data.whistle.ScriptedSockets
import com.nyx.nyxchat.data.whistle.WhistleControl
import com.nyx.nyxchat.data.whistle.WhistlePacked
import com.nyx.nyxchat.domain.attachment.model.TransferState
import com.nyx.nyxchat.domain.auth.LockDeadlineCheck
import com.nyx.nyxchat.domain.message.AppVisibility
import com.nyx.nyxchat.domain.message.DeliveredReceiptQueue
import com.nyx.nyxchat.domain.model.Message
import com.nyx.nyxchat.domain.model.MessageStatus
import com.nyx.nyxchat.domain.repository.WebSocketRepository
import com.nyx.nyxchat.domain.websocket.model.ControlResult
import com.nyx.nyxchat.domain.websocket.model.MediatorFeature
import com.nyx.nyxchat.domain.whistle.ChatSpacing
import com.nyx.nyxchat.unpackedOf
import com.nyx.nyxchat.utils.Base64Url
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import okhttp3.WebSocket
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.Executor
import kotlin.random.Random

/**
 * A share to three chats on mailboxes at Maximum, through the objects the app wires: the turns, the runner, the uploader and
 * the mailbox links, over sockets that open and authenticate only when the test lets them.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class WhistleTransfersLinksTest {

    private companion object {
        val CHATS = listOf("chat-a", "chat-b", "chat-c")

        /** A chat of the main account, which is on no mailbox. */
        const val MAIN_CHAT = "chat-main"
        const val DIAL_TIMEOUT_MS = 90_000L
        const val PAUSE_MIN_MS = 30_000L
        const val PAUSE_MAX_MS = 120_000L
        const val PADDED = 30_720L
        const val DIAL_MS = 3_000L
        const val UPLOAD_MS = 40_000L
    }

    @get:Rule
    val folder = TemporaryFolder()

    private lateinit var database: TestAppDatabase
    private lateinit var store: TransferStore
    private lateinit var noBackupDir: File

    private val sockets = ScriptedSockets()
    private val navia: NaviaManager = mock()
    private val tor: TorController = mock()

    /** The mailboxes whose link never comes up. */
    private val unreachable = mutableSetOf<String>()
    private val authFrames = mutableMapOf<String, String>()

    /** When each upload ran, by chat: from the start of its PUT to the end. */
    private val uploading = mutableListOf<Upload>()
    private class Upload(val chat: String, val startedAt: Long, var endedAt: Long = -1)

    private var uploadMs = UPLOAD_MS
    private val torState = MutableStateFlow<TorStatus>(TorStatus.Ready)

    /** When the first socket of each mailbox opened, to the mediator's 100 ms. */
    private val openedAt = mutableMapOf<String, Long>()

    /** The messages that wait for the other side, which a dispatch leaves `SENDING`. */
    private val waitingForPeer = mutableSetOf<String>()

    /** Whether a descriptor goes only on a link that is up, and when each went. */
    private var descriptorNeedsLink = false
    private val sentAt = mutableMapOf<String, Long>()

    private val visibility = object : AppVisibility {
        override fun isVisible(): Boolean = true
        override val starts: Flow<Unit> = MutableSharedFlow()
        override val stops: Flow<Unit> = MutableSharedFlow()
    }

    private fun didOf(chat: String) = "did:peer:2.$chat"

    @Before
    fun setUp() = runTest {
        // Queries on the calling thread, so virtual time waits for them
        val direct = Executor { it.run() }
        database = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), TestAppDatabase::class.java)
            .setQueryExecutor(direct)
            .setTransactionExecutor(direct)
            .allowMainThreadQueries()
            .build()
        store = TransferStore(database.attachmentDao(), database.messageDao(), database.transactionRunner(), { conversation -> didOf(conversation).takeIf { conversation != MAIN_CHAT } })
        noBackupDir = folder.newFolder("no_backup")
        whenever(tor.status).thenReturn(torState)
        CHATS.forEach { queue(it, TransferState.ENCRYPTED) }
    }

    /** A message of [chat] with one item in [state]. */
    private suspend fun queue(chat: String, state: TransferState) {
        database.conversationDao().insertConversation(testConversation(id = chat))
        database.messageDao().insertMessage(testMessage("message-$chat", conversationId = chat))
        ciphertextFile(File(noBackupDir, "attachments"), "$chat.nyxb", NyxBlob.ciphertextSize(PADDED))
        val item = testItem("item-$chat", "message-$chat", state, paddedSize = PADDED, localFile = "$chat.nyxb", blobKey = ByteArray(32) { 1 }, digest = ByteArray(32) { 2 })
        database.attachmentDao().insertAttachments(listOf(item.copy(conversationId = chat)))
    }

    @After
    fun tearDown() {
        database.close()
    }

    private fun TestScope.links(): MailboxLinks {
        val dao: MailboxDao = mock()
        val none = DeliveredReceiptQueue.None
        return MailboxLinks(
            tor = tor,
            bridges = TorBridgeStore(InMemoryAutoDownloadPreferences()),
            sockets = sockets,
            pow = RecordingPow(),
            navia = navia,
            deliveries = RecordingDeliveries(),
            visibility = visibility,
            registry = MailboxRegistry(navia, dagger.Lazy { dao }),
            attributes = dagger.Lazy { mock() },
            receipts = dagger.Lazy { none },
            lockDeadline = dagger.Lazy { LockDeadlineCheck { false } },
            scope = backgroundScope,
            clock = { testScheduler.currentTime },
            random = Random(7),
            maximum = { true },
        ).also { it.onSessionOpen() }
    }

    /** The mediator: each socket that opens is authenticated [DIAL_MS] later, unless its mailbox is [unreachable]. */
    private suspend fun TestScope.mediator() {
        doAnswer {
            val box = it.getArgument<String>(1)
            authFrames[box] = JSONObject(it.getArgument<String>(0)).getString("id")
            WhistlePacked(box, it.getArgument<String>(0), null)
        }.whenever(navia).packWhistleDirectIfOpen(any(), any(), any())
        backgroundScope.launch {
            var answered = 0
            while (true) {
                delay(100)
                while (answered < sockets.sockets.size) {
                    val index = answered++
                    val box = sockets.dids[index]
                    openedAt.getOrPut(box) { testScheduler.currentTime }
                    if (box !in unreachable) launch { authenticate(box, index) }
                }
            }
        }
    }

    private suspend fun authenticate(box: String, index: Int) {
        delay(DIAL_MS)
        val socket: WebSocket = sockets.sockets[index]
        val listener = sockets.listeners[index]
        val hello = JSONObject()
            .put("type", "https://didcomm.org/navia/1.0/hello")
            .put("challenge", Base64Url.encode(ByteArray(16) { (it + 1).toByte() }))
            .put("pow", JSONObject().put("alg", "sha256").put("bits_known", 8).put("bits_new", 20))
        listener.onMessage(socket, hello.toString())
        delay(100)
        val ack = "{\"protected\":\"eyJ\",\"ciphertext\":\"ACK-$box-$index\"}"
        val body = JSONObject()
            .put("ids", JSONArray(listOf(authFrames.getValue(box))))
            .put("session", JSONObject().put("nonce", "nonce-$index").put("features", JSONArray(listOf("blob/1"))))
        whenever(navia.unpackIfOpen(ack)).thenReturn(
            unpackedOf(id = "mediator-auth", msgType = "https://didcomm.org/navia/1.0/ack", body = body.toString(), from = BuildConfig.FIXED_MEDIATOR_DID, to = listOf(box)),
        )
        listener.onMessage(socket, ack)
    }

    private fun TestScope.dispatch(links: MailboxLinks?) = object : AttachmentDispatch {
        override suspend fun dispatchUploaded(messageId: String): Message? {
            val chat = messageId.removePrefix("message-")
            if (messageId in waitingForPeer || (descriptorNeedsLink && links != null && !links.isUp(didOf(chat)))) return null
            database.messageDao().transitionStatus(messageId, listOf(MessageStatus.SENDING.name), MessageStatus.SENT.name)
            sentAt[chat] = testScheduler.currentTime
            return null
        }

        override suspend fun awaitsPeer(messageId: String): Boolean = messageId in waitingForPeer
    }

    /** The runner of the main account's lane, as the app wires it: it tells the turns when it has used the network. */
    private fun TestScope.mainRunner(turns: DialTurns): TransferRunner {
        val files = AttachmentFileStore({ emptyList() }, StandardTestDispatcher(testScheduler), { noBackupDir })
        val grants = FakeBlobGrants().apply { grant() }
        val uploads = FakeBlobUploads()
        uploads.onPut = {
            delay(UPLOAD_MS)
            uploads.putAnswers += BlobPutResult.Complete
        }
        val socket: WebSocketRepository = mock { onBlocking { awaitConnected(any()) } doReturn true }
        return TransferRunner(
            session = { true },
            store = dagger.Lazy { store },
            preparer = dagger.Lazy { error("nothing to prepare") },
            uploader = dagger.Lazy { ItemUploader(store, grants, uploads, files, { true }, FakeWhistleAttachments()) { 1L } },
            dispatch = dagger.Lazy { dispatch(null) },
            webSocketRepository = dagger.Lazy { socket },
            downloads = dagger.Lazy { DownloadStore(database.attachmentDao(), database.messageDao(), database.conversationDao(), database.transactionRunner()) },
            downloader = dagger.Lazy { error("nothing to download") },
            tapped = TappedDownloads(),
            failures = TransferFailures(),
            sleep = { delay(it) },
            lane = TransferLane.MAIN,
            networkReady = { true },
            usedNetwork = turns::owe,
        )
    }

    private fun TestScope.turns() = DialTurns(ChatSpacing({ true }, Random(1))) { testScheduler.currentTime }

    private fun TestScope.transfers(links: MailboxLinks, turns: DialTurns = turns(), main: TransferRunner = mainRunner(turns)): WhistleTransfers {
        val files = AttachmentFileStore({ emptyList() }, StandardTestDispatcher(testScheduler), { noBackupDir })
        val lanes = object : WhistleBlobLanes {
            override suspend fun accountOf(conversationId: String) = BlobAccount(didOf(conversationId), mailbox = true)

            override suspend fun laneOf(conversationId: String): BlobLane {
                val did = didOf(conversationId)
                val wired = WhistleBlobControl(did, { true }, { null }, links, BlobFeatureJudge(), needsTarget = false)
                val answered = FakeBlobGrants()
                // A link that is down answers as the app's own control does, and is woken; one that is up grants
                val grants = object : BlobGrants by answered {
                    override suspend fun requestUpload(ciphertextSize: Long, transports: List<BlobTransport>) = if (!links.isUp(did)) {
                        wired.requestUpload(ciphertextSize, transports)
                    } else {
                        answered.grant()
                        answered.requestUpload(ciphertextSize, transports)
                    }
                }
                val uploads = FakeBlobUploads()
                uploads.onPut = {
                    val upload = Upload(conversationId, testScheduler.currentTime)
                    uploading += upload
                    delay(uploadMs)
                    upload.endedAt = testScheduler.currentTime
                    uploads.putAnswers += BlobPutResult.Complete
                }
                return BlobLane(grants, uploads, FakeBlobDownloads())
            }
        }
        val dispatch = dispatch(links)
        val runner = TransferRunner(
            session = { true },
            store = dagger.Lazy { store },
            preparer = dagger.Lazy { error("nothing to prepare") },
            uploader = dagger.Lazy { ItemUploader(store, FakeBlobGrants(), FakeBlobUploads(), files, { true }, FakeWhistleAttachments(), lanes) { 1L } },
            dispatch = dagger.Lazy { dispatch },
            webSocketRepository = dagger.Lazy { mock<WebSocketRepository>() },
            downloads = dagger.Lazy { DownloadStore(database.attachmentDao(), database.messageDao(), database.conversationDao(), database.transactionRunner()) },
            downloader = dagger.Lazy { error("nothing to download") },
            tapped = TappedDownloads(),
            failures = TransferFailures(),
            sleep = { delay(it) },
            lane = TransferLane.WHISTLE,
            networkReady = { true },
        )
        val control = object : WhistleControl {
            override val authentications: SharedFlow<String> = MutableSharedFlow()
            override suspend fun request(whistleDid: String, type: String, requires: Set<MediatorFeature>, members: JSONObject, timeoutMs: Long): ControlReply = ControlReply(ControlResult.NotSent(ControlResult.NotSent.Reason.NOT_CONNECTED), 0)
        }
        val spacing = ChatSpacing({ true }, Random(1))
        return WhistleTransfers(
            runner = dagger.Lazy { runner },
            session = { true },
            visibility = visibility,
            control = control,
            mailboxes = dagger.Lazy { links },
            whistles = dagger.Lazy { mock() },
            tor = tor,
            scope = backgroundScope,
            lanes = dagger.Lazy { lanes },
            spacing = spacing,
            turns = turns,
            main = dagger.Lazy { main },
            waits = dagger.Lazy { mock<NewMailboxWait> { onBlocking { holdsSealing(any()) } doReturn false } },
        )
    }

    /** The share's hand-overs, one gap apart at the closest the app makes them. */
    private fun TestScope.share(transfers: WhistleTransfers) {
        CHATS.forEach { chat ->
            transfers.kickInTurn(chat)
            advanceTimeBy(AppConstants.Mailbox.CATCH_UP_GAP_MIN_MS)
        }
    }

    private fun TestScope.letTime(millis: Long = 20 * 60_000L) {
        advanceTimeBy(millis)
        runCurrent()
    }

    private fun assertOneAtATime(vararg chats: String) {
        assertEquals(chats.toList(), uploading.map { it.chat })
        uploading.zipWithNext { first, next ->
            assertTrue("${next.chat} started before ${first.chat} ended and a gap passed", next.startedAt - first.endedAt >= AppConstants.Mailbox.CATCH_UP_GAP_MIN_MS)
        }
    }

    @Test
    fun `a share to three chats whose links are down uploads them one at a time, and dials one at a time`() = runTest {
        val links = links()
        mediator()
        val transfers = transfers(links)

        share(transfers)
        // While the first chat uploads, no other mailbox has been dialled
        advanceTimeBy(UPLOAD_MS / 2)
        assertEquals(listOf(didOf("chat-a")), sockets.dids.distinct())
        letTime()

        assertOneAtATime("chat-a", "chat-b", "chat-c")
    }

    @Test
    fun `after a kill the links that the sweep brings up together still upload one chat at a time`() = runTest {
        val links = links()
        mediator()
        val transfers = transfers(links)

        transfers.resume()
        CHATS.forEach { links.wake(didOf(it)) }
        letTime()

        assertOneAtATime(*uploading.map { it.chat }.toTypedArray())
        assertEquals(CHATS.toSet(), uploading.map { it.chat }.toSet())
    }

    @Test
    fun `a chat whose link does not come up gives its turn away and uploads once it does`() = runTest {
        unreachable += didOf("chat-b")
        val links = links()
        mediator()
        val transfers = transfers(links)

        share(transfers)
        letTime()
        assertOneAtATime("chat-a", "chat-c")

        unreachable.clear()
        letTime()

        assertOneAtATime("chat-a", "chat-c", "chat-b")
    }

    @Test
    fun `a send by hand in a chat that waits for its turn goes at once`() = runTest {
        val links = links()
        mediator()
        val transfers = transfers(links)

        share(transfers)
        advanceTimeBy(UPLOAD_MS / 2)
        transfers.kick("chat-c")
        advanceTimeBy(DIAL_MS * 2)
        runCurrent()

        assertEquals("beside the first chat's upload", listOf("chat-a", "chat-c"), uploading.map { it.chat })
        letTime()
        assertEquals("and the second chat still has its turn", listOf("chat-a", "chat-c", "chat-b"), uploading.map { it.chat })
    }

    @Test
    fun `a chat whose link does not come up pauses the whole line`() = runTest {
        unreachable += didOf("chat-a")
        val links = links()
        mediator()
        val transfers = transfers(links)

        share(transfers)
        letTime()

        val after = openedAt.getValue(didOf("chat-b")) - openedAt.getValue(didOf("chat-a"))
        assertTrue("the next chat was dialled $after ms after the failed one, with no pause", after >= DIAL_TIMEOUT_MS + PAUSE_MIN_MS)
        assertTrue("the failed chat had another turn before the next one: $after ms", after <= DIAL_TIMEOUT_MS + PAUSE_MAX_MS + 1_000)
        assertOneAtATime("chat-b", "chat-c")
    }

    @Test
    fun `the first turn after Tor returns waits a gap, as the main account connects then`() = runTest {
        val links = links()
        mediator()
        val transfers = transfers(links)
        // The lane listens from here on
        transfers.kickInTurn("no such chat")
        letTime()
        torState.value = TorStatus.Off
        letTime()

        torState.value = TorStatus.Ready
        runCurrent()
        transfers.kickInTurn("chat-a")
        letTime(AppConstants.Mailbox.CATCH_UP_GAP_MIN_MS - 1)

        assertEquals("dialled together with the main account", emptyList<String>(), sockets.dids)
        letTime()
        assertEquals(listOf("chat-a"), uploading.map { it.chat })
    }

    @Test
    fun `a main upload that has just ended is followed by a gap before a mailbox is dialled`() = runTest {
        queue(MAIN_CHAT, TransferState.ENCRYPTED)
        val links = links()
        mediator()
        val turns = turns()
        val main = mainRunner(turns)
        val transfers = transfers(links, turns, main)

        backgroundScope.launch { main.run(setOf(TransferPhase.UPLOAD), conversationId = MAIN_CHAT) }
        letTime(UPLOAD_MS + 100)
        assertTrue("the main upload went", MAIN_CHAT in sentAt)
        transfers.kickInTurn("chat-a")
        letTime(AppConstants.Mailbox.CATCH_UP_GAP_MIN_MS - 500)

        assertEquals("dialled right behind the main account's upload", emptyList<String>(), sockets.dids)
        letTime()
        assertEquals(listOf("chat-a"), uploading.map { it.chat })
    }

    @Test
    fun `a message that waits only for its peer's session takes one turn and no dial again`() = runTest {
        waitingForPeer += "message-chat-a"
        val links = links()
        mediator()
        val transfers = transfers(links)

        transfers.kickInTurn("chat-a")
        letTime(60 * 60_000L)

        assertEquals("the link is dialled again for nothing", listOf(didOf("chat-a")), sockets.dids)
    }

    @Test
    fun `a message of the main account that waits for its peer's session holds no mailbox turn`() = runTest {
        queue(MAIN_CHAT, TransferState.UPLOADED)
        waitingForPeer += "message-$MAIN_CHAT"
        val links = links()
        mediator()
        val transfers = transfers(links)

        transfers.kickInTurn("chat-a")
        letTime(60_000)

        assertEquals(listOf("chat-a"), uploading.map { it.chat })
    }

    @Test
    fun `a link that closed under a long upload is brought up again inside the turn, before the next chat is dialled`() = runTest {
        descriptorNeedsLink = true
        uploadMs = 3 * 60_000L
        val links = links()
        mediator()
        val transfers = transfers(links)

        transfers.kickInTurn("chat-a")
        transfers.kickInTurn("chat-b")
        letTime(60 * 60_000L)

        assertTrue("chat-a's message never went", "chat-a" in sentAt)
        assertTrue("chat-b was dialled before chat-a's message had gone", sentAt.getValue("chat-a") < openedAt.getValue(didOf("chat-b")))
    }
}
