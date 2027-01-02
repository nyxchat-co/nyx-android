package com.nyx.nyxchat.data.websocket

import android.database.sqlite.SQLiteDatabaseLockedException
import android.database.sqlite.SQLiteFullException
import android.util.Log
import androidx.room.Room
import com.nyx.nyxchat.constants.AppConstants
import com.nyx.nyxchat.data.local.database.TestAppDatabase
import com.nyx.nyxchat.data.local.database.dao.AccountDao
import com.nyx.nyxchat.data.local.database.dao.ConversationDao
import com.nyx.nyxchat.data.local.database.entity.InboxJournalEntity
import com.nyx.nyxchat.data.local.database.entity.InboxState
import com.nyx.nyxchat.data.local.preferences.UserPreferences
import com.nyx.nyxchat.data.navia.NaviaManager
import com.nyx.nyxchat.data.repository.MediatorDidRepositoryImpl
import com.nyx.nyxchat.data.websocket.control.ControlCorrelator
import com.nyx.nyxchat.domain.auth.ChatsDamagedException
import com.nyx.nyxchat.domain.auth.KeyGate
import com.nyx.nyxchat.domain.auth.NoEngagedCallHook
import com.nyx.nyxchat.domain.repository.MediatorDidRepository
import com.nyx.nyxchat.openKeyGate
import com.nyx.nyxchat.unpackedOf
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.atLeast
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.mock
import org.mockito.kotlin.spy
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog
import uniffi.navia_core.UnpackedMessage
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executor

/**
 * The inbound journal under process kills and failing handlers, over a real in-memory database
 * that outlives the "process": a kill is the manager's scope ending, and the restart is a new
 * manager over the same database.
 *
 *  - (a) a kill before the journal commit leaves no trace, and the redelivery is processed once;
 *  - (b) a kill after the commit and before the handlers leaves a PENDING row, which the replay at
 *    session start handles once, and whose redelivery is then ACKed with no second effect;
 *  - (c) a kill after the handlers and before the ACK leaves a DONE row, so the redelivery is ACKed
 *    and no handler runs again;
 *  - (d) a handler that throws sends no ACK and counts an attempt each time, and the fifth marks
 *    the row DEAD and ACKs;
 *  - (e) handlers cut off by the session close (a disconnect, or a refusal of the key gate) leave
 *    the row PENDING with no attempt spent and send no ACK, and the replay runs them once;
 *  - (g) a message that meets a damaged page is set aside for the process with no attempt spent, and the others go on;
 *  - (h) a message that meets a full disk spends no attempt and sends no ACK, and the first redelivery with room is handled;
 *  - (f) handlers that never return spend their attempt when the run starts, so the row goes DEAD
 *    after five session starts and is not run a sixth time.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class WebSocketManagerInboxJournalTest {

    private companion object {
        const val TYPE_CHAT = "https://example.org/protocols/basic/1.0/message"
        const val PEER_DID = "did:peer:2.EzPeerDid"
        const val OTHER_DID = "did:peer:2.EzOtherDid"
        const val OWN_DID = "did:peer:2.EzOwnDid"
        const val HANDLER_ID = "recorder"
        const val TAG = "WebSocketManager"
    }

    private val okHttpClient: OkHttpClient = mock()
    private val userPreferences: UserPreferences = mock()
    private val naviaManager: NaviaManager = mock()
    private val mediatorDidRepository: MediatorDidRepository = spy(MediatorDidRepositoryImpl({ mock<AccountDao>() }, naviaManager))
    private val keyGate = com.nyx.nyxchat.openKeyGate()
    private val unpacked = ConcurrentHashMap<String, UnpackedMessage>()
    private val scopes = mutableListOf<CoroutineScope>()

    private lateinit var database: TestAppDatabase
    private lateinit var journal: HookedInboxJournalDao

    @Before
    fun setUp() {
        val direct = Executor { it.run() }
        database = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), TestAppDatabase::class.java)
            .allowMainThreadQueries()
            .setQueryExecutor(direct)
            .setTransactionExecutor(direct)
            .build()
        journal = HookedInboxJournalDao(database.inboxJournalDao())
        ShadowLog.clear()
    }

    @After
    fun tearDown() {
        scopes.forEach { it.cancel() }
        database.close()
    }

    private suspend fun stubInbound() {
        whenever(naviaManager.isWhistleDidIfOpen(any())).thenReturn(false)
        whenever(naviaManager.isMailboxDidIfOpen(any())).thenReturn(false)
        whenever(naviaManager.unpackIfOpen(any())).thenAnswer { invocation ->
            unpacked[invocation.getArgument<String>(0)] ?: throw IllegalStateException("not a DIDComm frame")
        }
        whenever(mediatorDidRepository.getOwnMediatorDid()).thenReturn("did:peer:2.EzServerFacingDid")
        whenever(naviaManager.packDirectIfOpen(any(), any(), any())).thenReturn("packed-ack")
        whenever(naviaManager.getIfOpen(any(), any())).thenReturn("")
    }

    private fun message(id: String, from: String = PEER_DID) = unpackedOf(
        id = id,
        msgType = TYPE_CHAT,
        body = "{}",
        from = from,
        to = listOf(OWN_DID),
    )

    private fun frame(payload: String, message: UnpackedMessage): String {
        unpacked[payload] = message
        return payload
    }

    private fun delivery(deliveryId: String, payload: String) = "{\"delivery_id\":\"$deliveryId\",\"json\":\"$payload\"}"

    /** A manager on a scope of its own, which a test can end to stand for the process dying. */
    private fun TestScope.processScope(): CoroutineScope {
        val scope = CoroutineScope(StandardTestDispatcher(testScheduler) + SupervisorJob())
        scopes += scope
        return scope
    }

    private fun manager(scope: CoroutineScope, gate: KeyGate = keyGate, blocked: BlockedInbound? = null) = WebSocketManager(
        okHttpClient = okHttpClient,
        userPreferences = userPreferences,
        naviaManager = naviaManager,
        mediatorDidRepository = mediatorDidRepository,
        inboxJournalDao = dagger.Lazy { journal },
        ackTracker = AckTracker(),
        controlCorrelator = ControlCorrelator(),
        lockDeadlineCheck = { false },
        engagedCallHook = NoEngagedCallHook(),
        keyGate = gate,
        isInForeground = { true },
        coroutineScope = scope,
        blocked = blocked,
    )

    private fun idOf(json: String): String = JSONObject(json).optString("id")

    private suspend fun ackedIds(): List<String> {
        val acks = argumentCaptor<String>()
        verify(naviaManager, atLeast(0)).packDirectIfOpen(acks.capture(), any(), any())
        return acks.allValues.map { JSONObject(it).getJSONObject("body").getJSONArray("ids").getString(0) }
    }

    private suspend fun row(id: String, sender: String = PEER_DID): InboxJournalEntity? = journal.getByMessage(sender, id)

    private fun pendingRow(digest: String, id: String) = InboxJournalEntity(
        frameDigest = digest,
        senderDid = PEER_DID,
        messageId = id,
        payload = "{\"id\":\"$id\"}",
        state = InboxState.PENDING.name,
        attempts = 0,
        receivedAt = 1_000L,
    )

    // (a) killed before the journal commit

    @Test
    fun `a process killed before the journal commit leaves no trace, and the redelivery is processed once`() = runTest {
        // Given - the process dies as the frame is being journaled: the admission never commits
        stubInbound()
        val payload = frame("p-1", message("m-1"))
        val events = mutableListOf<String>()
        val first = processScope()
        val before = manager(first)
        before.addMessageHandler(HANDLER_ID) { json -> events += idOf(json) }
        journal.beforeAdmit = { throw IllegalStateException("process killed") }
        before.onInboundFrame(delivery("delivery-1", payload))
        advanceUntilIdle()
        first.cancel()

        // Then - nothing ran, nothing was journaled, and nothing was ACKed
        assertEquals(emptyList<String>(), events)
        assertEquals(0, journal.count())
        assertEquals(emptyList<String>(), ackedIds())

        // When - the process restarts and the mediator redelivers the frame
        journal.beforeAdmit = {}
        val after = manager(processScope())
        after.addMessageHandler(HANDLER_ID) { json -> events += idOf(json) }
        after.onInboundFrame(delivery("delivery-2", payload))
        advanceUntilIdle()

        // Then - processed once, journaled DONE, and ACKed
        assertEquals(listOf("m-1"), events)
        assertEquals(InboxState.DONE.name, row("m-1")?.state)
        assertEquals(listOf("delivery-2"), ackedIds())
    }

    // (b) killed after the commit, before the handlers

    @Test
    fun `a process killed after the journal commit is replayed at start once, and its redelivery is ACKed with no second effect`() = runTest {
        // Given - the row is committed and the handlers are still starting when the process dies
        stubInbound()
        val payload = frame("p-1", message("m-1"))
        val events = mutableListOf<String>()
        val first = processScope()
        val before = manager(first)
        before.addMessageHandler(HANDLER_ID) { awaitCancellation() }
        before.onInboundFrame(delivery("delivery-1", payload))
        runCurrent()
        first.cancel()
        advanceUntilIdle()
        assertEquals(InboxState.PENDING.name, row("m-1")?.state)
        assertNotNull(row("m-1")?.payload)

        // When - the next session starts: the handlers register and the journal is replayed
        val after = manager(processScope())
        after.addMessageHandler(HANDLER_ID) { json -> events += idOf(json) }
        after.replayInbox()

        // Then - the frame was handled once from its row, which is DONE, and nothing was ACKed
        assertEquals(listOf("m-1"), events)
        assertEquals(InboxState.DONE.name, row("m-1")?.state)
        assertNull(row("m-1")?.payload)
        assertEquals(emptyList<String>(), ackedIds())

        // When - the mediator, which never got the ACK, redelivers it
        after.onInboundFrame(delivery("delivery-2", payload))
        advanceUntilIdle()

        // Then - ACKed, with no second effect
        assertEquals(listOf("m-1"), events)
        assertEquals(listOf("delivery-2"), ackedIds())
    }

    // (c) killed after the handlers, before the ACK

    @Test
    fun `a process killed after the handlers and before the ACK has the redelivery ACKed with no second effect`() = runTest {
        // Given - the handlers returned and the row went DONE; the process dies before the ACK leaves
        stubInbound()
        val payload = frame("p-1", message("m-1"))
        val events = mutableListOf<String>()
        val first = processScope()
        val before = manager(first)
        before.addMessageHandler(HANDLER_ID) { json -> events += idOf(json) }
        journal.afterMarkDone = { first.cancel() }
        before.onInboundFrame(delivery("delivery-1", payload))
        advanceUntilIdle()
        assertEquals(listOf("m-1"), events)
        assertEquals(InboxState.DONE.name, row("m-1")?.state)
        assertEquals(emptyList<String>(), ackedIds())

        // When - the restarted process gets the redelivery
        journal.afterMarkDone = {}
        val after = manager(processScope())
        after.addMessageHandler(HANDLER_ID) { json -> events += idOf(json) }
        after.replayInbox()
        after.onInboundFrame(delivery("delivery-2", payload))
        advanceUntilIdle()

        // Then - ACKed, and no handler ran again
        assertEquals(listOf("m-1"), events)
        assertEquals(listOf("delivery-2"), ackedIds())
    }

    // (d) a handler that throws

    @Test
    fun `a handler that throws sends no ACK and counts an attempt, and the fifth failure marks the row DEAD and ACKs it`() = endsAfterItsAttempts { IllegalStateException("handler failure") }

    @Test
    fun `a handler that ends in an error is counted like one that throws`() = endsAfterItsAttempts { StackOverflowError() }

    private fun endsAfterItsAttempts(failure: () -> Throwable) = runTest {
        // Given - a handler that always fails
        stubInbound()
        val payload = frame("p-1", message("m-1"))
        val attempts = mutableListOf<String>()
        val manager = manager(processScope())
        manager.addMessageHandler(HANDLER_ID) { json ->
            attempts += idOf(json)
            throw failure()
        }
        val max = AppConstants.WebSocket.INBOX_MAX_HANDLER_ATTEMPTS

        // When / Then - each redelivery before the last fails, counts, and is not ACKed
        for (attempt in 1 until max) {
            manager.onInboundFrame(delivery("delivery-$attempt", payload))
            advanceUntilIdle()
            assertEquals(InboxState.PENDING.name, row("m-1")?.state)
            assertEquals(attempt, row("m-1")?.attempts)
            assertEquals(emptyList<String>(), ackedIds())
        }

        // When - the last attempt fails too
        manager.onInboundFrame(delivery("delivery-$max", payload))
        advanceUntilIdle()

        // Then - the row is DEAD with its payload dropped, and the delivery is ACKed
        assertEquals(InboxState.DEAD.name, row("m-1")?.state)
        assertEquals(max, row("m-1")?.attempts)
        assertNull(row("m-1")?.payload)
        assertEquals(listOf("delivery-$max"), ackedIds())

        // And - no id or DID reached the log
        val lines = ShadowLog.getLogs().map { it.msg }
        assertTrue("an id or a DID reached the log: $lines", lines.none { "m-1" in it || PEER_DID in it })
        assertTrue(ShadowLog.getLogsForTag(TAG).any { it.type == Log.ERROR && "given up" in it.msg })

        // When - the frame comes once more
        manager.onInboundFrame(delivery("delivery-after", payload))
        advanceUntilIdle()

        // Then - ACKed as a duplicate, with no sixth attempt
        assertEquals(max, attempts.size)
        assertEquals(listOf("delivery-$max", "delivery-after"), ackedIds())
    }

    @Test
    fun `a second handler still sees a message the first one failed on`() = runTest {
        // Given
        stubInbound()
        val payload = frame("p-1", message("m-1"))
        val seen = mutableListOf<String>()
        val manager = manager(processScope())
        manager.addMessageHandler("failing") { throw IllegalStateException("handler failure") }
        manager.addMessageHandler("recording") { json -> seen += idOf(json) }

        // When
        manager.onInboundFrame(delivery("delivery-1", payload))
        advanceUntilIdle()

        // Then - the message was not ACKed, and the other handler had it
        assertEquals(listOf("m-1"), seen)
        assertEquals(emptyList<String>(), ackedIds())
    }

    // the replay at session start

    @Test
    fun `the replay runs every PENDING row oldest first, before a new frame, and ACKs nothing`() = runTest {
        // Given - two frames left PENDING by a previous session
        stubInbound()
        journal.insert(pendingRow("d-1", "m-1"))
        journal.insert(pendingRow("d-2", "m-2"))
        val events = mutableListOf<String>()
        val manager = manager(processScope())
        manager.addMessageHandler(HANDLER_ID) { json -> events += idOf(json) }

        // When - the session starts: the replay, then the first frame of the new socket
        manager.replayInbox()
        manager.onInboundFrame(delivery("delivery-3", frame("p-3", message("m-3"))))
        advanceUntilIdle()

        // Then - in order, the old frames first, and only the live delivery was ACKed
        assertEquals(listOf("m-1", "m-2", "m-3"), events)
        assertEquals(emptyList<String>(), journal.pending())
        assertEquals(listOf("delivery-3"), ackedIds())
    }

    @Test
    fun `a row the replay fails on counts an attempt, and the last one marks it DEAD with nothing ACKed`() = runTest {
        // Given
        stubInbound()
        journal.insert(pendingRow("d-1", "m-1"))
        val manager = manager(processScope())
        manager.addMessageHandler(HANDLER_ID) { throw IllegalStateException("handler failure") }

        // When
        repeat(AppConstants.WebSocket.INBOX_MAX_HANDLER_ATTEMPTS - 1) { manager.replayInbox() }

        // Then
        assertEquals(InboxState.PENDING.name, row("m-1")?.state)
        assertEquals(AppConstants.WebSocket.INBOX_MAX_HANDLER_ATTEMPTS - 1, row("m-1")?.attempts)

        // When
        manager.replayInbox()

        // Then
        assertEquals(InboxState.DEAD.name, row("m-1")?.state)
        assertEquals(emptyList<String>(), ackedIds())
    }

    @Test
    fun `the replay with no handler registered leaves the rows PENDING`() = runTest {
        // Given
        journal.insert(pendingRow("d-1", "m-1"))
        val manager = manager(processScope())

        // When
        manager.replayInbox()

        // Then
        assertEquals(InboxState.PENDING.name, row("m-1")?.state)
        assertEquals(0, row("m-1")?.attempts)
    }

    // (e) handlers cut off by the session close

    @Test
    fun `handlers cut off by a disconnect leave the row PENDING with no attempt spent and no ACK, and the replay runs them once`() = runTest {
        // Given - a handler still running when the connection is ended
        stubInbound()
        val payload = frame("p-1", message("m-1"))
        val release = CompletableDeferred<Unit>()
        val cutOff = mutableListOf<String>()
        val before = manager(processScope())
        before.addMessageHandler(HANDLER_ID) { json ->
            release.await()
            cutOff += idOf(json)
        }
        before.onInboundFrame(delivery("delivery-1", payload))
        runCurrent()

        // When - the session ends under it, and the handler goes on to return
        before.disconnect()
        release.complete(Unit)
        advanceUntilIdle()

        // Then - the run said nothing about the frame: PENDING, its attempt given back, no ACK
        assertEquals(listOf("m-1"), cutOff)
        assertEquals(InboxState.PENDING.name, row("m-1")?.state)
        assertEquals(0, row("m-1")?.attempts)
        assertNotNull(row("m-1")?.payload)
        assertEquals(emptyList<String>(), ackedIds())

        // When - the next session starts
        val events = mutableListOf<String>()
        val after = manager(processScope())
        after.addMessageHandler(HANDLER_ID) { json -> events += idOf(json) }
        after.replayInbox()

        // Then - the replay handled it once, and it is DONE
        assertEquals(listOf("m-1"), events)
        assertEquals(InboxState.DONE.name, row("m-1")?.state)
        assertEquals(1, row("m-1")?.attempts)
        assertEquals(emptyList<String>(), ackedIds())
    }

    @Test
    fun `handlers that meet the closed key gate leave the row PENDING with no attempt spent and no ACK, and the replay runs them once`() = runTest {
        // Given - a handler that asks the gate for the Navia seed after the session closed it
        stubInbound()
        val payload = frame("p-1", message("m-1"))
        val closing = openKeyGate()
        val before = manager(processScope(), closing)
        before.addMessageHandler(HANDLER_ID) {
            closing.close()
            runCatching { closing.naviaSeed() }
        }

        // When
        before.onInboundFrame(delivery("delivery-1", payload))
        advanceUntilIdle()

        // Then - the run says nothing about the frame: PENDING, its attempt given back, no ACK
        assertEquals(1, closing.refusalCount(KeyGate.Site.NAVIA_OPEN))
        assertEquals(InboxState.PENDING.name, row("m-1")?.state)
        assertEquals(0, row("m-1")?.attempts)
        assertEquals(emptyList<String>(), ackedIds())

        // When - the next session opens the gate again and replays
        val events = mutableListOf<String>()
        val after = manager(processScope(), openKeyGate())
        after.addMessageHandler(HANDLER_ID) { json -> events += idOf(json) }
        after.replayInbox()

        // Then
        assertEquals(listOf("m-1"), events)
        assertEquals(InboxState.DONE.name, row("m-1")?.state)
    }

    @Test
    fun `a session close during the replay five times over does not walk a healthy message to DEAD`() = runTest {
        // Given - a PENDING row, and a session that closes its key gate under the handlers on every start
        stubInbound()
        journal.insert(pendingRow("d-1", "m-1"))

        // When
        repeat(AppConstants.WebSocket.INBOX_MAX_HANDLER_ATTEMPTS) {
            val closing = openKeyGate()
            val session = manager(processScope(), closing)
            session.addMessageHandler(HANDLER_ID) {
                closing.close()
                runCatching { closing.naviaSeed() }
            }
            session.replayInbox()
        }

        // Then - still PENDING, no attempt spent
        assertEquals(InboxState.PENDING.name, row("m-1")?.state)
        assertEquals(0, row("m-1")?.attempts)
    }

    // (g) a damaged database

    @Test
    fun `a message that meets a damaged page is set aside for the process with its attempt, and the others go on`() = runTest {
        stubInbound()
        // What meets the page: a handler, or the check for a blocked sender ahead of the handlers
        for ((id, atTheBlockCheck) in listOf("m-1" to false, "m-2" to true)) {
            var damaged = true
            var meetings = 0
            val events = mutableListOf<String>()
            fun readPage() {
                if (!damaged) return
                meetings++
                throw ChatsDamagedException(IllegalStateException())
            }
            val conversations: ConversationDao = mock {
                onBlocking { findDirectConversationCandidates(any()) } doAnswer {
                    if (atTheBlockCheck && it.getArgument<String>(0) == PEER_DID) readPage()
                    emptyList()
                }
            }

            fun session() = manager(processScope(), blocked = BlockedInbound { conversations }).also {
                it.addMessageHandler(HANDLER_ID) { json ->
                    if (!atTheBlockCheck && idOf(json) == id) readPage()
                    events += idOf(json)
                }
            }
            val manager = session()
            val payload = frame("p-$id", message(id))

            // When - it comes in, more PINs than it has attempts replay the journal, and it is redelivered
            manager.onInboundFrame(delivery("damaged-$id", payload))
            advanceUntilIdle()
            repeat(AppConstants.WebSocket.INBOX_MAX_HANDLER_ATTEMPTS + 1) { manager.replayInbox() }
            manager.onInboundFrame(delivery("again-$id", payload))
            manager.onInboundFrame(delivery("later-$id", frame("p-later-$id", message("later-$id", from = OTHER_DID))))
            advanceUntilIdle()

            // Then - the page was met once, nothing is ACKed or spent for it, and the later message is handled
            assertEquals(1, meetings)
            assertEquals(InboxState.PENDING.name, row(id)?.state)
            assertEquals(0, row(id)?.attempts)
            assertEquals(listOf("later-$id"), events)
            assertEquals(listOf("later-$id"), ackedIds().filter { id in it })

            // And after the next start of the process it has all its attempts
            damaged = false
            val next = session()
            next.replayInbox()
            next.onInboundFrame(delivery("redelivered-$id", payload))
            advanceUntilIdle()
            assertEquals(listOf("later-$id", id), events)
            assertEquals(1, row(id)?.attempts)
            assertEquals(listOf("later-$id", "redelivered-$id"), ackedIds().filter { id in it })
        }
    }

    @Test
    fun `a message whose connection went because another query met a damaged page is handled in the same run`() = runTest {
        stubInbound()
        val manager = manager(processScope())
        val events = mutableListOf<String>()
        manager.addMessageHandler(HANDLER_ID) { json ->
            events += idOf(json)
            if (events.size == 1) throw ChatsDamagedException(IllegalStateException(), elsewhere = true)
        }

        manager.onInboundFrame(delivery("delivery-1", frame("p-1", message("m-1"))))
        advanceUntilIdle()

        assertEquals(listOf("m-1", "m-1"), events)
        assertEquals(1, row("m-1")?.attempts)
        assertEquals(listOf("delivery-1"), ackedIds())
    }

    @Test
    fun `an attempt the refusing database did not take back is given back ahead of the next message`() = runTest {
        stubInbound()
        val manager = manager(processScope())
        manager.addMessageHandler(HANDLER_ID) { json ->
            if (idOf(json) == "m-1") throw ChatsDamagedException(IllegalStateException()).also { journal.refusal = it }
        }
        manager.onInboundFrame(delivery("delivery-1", frame("p-1", message("m-1"))))
        advanceUntilIdle()
        journal.refusal = null
        assertEquals(1, row("m-1")?.attempts)

        manager.onInboundFrame(delivery("delivery-2", frame("p-2", message("m-2"))))
        advanceUntilIdle()

        assertEquals(0, row("m-1")?.attempts)
        assertEquals(listOf("delivery-2"), ackedIds())
    }

    // (h) a full disk, a database another connection holds

    @Test
    fun `a message that meets a full disk keeps its attempts and is not ACKed until there is room, then it is handled once`() = runTest {
        stubInbound()
        // What the full disk refuses: the handler alone, or the journal after it too
        for ((id, underTheJournal) in listOf("m-1" to false, "m-2" to true)) {
            var full = true
            val events = mutableListOf<String>()
            val payload = frame("p-$id", message(id))
            val manager = manager(processScope())
            manager.addMessageHandler(HANDLER_ID) { json ->
                if (full) {
                    val failure = SQLiteFullException("database or disk is full (code 13 SQLITE_FULL)")
                    if (underTheJournal) journal.refusal = failure
                    throw failure
                }
                events += idOf(json)
            }

            repeat(AppConstants.WebSocket.INBOX_MAX_HANDLER_ATTEMPTS + 1) {
                manager.onInboundFrame(delivery("full-$id-$it", payload))
                advanceUntilIdle()
                manager.replayInbox()
            }
            journal.refusal = null
            assertEquals(InboxState.PENDING.name, row(id)?.state)
            assertEquals(if (underTheJournal) 1 else 0, row(id)?.attempts)
            assertEquals(emptyList<String>(), ackedIds().filter { id in it })

            full = false
            manager.onInboundFrame(delivery("room-$id", payload))
            advanceUntilIdle()
            assertEquals(listOf(id), events)
            assertEquals(1, row(id)?.attempts)
            assertEquals(listOf("room-$id"), ackedIds().filter { id in it })
        }
    }

    @Test
    fun `a message that meets a locked database is never set aside and ACKed, and is handled once it is free`() = runTest {
        stubInbound()
        var locked = true
        val events = mutableListOf<String>()
        val payload = frame("p-1", message("m-1"))
        val manager = manager(processScope())
        manager.addMessageHandler(HANDLER_ID) { json ->
            if (locked) throw SQLiteDatabaseLockedException("database is locked (code 5 SQLITE_BUSY)")
            events += idOf(json)
        }

        repeat(AppConstants.WebSocket.INBOX_MAX_HANDLER_ATTEMPTS + 1) {
            manager.onInboundFrame(delivery("locked-$it", payload))
            advanceUntilIdle()
            manager.replayInbox()
        }
        assertEquals(InboxState.PENDING.name, row("m-1")?.state)
        assertEquals(emptyList<String>(), ackedIds())

        locked = false
        manager.onInboundFrame(delivery("free", payload))
        advanceUntilIdle()
        assertEquals(listOf("m-1"), events)
        assertEquals(listOf("free"), ackedIds())
    }

    // how far the queue has come in

    @Test
    fun `everything before a message has come once it is handled, not once it arrives, and only while the connection lasts`() = runTest {
        stubInbound()
        val manager = manager(processScope())
        val release = CompletableDeferred<Unit>()
        manager.addMessageHandler(HANDLER_ID) { release.await() }
        manager.markAuthenticatedForTest()
        val receivedAt = System.currentTimeMillis()

        manager.onInboundFrame("{\"delivery_id\":\"delivery-1\",\"json\":\"${frame("p-1", message("m-1"))}\",\"received_at\":$receivedAt}")
        advanceUntilIdle()
        assertFalse(manager.hasReceivedAllBefore(receivedAt - 1))

        release.complete(Unit)
        advanceUntilIdle()
        assertTrue(manager.hasReceivedAllBefore(receivedAt - 1))
        assertFalse(manager.hasReceivedAllBefore(receivedAt))

        manager.disconnect()
        assertFalse(manager.hasReceivedAllBefore(receivedAt - 1))
    }

    @Test
    fun `a message left for redelivery holds back what came before the one handled after it`() = runTest {
        stubInbound()
        val manager = manager(processScope())
        var full = true
        manager.addMessageHandler(HANDLER_ID) { json ->
            if (full && idOf(json) == "m-1") throw SQLiteFullException("database or disk is full (code 13 SQLITE_FULL)")
        }
        manager.markAuthenticatedForTest()
        val receivedAt = System.currentTimeMillis() - 1_000
        fun received(delivery: String, payload: String, at: Long) = "{\"delivery_id\":\"$delivery\",\"json\":\"$payload\",\"received_at\":$at}"
        val first = frame("p-1", message("m-1"))

        manager.onInboundFrame(received("delivery-1", first, receivedAt))
        manager.onInboundFrame(received("delivery-2", frame("p-2", message("m-2")), receivedAt + 500))
        advanceUntilIdle()
        assertEquals(listOf("delivery-2"), ackedIds())
        assertFalse(manager.hasReceivedAllBefore(receivedAt))

        full = false
        manager.onInboundFrame(received("delivery-3", first, receivedAt))
        advanceUntilIdle()
        assertTrue(manager.hasReceivedAllBefore(receivedAt))
    }

    // (f) handlers that never return

    @Test
    fun `a row whose handlers never return goes DEAD after five session starts and is not run a sixth time`() = runTest {
        // Given - a PENDING row, and handlers that hang, with the process dying under each replay
        stubInbound()
        journal.insert(pendingRow("d-1", "m-1"))
        val max = AppConstants.WebSocket.INBOX_MAX_HANDLER_ATTEMPTS
        var runs = 0

        // When / Then - every start claims its attempt before the handlers act, so a run that never
        // settles has spent it
        for (start in 1..max) {
            val session = manager(processScope())
            session.addMessageHandler(HANDLER_ID) {
                runs++
                awaitCancellation()
            }
            val replay = launch { session.replayInbox() }
            runCurrent()
            replay.cancel()
            replay.join()
            assertEquals(start, runs)
            assertEquals(InboxState.PENDING.name, row("m-1")?.state)
            assertEquals(start, row("m-1")?.attempts)
        }

        // When - the sixth session starts
        val sixth = manager(processScope())
        sixth.addMessageHandler(HANDLER_ID) { runs++ }
        sixth.replayInbox()

        // Then - the row is DEAD and its handlers did not run again
        assertEquals(max, runs)
        assertEquals(InboxState.DEAD.name, row("m-1")?.state)
        assertNull(row("m-1")?.payload)
        assertEquals(emptyList<String>(), journal.pending())
        assertEquals(emptyList<String>(), ackedIds())
    }

    @Test
    fun `a frame whose handlers hang is DEAD and ACKed as a duplicate once its attempts are spent`() = runTest {
        // Given - a delivery whose handlers never return, and a process that dies under them
        stubInbound()
        val payload = frame("p-1", message("m-1"))
        val max = AppConstants.WebSocket.INBOX_MAX_HANDLER_ATTEMPTS
        for (start in 1..max) {
            val scope = processScope()
            val session = manager(scope)
            session.addMessageHandler(HANDLER_ID) { awaitCancellation() }
            session.onInboundFrame(delivery("delivery-$start", payload))
            runCurrent()
            scope.cancel()
            advanceUntilIdle()
            assertEquals(start, row("m-1")?.attempts)
        }
        assertEquals(emptyList<String>(), ackedIds())

        // When - the mediator redelivers it once more
        val events = mutableListOf<String>()
        val last = manager(processScope())
        last.addMessageHandler(HANDLER_ID) { json -> events += idOf(json) }
        last.onInboundFrame(delivery("delivery-last", payload))
        advanceUntilIdle()

        // Then - given up on without running, and ACKed so it stops holding a delivery slot
        assertEquals(emptyList<String>(), events)
        assertEquals(InboxState.DEAD.name, row("m-1")?.state)
        assertEquals(listOf("delivery-last"), ackedIds())
    }

    // the sender is part of the key

    @Test
    fun `a message id another sender used is not a duplicate, and the same sender repacking it is`() = runTest {
        // Given - the peer's m-1 handled, then another sender's frame with the same id
        stubInbound()
        val events = mutableListOf<String>()
        val manager = manager(processScope())
        manager.addMessageHandler(HANDLER_ID) { json -> events += "${idOf(json)}" }
        manager.onInboundFrame(delivery("delivery-1", frame("p-1", message("m-1"))))
        manager.onInboundFrame(delivery("delivery-2", frame("p-2", message("m-1", from = OTHER_DID))))
        advanceUntilIdle()

        // Then - both were handled: the id alone is not the key
        assertEquals(listOf("m-1", "m-1"), events)
        assertEquals(2, journal.count())
        assertNotNull(row("m-1", PEER_DID))
        assertNotNull(row("m-1", OTHER_DID))

        // When - the peer packs m-1 again, so the frame differs
        manager.onInboundFrame(delivery("delivery-3", frame("p-3", message("m-1"))))
        advanceUntilIdle()

        // Then - the same (sender, id) is a duplicate: ACKed, not handled again
        assertEquals(2, events.size)
        assertEquals(listOf("delivery-1", "delivery-2", "delivery-3"), ackedIds())
    }

    // the frame is journaled whole, before the handlers

    @Test
    fun `the journal row holds the handler document while a handler runs, and loses it when the handler returns`() = runTest {
        // Given - a handler that is held, so the row can be read mid-run
        stubInbound()
        val gate = CompletableDeferred<Unit>()
        val manager = manager(processScope())
        manager.addMessageHandler(HANDLER_ID) { gate.await() }

        // When
        manager.onInboundFrame(delivery("delivery-1", frame("p-1", message("m-1"))))
        runCurrent()

        // Then - PENDING with its payload: the frame is on disk before any handler acts on it
        assertEquals(InboxState.PENDING.name, row("m-1")?.state)
        assertEquals("m-1", idOf(row("m-1")?.payload.orEmpty()))
        assertEquals(emptyList<String>(), ackedIds())

        // When - the handler returns
        gate.complete(Unit)
        advanceUntilIdle()

        // Then
        assertEquals(InboxState.DONE.name, row("m-1")?.state)
        assertNull(row("m-1")?.payload)
        assertEquals(listOf("delivery-1"), ackedIds())
    }
}
