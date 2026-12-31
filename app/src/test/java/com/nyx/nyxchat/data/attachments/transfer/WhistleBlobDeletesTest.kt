package com.nyx.nyxchat.data.attachments.transfer

import androidx.room.Room
import com.nyx.nyxchat.constants.AppConstants
import com.nyx.nyxchat.data.attachments.control.BlobControlFailure
import com.nyx.nyxchat.data.attachments.control.BlobControlResult
import com.nyx.nyxchat.data.local.database.TestAppDatabase
import com.nyx.nyxchat.domain.attachment.model.PeerFetchState
import com.nyx.nyxchat.domain.attachment.model.TransferState
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.model.MessageStatus
import com.nyx.nyxchat.domain.websocket.model.ControlResult
import com.nyx.nyxchat.domain.websocket.model.NackCode
import com.nyx.nyxchat.domain.whistle.ChatSpacing
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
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
        spacing = ChatSpacing({ false }, Random(1)),
        isUp = { it in up },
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
        aTurn()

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

    // one account at a time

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
