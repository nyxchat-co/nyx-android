package com.nyx.nyxchat.data.attachments.transfer

import androidx.room.Room
import com.nyx.nyxchat.BuildConfig
import com.nyx.nyxchat.constants.AppConstants
import com.nyx.nyxchat.data.attachments.control.BlobControlFailure
import com.nyx.nyxchat.data.attachments.control.BlobControlResult
import com.nyx.nyxchat.data.local.database.TestAppDatabase
import com.nyx.nyxchat.data.navia.NaviaManager
import com.nyx.nyxchat.data.tor.TorBridgeStore
import com.nyx.nyxchat.data.tor.TorController
import com.nyx.nyxchat.data.tor.TorStatus
import com.nyx.nyxchat.data.whistle.RecordingDeliveries
import com.nyx.nyxchat.data.whistle.RecordingPow
import com.nyx.nyxchat.data.whistle.ScriptedSockets
import com.nyx.nyxchat.data.whistle.WhistleLinks
import com.nyx.nyxchat.data.whistle.WhistlePacked
import com.nyx.nyxchat.domain.attachment.model.PeerFetchState
import com.nyx.nyxchat.domain.attachment.model.TransferState
import com.nyx.nyxchat.domain.message.AppVisibility
import com.nyx.nyxchat.domain.message.DeliveredReceiptQueue
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.model.MessageStatus
import com.nyx.nyxchat.domain.websocket.model.ControlResult
import com.nyx.nyxchat.domain.websocket.model.NackCode
import com.nyx.nyxchat.domain.whistle.ChatSpacing
import com.nyx.nyxchat.domain.whistle.repository.WhistleRepository
import com.nyx.nyxchat.unpackedOf
import com.nyx.nyxchat.utils.Base64Url
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.json.JSONArray
import org.json.JSONObject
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
 * [WhistleBlobDeletes] (`docs/protocols/attachments.md`, "Lifetimes"): once a whistle gateway reports an item
 * `fetched`, one `blob-delete` per item goes through the blob control, the item's marker becomes
 * `DONE` on `blob-deleted` or on a refusal that leaves nothing to do, and stays `PENDING` for the
 * next pass on anything that may pass; the row and the local copy stay. Passes run on a wake and
 * on each connection, only with a usable session.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class WhistleBlobDeletesTest {

    private companion object {
        const val WHISTLE_ID = "whistle-1"
        const val OTHER_WHISTLE_ID = "whistle-2"
        const val MESSAGE_ID = "sent-1"
        const val OTHER_MESSAGE_ID = "sent-2"
        const val FIRST_BLOB = "AAAAAAAAAAAAAAAAAAAAAA"
        const val SECOND_BLOB = "BBBBBBBBBBBBBBBBBBBBBB"
        const val THIRD_BLOB = "CCCCCCCCCCCCCCCCCCCCCC"
    }

    @get:Rule
    val folder = TemporaryFolder()

    private lateinit var database: TestAppDatabase
    private lateinit var store: TransferStore
    private val grants = FakeBlobGrants()

    /** The grants of the second whistle account, whose link is its own. */
    private val otherGrants = FakeBlobGrants()

    /** Each whistle thread's lane has its account's grants for its deletes: the account's own link, never the main socket. */
    private val lanes = object : WhistleBlobLanes {
        override suspend fun laneOf(conversationId: String): BlobLane? = BlobLane(if (conversationId == OTHER_WHISTLE_ID) otherGrants else grants, FakeBlobUploads(), FakeBlobDownloads())

        override suspend fun accountOf(conversationId: String): BlobAccount? = BlobAccount(didOf(conversationId), mailbox = false)
    }
    private val authentications = MutableSharedFlow<String>()
    private val up = mutableSetOf<String>()

    /** The accounts whose link a turn brings up, and those a turn gave up on. */
    private val dialled = mutableListOf<String>()
    private val visibility = object : AppVisibility {
        var visible = true
        override fun isVisible(): Boolean = visible
        override val starts = MutableSharedFlow<Unit>()
        override val stops = MutableSharedFlow<Unit>()
    }

    private fun didOf(conversationId: String) = "did:peer:2.$conversationId"
    private var usable = true

    @Before
    fun setUp() = runTest {
        // Room on the calling thread, so runCurrent runs the passes in the background to their end
        val direct = Executor { it.run() }
        database = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), TestAppDatabase::class.java)
            .allowMainThreadQueries()
            .setQueryExecutor(direct)
            .setTransactionExecutor(direct)
            .build()
        store = TransferStore(database.attachmentDao(), database.messageDao(), InlineTransactionRunner)
        database.conversationDao().insertConversation(testConversation(id = WHISTLE_ID, type = ConversationType.WHISTLE))
        database.messageDao().insertMessage(testMessage(MESSAGE_ID, status = MessageStatus.DELIVERED, conversationId = WHISTLE_ID))
    }

    @After
    fun tearDown() {
        database.close()
    }

    private fun TestScope.turns() = DialTurns(ChatSpacing({ false }, Random(1))) { testScheduler.currentTime }

    private fun TestScope.deletes(turns: DialTurns = turns()) = WhistleBlobDeletes(
        session = { usable },
        store = dagger.Lazy { store },
        whistleLanes = dagger.Lazy { lanes },
        authentications = authentications,
        scope = backgroundScope,
        links = AccountLinks(
            // A dial that comes up stays up
            dial = {
                dialled += it.did
                up += it.did
                true
            },
            giveUp = { },
            isUp = { it.did in up },
        ),
        visibility = visibility,
        torStatus = MutableStateFlow<TorStatus>(TorStatus.Ready),
        turns = turns,
    )

    /** An item this device uploaded to the thread, [index] of [messageId], with its local copy. */
    private suspend fun uploaded(id: String, index: Int, blobId: String, localFile: String, messageId: String = MESSAGE_ID, conversationId: String = TEST_CONVERSATION_ID) {
        File(folder.root, localFile).writeBytes(ByteArray(16))
        database.attachmentDao().insertAttachments(
            listOf(
                testItem(id, messageId, TransferState.UPLOADED, index = index, blobId = blobId, localFile = localFile, blobKey = ByteArray(32), digest = ByteArray(32))
                    .copy(conversationId = conversationId),
            ),
        )
    }

    /** The gateway's report for [index] of [messageId], as the fetch-status write applies it. */
    private suspend fun fetched(index: Int, messageId: String = MESSAGE_ID) = database.attachmentDao().setPeerFetchState(messageId, index, PeerFetchState.FETCHED.name)

    private suspend fun marker(id: String) = database.attachmentDao().getAttachment(id)?.peerDeleteState

    // once per item

    @Test
    fun `should send one blob-delete per fetched item and mark it DONE on the answer`() = runTest {
        // Given - two items, the first fetched
        uploaded("a", 0, FIRST_BLOB, "a.nyxb")
        uploaded("b", 1, SECOND_BLOB, "b.nyxb")
        fetched(0)
        val deletes = deletes()

        // When
        deletes.wake()
        runCurrent()

        // Then - the first blob only
        assertEquals(listOf(FIRST_BLOB), grants.deleted)
        assertEquals(PeerDeleteState.DONE.name, marker("a"))
        assertNull(marker("b"))

        // When - the second is fetched, and the deletes are woken again and again
        fetched(1)
        deletes.wake()
        runCurrent()
        deletes.wake()
        authentications.emit(didOf(TEST_CONVERSATION_ID))
        runCurrent()

        // Then - each blob once
        assertEquals(listOf(FIRST_BLOB, SECOND_BLOB), grants.deleted)
        assertEquals(PeerDeleteState.DONE.name, marker("b"))
    }

    @Test
    fun `should keep the row and the local copy`() = runTest {
        // Given
        uploaded("a", 0, FIRST_BLOB, "a.nyxb")
        fetched(0)

        // When
        deletes().wake()
        runCurrent()

        // Then
        val row = database.attachmentDao().getAttachment("a")
        assertNotNull(row)
        assertEquals(TransferState.UPLOADED.name, row!!.transferState)
        assertEquals(FIRST_BLOB, row.blobId)
        assertEquals("a.nyxb", row.localFile)
        assertEquals(PeerFetchState.FETCHED.name, row.peerFetchState)
        assertEquals(true, File(folder.root, "a.nyxb").isFile)
    }

    // answers

    @Test
    fun `should mark DONE on gone and on forbidden, which leave nothing to do`() = runTest {
        // Given
        uploaded("a", 0, FIRST_BLOB, "a.nyxb")
        uploaded("b", 1, SECOND_BLOB, "b.nyxb")
        fetched(0)
        fetched(1)
        grants.deleteAnswers += BlobControlResult.Failed(BlobControlFailure.Refused(NackCode.GONE, null))
        grants.deleteAnswers += BlobControlResult.Failed(BlobControlFailure.Refused(NackCode.FORBIDDEN, null))
        val deletes = deletes()

        // When
        deletes.wake()
        runCurrent()
        deletes.wake()
        runCurrent()

        // Then - both settled after one request each
        assertEquals(listOf(FIRST_BLOB, SECOND_BLOB), grants.deleted)
        assertEquals(PeerDeleteState.DONE.name, marker("a"))
        assertEquals(PeerDeleteState.DONE.name, marker("b"))
    }

    @Test
    fun `should keep PENDING on a transient failure and send again on the next pass`() = runTest {
        // Given - the first answer asks to come back later, the second has no answer at all
        uploaded("a", 0, FIRST_BLOB, "a.nyxb")
        fetched(0)
        grants.deleteAnswers += BlobControlResult.Failed(BlobControlFailure.Refused(NackCode.UNAVAILABLE, 30))
        grants.deleteAnswers += BlobControlResult.Failed(BlobControlFailure.Unanswered(connectionLost = false))
        val deletes = deletes()

        // When - the first two passes
        deletes.wake()
        runCurrent()
        assertEquals(PeerDeleteState.PENDING.name, marker("a"))
        authentications.emit(didOf(TEST_CONVERSATION_ID))
        runCurrent()

        // Then - still owed
        assertEquals(PeerDeleteState.PENDING.name, marker("a"))

        // When - the next connection, which answers
        authentications.emit(didOf(TEST_CONVERSATION_ID))
        runCurrent()

        // Then
        assertEquals(listOf(FIRST_BLOB, FIRST_BLOB, FIRST_BLOB), grants.deleted)
        assertEquals(PeerDeleteState.DONE.name, marker("a"))
    }

    @Test
    fun `should end the pass at a connection that is gone, and go on at the next`() = runTest {
        // Given - two owed, and no connection for the first
        uploaded("a", 0, FIRST_BLOB, "a.nyxb")
        uploaded("b", 1, SECOND_BLOB, "b.nyxb")
        fetched(0)
        fetched(1)
        grants.deleteAnswers += BlobControlResult.Failed(BlobControlFailure.NotSent(ControlResult.NotSent.Reason.NOT_CONNECTED))
        val deletes = deletes()

        // When
        deletes.wake()
        runCurrent()

        // Then - the second was not asked on that connection
        assertEquals(listOf(FIRST_BLOB), grants.deleted)
        assertEquals(PeerDeleteState.PENDING.name, marker("a"))
        assertEquals(PeerDeleteState.PENDING.name, marker("b"))

        // When - the next connection
        authentications.emit(didOf(TEST_CONVERSATION_ID))
        runCurrent()

        // Then
        assertEquals(listOf(FIRST_BLOB, FIRST_BLOB, SECOND_BLOB), grants.deleted)
        assertEquals(PeerDeleteState.DONE.name, marker("a"))
        assertEquals(PeerDeleteState.DONE.name, marker("b"))
    }

    @Test
    fun `should go on with the other whistle accounts when one account has no connection, and ask that one again at its next connection`() = runTest {
        // Given - the oldest item's account has no link, a newer item of a second account has one, and so has a newer item of the first
        database.conversationDao().insertConversation(testConversation(id = OTHER_WHISTLE_ID, type = ConversationType.WHISTLE))
        database.messageDao().insertMessage(testMessage(OTHER_MESSAGE_ID, status = MessageStatus.DELIVERED, conversationId = OTHER_WHISTLE_ID, timestamp = 2_000))
        uploaded("a", 0, FIRST_BLOB, "a.nyxb", conversationId = WHISTLE_ID)
        uploaded("b", 1, SECOND_BLOB, "b.nyxb", conversationId = WHISTLE_ID)
        uploaded("c", 0, THIRD_BLOB, "c.nyxb", messageId = OTHER_MESSAGE_ID, conversationId = OTHER_WHISTLE_ID)
        fetched(0)
        fetched(1)
        fetched(0, OTHER_MESSAGE_ID)
        grants.deleteAnswers += BlobControlResult.Failed(BlobControlFailure.NotSent(ControlResult.NotSent.Reason.NOT_CONNECTED))
        val deletes = deletes()

        // When
        deletes.wake()
        // The first account's turn left work, so the line pauses before the other account's
        advanceTimeBy(afterAPause)
        runCurrent()

        // Then - the first account was asked once and its second item waits behind that answer; the other account's delete went
        assertEquals(listOf(FIRST_BLOB), grants.deleted)
        assertEquals(listOf(THIRD_BLOB), otherGrants.deleted)
        assertEquals(PeerDeleteState.PENDING.name, marker("a"))
        assertEquals(PeerDeleteState.PENDING.name, marker("b"))
        assertEquals(PeerDeleteState.DONE.name, marker("c"))

        // When - the first account's link comes up
        authentications.emit(didOf(WHISTLE_ID))
        runCurrent()

        // Then
        assertEquals(listOf(FIRST_BLOB, FIRST_BLOB, SECOND_BLOB), grants.deleted)
        assertEquals(PeerDeleteState.DONE.name, marker("a"))
        assertEquals(PeerDeleteState.DONE.name, marker("b"))
    }

    @Test
    fun `should settle an item of a whistle whose request was refused on the device, asking nothing`() = runTest {
        // Given - the whistle is closed: its lane refuses every request itself
        uploaded("a", 0, FIRST_BLOB, "a.nyxb")
        fetched(0)
        grants.deleteAnswers += BlobControlResult.Failed(BlobControlFailure.InvalidRequest)

        // When
        deletes().wake()
        runCurrent()

        // Then - done for good, and not asked again
        assertEquals(PeerDeleteState.DONE.name, marker("a"))
        authentications.emit(didOf(TEST_CONVERSATION_ID))
        runCurrent()
        assertEquals(listOf(FIRST_BLOB), grants.deleted)
    }

    // restarts and the session

    @Test
    fun `should send what a process that died left owed, once the next one is woken`() = runTest {
        // Given - marked in a process that died before its delete went out
        uploaded("a", 0, FIRST_BLOB, "a.nyxb")
        fetched(0)

        // When - a new process, at its PIN
        deletes().wake()
        runCurrent()

        // Then
        assertEquals(listOf(FIRST_BLOB), grants.deleted)
        assertEquals(PeerDeleteState.DONE.name, marker("a"))
    }

    @Test
    fun `should send nothing and read nothing without a usable session`() = runTest {
        // Given
        uploaded("a", 0, FIRST_BLOB, "a.nyxb")
        fetched(0)
        usable = false
        val deletes = deletes()

        // When
        deletes.wake()
        authentications.emit(didOf(TEST_CONVERSATION_ID))
        runCurrent()

        // Then
        assertEquals(emptyList<String>(), grants.deleted)
        assertEquals(PeerDeleteState.PENDING.name, marker("a"))

        // When - the PIN
        usable = true
        deletes.wake()
        runCurrent()

        // Then
        assertEquals(listOf(FIRST_BLOB), grants.deleted)
    }

    @Test
    fun `should run on a connection once it was woken, with nothing marked meanwhile`() = runTest {
        // Given - woken with nothing owed
        val deletes = deletes()
        deletes.wake()
        runCurrent()
        uploaded("a", 0, FIRST_BLOB, "a.nyxb")
        fetched(0)

        // When - the next connection
        authentications.emit(didOf(TEST_CONVERSATION_ID))
        runCurrent()

        // Then
        assertEquals(listOf(FIRST_BLOB), grants.deleted)
    }

    // with the real links

    private val sockets = ScriptedSockets()
    private val navia: NaviaManager = mock()
    private val tor: TorController = mock()
    private val unreachable = mutableSetOf<String>()

    /** When the first socket of each account opened, to the mediator's 100 ms. */
    private val openedAt = LinkedHashMap<String, Long>()

    private suspend fun TestScope.links(): WhistleLinks {
        whenever(tor.status).thenReturn(MutableStateFlow<TorStatus>(TorStatus.Ready))
        val repository: WhistleRepository = mock { onBlocking { linkedWhistles() } doReturn emptyList() }
        val authFrames = mutableMapOf<String, String>()
        whenever(navia.whistleEstablished(any())).thenReturn(false)
        doAnswer {
            val box = it.getArgument<String>(1)
            authFrames[box] = JSONObject(it.getArgument<String>(0)).getString("id")
            WhistlePacked(box, it.getArgument<String>(0), null)
        }.whenever(navia).packWhistleDirectIfOpen(any(), any(), any())
        // The mediator: each socket that opens is authenticated three seconds later, unless its account is unreachable
        backgroundScope.launch {
            var answered = 0
            while (true) {
                delay(100)
                while (answered < sockets.sockets.size) {
                    val index = answered++
                    val box = sockets.dids[index]
                    openedAt.getOrPut(box) { testScheduler.currentTime }
                    if (box !in unreachable) launch { authenticate(box, index, authFrames) }
                }
            }
        }
        return WhistleLinks(
            tor = tor,
            bridges = TorBridgeStore(InMemoryAutoDownloadPreferences()),
            sockets = sockets,
            pow = RecordingPow(),
            navia = navia,
            deliveries = RecordingDeliveries(),
            visibility = visibility,
            whistles = dagger.Lazy { repository },
            receipts = dagger.Lazy { DeliveredReceiptQueue.None },
            scope = backgroundScope,
            clock = { testScheduler.currentTime },
            random = Random(7),
        ).also { it.onSessionOpen() }
    }

    private suspend fun authenticate(box: String, index: Int, authFrames: Map<String, String>) {
        delay(3_000)
        val socket = sockets.sockets[index]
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

    /** The deletes as the app wires them, over [links], in [line]. */
    private fun TestScope.wired(links: WhistleLinks, line: DialTurns = turns()) = WhistleBlobDeletes(
        session = { usable },
        store = dagger.Lazy { store },
        whistleLanes = dagger.Lazy { lanes },
        control = links,
        scope = backgroundScope,
        whistles = dagger.Lazy { links },
        visibility = visibility,
        tor = tor,
        turns = line,
    )

    @Test
    fun `should ask an account on the link its turn brought up, and dial the next only a pause after one that did not come up`() = runTest {
        twoAccountsOwe()
        unreachable += didOf(WHISTLE_ID)

        wired(links()).wake()
        advanceTimeBy(60 * 60_000L)

        val after = openedAt.getValue(didOf(OTHER_WHISTLE_ID)) - openedAt.getValue(didOf(WHISTLE_ID))
        assertTrue("the second account was dialled $after ms after the first", after >= 120_000)
        assertEquals("nothing is asked on a link that never came up", emptyList<String>(), grants.deleted)
        assertEquals(listOf(THIRD_BLOB), otherGrants.deleted)
    }

    @Test
    fun `should stop the turn when the app leaves, and dial no further account`() = runTest {
        twoAccountsOwe()
        unreachable += didOf(WHISTLE_ID)
        val line = turns()

        wired(links(), line).wake()
        advanceTimeBy(10_000)
        visibility.visible = false
        visibility.stops.emit(Unit)
        var free = false
        backgroundScope.launch {
            line.take {
                free = true
                TurnEnd.UNUSED
            }
        }
        advanceTimeBy(AppConstants.Mailbox.CATCH_UP_GAP_MAX_MS + 1)
        assertTrue("the turn went on in the background, waiting for its link", free)
        advanceTimeBy(60 * 60_000L)

        assertEquals(listOf(didOf(WHISTLE_ID)), sockets.dids.distinct())
        assertEquals(emptyList<String>(), grants.deleted + otherGrants.deleted)
    }

    @Test
    fun `should ask only the account a fetch report is for`() = runTest {
        twoAccountsOwe()

        wired(links()).fetched(OTHER_MESSAGE_ID)
        advanceTimeBy(60 * 60_000L)

        assertEquals(listOf(didOf(OTHER_WHISTLE_ID)), sockets.dids.distinct())
        assertEquals(emptyList<String>() to listOf(THIRD_BLOB), grants.deleted to otherGrants.deleted)
    }

    // one account at a time

    /** Past the longest pause after one failed turn and the longest gap. */
    private val afterAPause = 120_000L + AppConstants.Mailbox.CATCH_UP_GAP_MAX_MS + 1

    /** The longest a gap between two accounts lasts. */
    private fun TestScope.aTurn() {
        advanceTimeBy(AppConstants.Mailbox.CATCH_UP_GAP_MAX_MS + 1)
        runCurrent()
    }

    /** A second whistle account that owes a delete beside the first. */
    private suspend fun twoAccountsOwe() {
        database.conversationDao().insertConversation(testConversation(id = OTHER_WHISTLE_ID, type = ConversationType.WHISTLE))
        database.messageDao().insertMessage(testMessage(OTHER_MESSAGE_ID, status = MessageStatus.DELIVERED, conversationId = OTHER_WHISTLE_ID, timestamp = 2_000))
        uploaded("a", 0, FIRST_BLOB, "a.nyxb", conversationId = WHISTLE_ID)
        uploaded("c", 0, THIRD_BLOB, "c.nyxb", messageId = OTHER_MESSAGE_ID, conversationId = OTHER_WHISTLE_ID)
        fetched(0)
        fetched(0, OTHER_MESSAGE_ID)
    }

    @Test
    fun `should wake the link of the next account a gap after the one before`() = runTest {
        twoAccountsOwe()

        deletes().wake()
        runCurrent()

        assertEquals(listOf(FIRST_BLOB), grants.deleted)
        assertEquals("the second link is not dialled with the first", emptyList<String>(), otherGrants.deleted)

        aTurn()

        assertEquals(listOf(THIRD_BLOB), otherGrants.deleted)
    }

    @Test
    fun `should owe a gap before the first dial after a PIN, which connects the main account`() = runTest {
        twoAccountsOwe()
        val turns = turns()
        turns.owe()

        deletes(turns).wake()
        runCurrent()

        assertEquals(emptyList<String>(), grants.deleted + otherGrants.deleted)
        aTurn()
        aTurn()
        assertEquals(listOf(FIRST_BLOB, THIRD_BLOB), grants.deleted + otherGrants.deleted)
    }

    @Test
    fun `should ask an account whose link is up without a gap`() = runTest {
        twoAccountsOwe()
        up += didOf(OTHER_WHISTLE_ID)

        deletes().wake()
        runCurrent()

        assertEquals(listOf(THIRD_BLOB), otherGrants.deleted)
    }

    @Test
    fun `should not hold one account's delete behind another account's unanswered one`() = runTest {
        twoAccountsOwe()
        up += didOf(WHISTLE_ID)
        up += didOf(OTHER_WHISTLE_ID)
        grants.onDelete = { awaitCancellation() }

        deletes().wake()
        runCurrent()

        assertEquals("the second delete waits for the first account's answer", listOf(THIRD_BLOB), otherGrants.deleted)
    }

    @Test
    fun `should ask the accounts whose link is up before any turn`() = runTest {
        twoAccountsOwe()
        up += didOf(OTHER_WHISTLE_ID)
        val turns = turns()
        turns.owe()

        deletes(turns).wake()
        runCurrent()

        assertEquals(emptyList<String>() to listOf(THIRD_BLOB), grants.deleted to otherGrants.deleted)
    }

    @Test
    fun `should stop what is being asked at once when the app leaves`() = runTest {
        uploaded("a", 0, FIRST_BLOB, "a.nyxb", conversationId = WHISTLE_ID)
        uploaded("b", 1, SECOND_BLOB, "b.nyxb", conversationId = WHISTLE_ID)
        fetched(0)
        fetched(1)
        up += didOf(WHISTLE_ID)
        val answer = CompletableDeferred<Unit>()
        grants.onDelete = { answer.await() }
        deletes().wake()
        runCurrent()

        visibility.visible = false
        visibility.stops.emit(Unit)
        runCurrent()
        answer.complete(Unit)
        runCurrent()

        assertEquals("and nothing further is asked", emptyList<String>(), grants.deleted)
        assertEquals(PeerDeleteState.PENDING.name to PeerDeleteState.PENDING.name, marker("a") to marker("b"))
    }

    @Test
    fun `should ask only for the account whose link authenticated`() = runTest {
        // Given - woken with nothing owed
        val deletes = deletes()
        deletes.wake()
        runCurrent()
        twoAccountsOwe()

        // When
        authentications.emit(didOf(OTHER_WHISTLE_ID))
        aTurn()

        // Then
        assertEquals(listOf(THIRD_BLOB), otherGrants.deleted)
        assertEquals(emptyList<String>(), grants.deleted)
    }
}
