package com.nyx.nyxchat.data.websocket

import android.util.Log
import androidx.room.Room
import com.nyx.nyxchat.BuildConfig
import com.nyx.nyxchat.constants.AppConstants
import com.nyx.nyxchat.data.directory.MediatorOriginConfig
import com.nyx.nyxchat.data.local.database.TestAppDatabase
import com.nyx.nyxchat.data.local.database.dao.AccountDao
import com.nyx.nyxchat.data.local.database.entity.InboxState
import com.nyx.nyxchat.data.local.preferences.UserPreferences
import com.nyx.nyxchat.data.navia.NaviaClosedException
import com.nyx.nyxchat.data.navia.NaviaManager
import com.nyx.nyxchat.data.repository.MediatorDidRepositoryImpl
import com.nyx.nyxchat.data.storage.AndroidAppDirs
import com.nyx.nyxchat.data.websocket.control.ControlCorrelator
import com.nyx.nyxchat.domain.auth.KeyGate
import com.nyx.nyxchat.domain.auth.NoEngagedCallHook
import com.nyx.nyxchat.domain.repository.MediatorDidRepository
import com.nyx.nyxchat.domain.websocket.model.ControlResult
import com.nyx.nyxchat.domain.websocket.model.NackCode
import com.nyx.nyxchat.domain.whistle.MailboxReach
import com.nyx.nyxchat.unpackedOf
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import okhttp3.OkHttpClient
import org.json.JSONException
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito
import org.mockito.invocation.InvocationOnMock
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.atLeast
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.doSuspendableAnswer
import org.mockito.kotlin.doThrow
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.spy
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.mockito.stubbing.Answer
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog
import uniffi.navia_core.DidComInterface
import uniffi.navia_core.DidCommException
import uniffi.navia_core.InternalException
import uniffi.navia_core.UnpackedMessage
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import kotlin.coroutines.Continuation
import kotlin.random.Random

/**
 * Tests for [WebSocketManager]'s inbound pipeline: frames are applied in socket order, the next
 * message waits for every handler of the current one, direct ACK frames from the configured
 * mediator DID whose sender Navia proved still resolve while a handler is busy, an ACK-typed
 * queued delivery or an ACK from any other DID resolves nothing, and
 * de-duplication happens in the dispatch stage, so a message counts as processed only once its
 * handlers are about to run and only when its sender is proven.
 *
 * The live bug this guards: the gateway sends a whistle `accept` and then the `delivered` receipt
 * for the open text back to back. With one coroutine per frame the receipt was looked up before
 * the accept had rebound the organisation participant, matched no conversation and was dropped
 * for good, leaving the open text on a single tick.
 *
 * The control lane is covered too: a bare JSON object with neither `delivery_id` nor `json` at the
 * top level, the shape of the mediator's direct frames, is decoded on its own stage, so the
 * mediator's ACK, NACK or content reply resolves its waiter while the main lane is still unpacking
 * a delivery, and no direct frame of the mediator's is ever ACKed, recorded or handed to a handler.
 *
 * Frames are fed through [WebSocketManager.onInboundFrame], the entry point OkHttp's listener
 * calls, so no socket (and no `BASE_URL_WEBSOCKET`) is involved. Most frames are bare strings
 * mapped to an unpack result, which stay on the main lane. Robolectric supplies the real
 * `org.json`.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class WebSocketManagerInboundPipelineTest {

    private companion object {
        const val TYPE_CHAT = "https://example.org/protocols/basic/1.0/message"
        const val TYPE_ACK = "https://didcomm.org/navia/1.0/ack"
        const val TYPE_DELIVERED = "https://didcomm.org/navia/1.0/delivered"
        const val TYPE_WHISTLE_ACCEPT = "https://didcomm.org/navia-whistle/2.0/accept"
        const val TYPE_GROUP_MEMBERS = "https://didcomm.org/navia/1.0/group-members"
        const val TYPE_NACK = "https://didcomm.org/navia/1.0/nack"

        /** A content reply's type, as attachments' upload grant is. */
        const val TYPE_GRANT = "https://didcomm.org/navia/1.0/blob-upload-grant"

        /** A reply body's secret: a grant carries URLs and tokens. */
        const val GRANT_TOKEN = "grant-token-secret"
        const val PEER_DID = "did:peer:2.EzPeerDid"

        /** A DID of the sender's own, minted to authcrypt a frame to one of ours. */
        const val THROWAWAY_DID = "did:peer:2.EzThrowawaySenderDid"
        const val OWN_DID = "did:peer:2.EzOwnDid"

        /** A whistle account of ours, whose link offers deliveries. */
        const val WHISTLE_DID = "did:peer:2.EzWhistleOwnDid"
        const val HANDLER_ID = "recorder"

        /** The tag WebSocketManager logs under. */
        const val TAG = "WebSocketManager"

        /** The warning for a message whose handlers met the closed key gate. */
        const val KEY_GATE_WARNING = "Inbound message handlers met the closed key gate - message left incomplete"

        /** A Navia store category a handler reads. */
        const val CATEGORY = "whistles"

        /** What a constructed `DidComInterface` mock returns for a read. */
        const val STORED_VALUE = "stored-record"

        /** The tag WebSocketManager logs the inbound flow under. */
        const val FLOW_TAG = "INVITE_FLOW_RECEIVER"
        const val ACK_QUEUED = "ACK ignored: arrived as a queued delivery"
        const val ACK_NOT_MEDIATOR = "ACK ignored: sender is not the mediator"
    }

    /** The WARN lines WebSocketManager wrote under [FLOW_TAG]. */
    private fun flowWarnings() = ShadowLog.getLogsForTag(FLOW_TAG).filter { it.type == Log.WARN }

    /** Every line under [FLOW_TAG], for the checks that no DID reaches the log. */
    private fun flowLines() = ShadowLog.getLogsForTag(FLOW_TAG).map { it.msg }

    private val okHttpClient: OkHttpClient = mock()
    private val userPreferences: UserPreferences = mock()
    private val naviaManager: NaviaManager = mock()
    private val mediatorDidRepository: MediatorDidRepository = spy(MediatorDidRepositoryImpl({ mock<AccountDao>() }, naviaManager))

    /**
     * The inbound journal, in a real in-memory database. Room runs on a direct executor, so every
     * query finishes before the coroutine that issued it suspends and the test dispatcher still
     * owns the order.
     */
    private lateinit var database: TestAppDatabase

    /** The journal the manager under test writes, over [database], with a hook at each point a process kill can land. */
    private lateinit var journal: HookedInboxJournalDao

    @Before
    fun openDatabase() {
        val direct = Executor { it.run() }
        database = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), TestAppDatabase::class.java)
            .allowMainThreadQueries()
            .setQueryExecutor(direct)
            .setTransactionExecutor(direct)
            .build()
        journal = HookedInboxJournalDao(database.inboxJournalDao())
    }

    /** How many frames the journal holds, in any state. */
    private fun journalCount(): Int = runBlocking { database.inboxJournalDao().count() }

    /** The message ids the journal holds, in the order its rows were written. */
    private fun journaledIds(): List<String> = database.openHelper.readableDatabase
        .query("SELECT message_id FROM inbox_journal ORDER BY rowid")
        .use { cursor -> generateSequence { if (cursor.moveToNext()) cursor.getString(0) else null }.toList() }

    /** The state of the journal row of message [id], or null when it has none. */
    private fun journalState(id: String): String? = database.openHelper.readableDatabase
        .query("SELECT state FROM inbox_journal WHERE message_id = ?", arrayOf<Any?>(id))
        .use { cursor -> if (cursor.moveToFirst()) cursor.getString(0) else null }

    /** The attempts the journal row of message [id] holds: the runs of the handlers it has had, less the ones the session close cut off. */
    private fun journalAttempts(id: String): Int = database.openHelper.readableDatabase
        .query("SELECT attempts FROM inbox_journal WHERE message_id = ?", arrayOf<Any?>(id))
        .use { cursor -> if (cursor.moveToFirst()) cursor.getInt(0) else -1 }

    /** The session's key gate, open as after a PIN; the tests of the session close close it. */
    private val keyGate = com.nyx.nyxchat.openKeyGate()

    /** Whether the process is at least STARTED. */
    private var inForeground = true

    /** Unpack results by payload; a payload with no entry fails to unpack. */
    private val unpacked = ConcurrentHashMap<String, UnpackedMessage>()

    /**
     * Unpack failures by payload, thrown in place of the default non-DIDComm failure. Thrown from
     * the answer because Mockito's `thenThrow` rejects a Java-checked exception on a method that
     * declares none.
     */
    private val unpackFailures = ConcurrentHashMap<String, Exception>()

    private val scopes = mutableListOf<CoroutineScope>()

    @After
    fun tearDown() {
        scopes.forEach { it.cancel() }
        database.close()
    }

    private suspend fun stubInbound() {
        whenever(naviaManager.isWhistleDidIfOpen(any())).thenReturn(false)
        whenever(naviaManager.isMailboxDidIfOpen(any())).thenReturn(false)
        whenever(naviaManager.unpackIfOpen(any())).thenAnswer { invocation ->
            val payload = invocation.getArgument<String>(0)
            unpacked[payload] ?: throw (unpackFailures[payload] ?: IllegalStateException("not a DIDComm frame"))
        }
        whenever(mediatorDidRepository.getOwnMediatorDid()).thenReturn("did:peer:2.EzServerFacingDid")
        whenever(naviaManager.packDirectIfOpen(any(), any(), any())).thenReturn("packed-ack")
        // The store probe settleUnpackFailure runs on every failure but an UnpackingException: a
        // healthy store answers ""
        whenever(naviaManager.getIfOpen(any(), any())).thenReturn("")
    }

    /**
     * An unpacked message, from [PEER_DID] unless [from] names another sender. Navia 2.0.0's unpack
     * returns a message only when it proved its sender, so every message here is proven; a frame
     * Navia refuses is [unprovenFrame] or one of the [unpackFailures].
     */
    private fun message(
        id: String,
        type: String = TYPE_CHAT,
        body: String = "{}",
        from: String = PEER_DID,
    ) = unpackedOf(id = id, msgType = type, body = body, from = from, to = listOf(OWN_DID))

    /** Registers [payload] as a frame whose sender Navia cannot prove, and returns it as the frame. */
    private fun unprovenFrame(payload: String): String {
        unpackFailures[payload] = DidCommException.SenderNotProven("Sender not proven")
        return payload
    }

    /** Registers [message] as the unpack result of [payload] and returns [payload] as the frame. */
    private fun frame(payload: String, message: UnpackedMessage): String {
        unpacked[payload] = message
        return payload
    }

    /** The steps the tests that need their order record: each deadline check, and each unpack a stub records. */
    private val steps: MutableList<String> = Collections.synchronizedList(mutableListOf<String>())

    @Volatile private var deadlinePassed = false

    private fun manager(
        scope: CoroutineScope,
        ackTracker: AckTracker = AckTracker(),
        controlCorrelator: ControlCorrelator = ControlCorrelator(),
        callSink: CallFrameSink? = null,
    ): WebSocketManager {
        scopes += scope
        return WebSocketManager(
            okHttpClient = okHttpClient,
            userPreferences = userPreferences,
            naviaManager = naviaManager,
            mediatorDidRepository = mediatorDidRepository,
            inboxJournalDao = dagger.Lazy { journal },
            ackTracker = ackTracker,
            controlCorrelator = controlCorrelator,
            lockDeadlineCheck = {
                steps += "deadline check"
                deadlinePassed
            },
            engagedCallHook = NoEngagedCallHook(),
            keyGate = keyGate,
            isInForeground = { inForeground },
            coroutineScope = scope,
            callFrames = callSink?.let { sink -> dagger.Lazy { sink } },
        )
    }

    private fun TestScope.testManager(
        ackTracker: AckTracker = AckTracker(),
        controlCorrelator: ControlCorrelator = ControlCorrelator(),
        callSink: CallFrameSink? = null,
    ) = manager(CoroutineScope(StandardTestDispatcher(testScheduler) + SupervisorJob()), ackTracker, controlCorrelator, callSink)

    private fun idOf(json: String): String = try {
        JSONObject(json).optString("id")
    } catch (e: JSONException) {
        "raw:$json"
    }

    /** The single id an outbound ACK names, as handed to [NaviaManager.packDirectIfOpen]. */
    private fun ackIdOf(ackMessage: String): String = JSONObject(ackMessage).getJSONObject("body").getJSONArray("ids").getString(0)

    /**
     * A direct frame, the shape the mediator writes its own frames in: a bare JWE object with
     * neither `delivery_id` nor `json` at the top level, which the lane classifier sends to the
     * control stage. Registered as the unpack result of [message] and returned as the frame.
     */
    private fun directFrame(tag: String, message: UnpackedMessage): String = frame("{\"protected\":\"eyJ\",\"ciphertext\":\"$tag\"}", message)

    /** A direct frame, shaped as the mediator writes its own, that Navia refuses as [DidCommException.SenderNotProven]. */
    private fun unprovenDirectFrame(tag: String): String = unprovenFrame("{\"protected\":\"eyJ\",\"ciphertext\":\"$tag\"}")

    /** A frame of the mediator's own: authcrypted from the configured mediator DID, its sender proven. */
    private fun mediatorMessage(id: String, type: String, body: String) = message(id, type, body, from = BuildConfig.FIXED_MEDIATOR_DID)

    /** A mediator delivery frame carrying [deliveryId] around [payload]. */
    private fun delivery(deliveryId: String, payload: String) = "{\"delivery_id\":\"$deliveryId\",\"json\":\"$payload\"}"

    /**
     * A mediator delivery of a stored JSON object, [deliveryId] inserted after it as the mediator
     * does. The payload that reaches the unpack is [jsonPayload] exactly, since it is compact.
     */
    private fun objectDelivery(deliveryId: String, jsonPayload: String) = "{\"json\":$jsonPayload,\"delivery_id\":\"$deliveryId\"}"

    /** Every id named by the ACKs handed to [NaviaManager.packDirectIfOpen], in the order they were packed. */
    private suspend fun ackedIds(): List<String> {
        val ackMessages = argumentCaptor<String>()
        verify(naviaManager, atLeast(0)).packDirectIfOpen(ackMessages.capture(), any(), any())
        return ackMessages.allValues.map(::ackIdOf)
    }

    // ordering

    @Test
    fun `handlers see messages in socket order when the first handler suspends`() = runTest {
        // Given - the accept's handler takes a while, as the whistle rebind does in production
        stubInbound()
        val accept = frame("accept-frame", message("accept-1", TYPE_WHISTLE_ACCEPT))
        val delivered = frame("delivered-frame", message("delivered-1", TYPE_DELIVERED, "{\"ids\":[\"open-1\"]}"))
        val manager = testManager()
        val events = mutableListOf<String>()
        manager.addMessageHandler(HANDLER_ID) { json ->
            val id = idOf(json)
            if (id == "accept-1") {
                events += "accept:start"
                delay(500)
                events += "accept:end"
            } else {
                events += id
            }
        }

        // When - both arrive back to back
        manager.onInboundFrame(accept)
        manager.onInboundFrame(delivered)
        advanceUntilIdle()

        // Then
        assertEquals(listOf("accept:start", "accept:end", "delivered-1"), events)
    }

    @Test
    fun `the next message waits until every handler has returned`() = runTest {
        // Given
        stubInbound()
        val gate = CompletableDeferred<Unit>()
        val first = frame("f-1", message("m-1"))
        val second = frame("f-2", message("m-2"))
        val manager = testManager()
        val events = mutableListOf<String>()
        manager.addMessageHandler(HANDLER_ID) { json ->
            val id = idOf(json)
            if (id == "m-1") gate.await()
            events += id
        }

        // When - the first handler is held
        manager.onInboundFrame(first)
        manager.onInboundFrame(second)
        runCurrent()

        // Then - the second message has not been handed out
        assertEquals(emptyList<String>(), events)

        // When - the first handler returns
        gate.complete(Unit)
        runCurrent()

        // Then
        assertEquals(listOf("m-1", "m-2"), events)
    }

    @Test
    fun `ordering holds under a real multi-threaded dispatcher`() {
        // Given - a manager on a real thread pool, and handlers that yield and sleep at random
        val total = 500
        runBlocking { stubInbound() }
        val frames = (0 until total).map { index -> frame("f$index", message("m$index")) }
        val manager = manager(CoroutineScope(Dispatchers.Default + SupervisorJob()))

        val recorded = Collections.synchronizedList(mutableListOf<Int>())
        val inFlight = AtomicInteger(0)
        val maxInFlight = AtomicInteger(0)
        val allSeen = CompletableDeferred<Unit>()
        manager.addMessageHandler(HANDLER_ID) { json ->
            maxInFlight.accumulateAndGet(inFlight.incrementAndGet()) { a, b -> maxOf(a, b) }
            val index = idOf(json).removePrefix("m").toInt()
            yield()
            if (index % 2 == 0) delay(Random.nextLong(0, 3))
            recorded += index
            inFlight.decrementAndGet()
            if (recorded.size == total) allSeen.complete(Unit)
        }

        // When - every frame is produced from one thread, as OkHttp's reader thread does
        thread { frames.forEach(manager::onInboundFrame) }.join()
        runBlocking { withTimeout(10_000) { allSeen.await() } }

        // Then
        assertEquals((0 until total).toList(), recorded.toList())
        assertEquals(1, maxInFlight.get())
    }

    // ACK handling

    @Test
    fun `an ACK frame resolves its waiter while a handler is still running`() = runTest {
        // Given - a handler parked on the first message
        stubInbound()
        val ackTracker = AckTracker()
        val gate = CompletableDeferred<Unit>()
        val first = frame("f-1", message("m-first"))
        val ack = frame(
            "f-ack",
            message("ack-1", TYPE_ACK, "{\"ids\":[\"m-1\"]}", from = BuildConfig.FIXED_MEDIATOR_DID),
        )
        val manager = testManager(ackTracker)
        manager.addMessageHandler(HANDLER_ID) { json ->
            if (idOf(json) == "m-first") gate.await()
        }
        manager.onInboundFrame(first)
        runCurrent()

        // When - the mediator's ACK for one of our sends arrives behind it
        val waiter = ackTracker.register("m-1")
        manager.onInboundFrame(ack)
        runCurrent()

        // Then - the decode stage resolved it; the stages cannot deadlock on each other
        assertTrue("ACK waiter should resolve while the handler is held", waiter.isCompleted)
        assertFalse(gate.isCompleted)

        gate.complete(Unit)
        advanceUntilIdle()
    }

    @Test
    fun `the mediator ACK leaves only after every handler returned`() = runTest {
        // Given - a delivery with a mediator delivery id and a held handler
        stubInbound()
        unpacked["payload-1"] = message("m-1")
        val deliveryFrame = "{\"delivery_id\":\"delivery-1\",\"json\":\"payload-1\"}"
        val gate = CompletableDeferred<Unit>()
        val manager = testManager()
        manager.addMessageHandler(HANDLER_ID) { gate.await() }

        // When
        manager.onInboundFrame(deliveryFrame)
        runCurrent()

        // Then - nothing is ACKed while the handler runs
        verify(naviaManager, never()).packDirectIfOpen(any(), any(), any())

        // When - the handler returns
        gate.complete(Unit)
        advanceUntilIdle()

        // Then - exactly one ACK, naming the delivery id
        val ackMessage = argumentCaptor<String>()
        verify(naviaManager, times(1)).packDirectIfOpen(ackMessage.capture(), any(), any())
        val ids = JSONObject(ackMessage.firstValue).getJSONObject("body").getJSONArray("ids")
        assertEquals(1, ids.length())
        assertEquals("delivery-1", ids.getString(0))
    }

    @Test
    fun `the mediator's received_at reaches the handler document`() = runTest {
        // Given - a delivery frame that carries the mediator's time, within the last minute
        stubInbound()
        val receivedAt = System.currentTimeMillis() - 30_000L
        val payload = frame("rt-1", message("m-rt"))
        val wrapped = "{\"delivery_id\":\"delivery-rt\",\"received_at\":$receivedAt,\"json\":\"$payload\"}"
        val manager = testManager()
        // The mediator's clock matches this device's, as its upgrade reply's Date told us
        manager.mediatorClockOffset.seed(System.currentTimeMillis(), System.currentTimeMillis())
        val documents = mutableListOf<JSONObject>()
        manager.addMessageHandler(HANDLER_ID) { json -> documents += JSONObject(json) }

        // When
        manager.onInboundFrame(wrapped)
        advanceUntilIdle()

        // Then
        assertEquals(receivedAt, documents.single().getLong("received_at"))
    }

    @Test
    fun `a duplicate is re-ACKed without reaching the handlers`() = runTest {
        // Given - the journal already holds this frame, DONE
        stubInbound()
        val duplicate = frame("f-1", message("m-1"))
        val manager = testManager()
        val events = mutableListOf<String>()
        manager.addMessageHandler(HANDLER_ID) { json -> events += idOf(json) }
        manager.onInboundFrame(delivery("delivery-1", duplicate))
        advanceUntilIdle()
        assertEquals(listOf("m-1"), events)

        // When - the mediator delivers the same frame again
        manager.onInboundFrame(delivery("delivery-2", duplicate))
        advanceUntilIdle()

        // Then - the handlers did not run again, and both deliveries were ACKed
        assertEquals(listOf("m-1"), events)
        assertEquals(listOf("delivery-1", "delivery-2"), ackedIds())
    }

    // ACK sender gate

    @Test
    fun `an ACK whose sender Navia cannot prove leaves its waiter pending and is not ACKed back`() = runTest {
        // Given - a pending send, and an anoncrypt ACK frame naming its id
        stubInbound()
        val ackTracker = AckTracker()
        val manager = testManager(ackTracker)
        val waiter = ackTracker.register("m-1")
        val pendingBefore = ackTracker.pendingCount
        val events = mutableListOf<String>()
        manager.addMessageHandler(HANDLER_ID) { json -> events += idOf(json) }

        // When - the frame carries no delivery id, so there is nothing the mediator could match
        manager.onInboundFrame(unprovenDirectFrame("f-ack"))
        advanceUntilIdle()

        // Then - the waiter is untouched, no handler saw the frame, and nothing is ACKed back
        assertFalse(waiter.isCompleted)
        assertEquals(pendingBefore, ackTracker.pendingCount)
        assertEquals(emptyList<String>(), events)
        verify(naviaManager, never()).packDirectIfOpen(any(), any(), any())
        assertTrue(flowLines().none { PEER_DID in it || "did:" in it })
    }

    @Test
    fun `a raw ACK-shaped frame that does not unpack leaves its waiter pending and reaches no handler`() = runTest {
        // Given - an object that names the ACK type and a pending id but fails to unpack
        stubInbound()
        val ackTracker = AckTracker()
        val manager = testManager(ackTracker)
        val waiter = ackTracker.register("m-1")
        val pendingBefore = ackTracker.pendingCount
        val raw = "{\"id\":\"ack-raw\",\"type\":\"$TYPE_ACK\",\"from\":\"$PEER_DID\",\"body\":{\"ids\":[\"m-1\"]}}"
        val seen = mutableListOf<String>()
        manager.addMessageHandler(HANDLER_ID) { json -> seen += json }

        // When
        manager.onInboundFrame(raw)
        advanceUntilIdle()

        // Then - no handler saw what the frame claims for itself, no waiter completed, nothing was
        // recorded or ACKed
        assertEquals(emptyList<String>(), seen)
        assertFalse(waiter.isCompleted)
        assertEquals(pendingBefore, ackTracker.pendingCount)
        assertEquals(0, journalCount())
        verify(naviaManager, never()).packDirectIfOpen(any(), any(), any())
        assertTrue(flowLines().none { PEER_DID in it })
    }

    @Test
    fun `an authenticated direct ACK from the configured mediator DID resolves its waiter`() = runTest {
        // Given - a pending send, and the mediator's own ACK for it: a direct frame without a
        // delivery_id, authcrypted from the configured mediator DID
        stubInbound()
        val ackTracker = AckTracker()
        val manager = testManager(ackTracker)
        val events = mutableListOf<String>()
        manager.addMessageHandler(HANDLER_ID) { json -> events += idOf(json) }
        val waiter = ackTracker.register("m-1")

        // When
        manager.onInboundFrame(
            frame("f-ack", message("ack-1", TYPE_ACK, "{\"ids\":[\"m-1\"]}", from = BuildConfig.FIXED_MEDIATOR_DID)),
        )
        advanceUntilIdle()

        // Then - the waiter resolved and nothing was warned about
        assertTrue(waiter.isCompleted)
        assertEquals(0, ackTracker.pendingCount)
        assertEquals(emptyList<String>(), flowWarnings().map { it.msg })

        // And - an ACK is transport only: no journal row and no handler, even with one registered
        assertEquals(0, journalCount())
        assertEquals(emptyList<String>(), events)
    }

    @Test
    fun `an authenticated direct ACK from a peer DID leaves its waiter pending`() = runTest {
        // Given - a pending send, and a direct ACK-typed frame naming it that a peer authcrypted
        // from its own DID: Navia proves the sender, and the sender is not the mediator
        stubInbound()
        val ackTracker = AckTracker()
        val manager = testManager(ackTracker)
        val waiter = ackTracker.register("m-1")
        val pendingBefore = ackTracker.pendingCount

        // When
        manager.onInboundFrame(frame("f-ack", message("ack-1", TYPE_ACK, "{\"ids\":[\"m-1\"]}", from = PEER_DID)))
        advanceUntilIdle()

        // Then - the waiter is untouched, and a direct ACK-typed frame is never ACKed back
        assertFalse(waiter.isCompleted)
        assertEquals(pendingBefore, ackTracker.pendingCount)
        verify(naviaManager, never()).packDirectIfOpen(any(), any(), any())

        // And - exactly the fixed-text warning with the id count, and no DID in the log
        assertEquals(listOf("$ACK_NOT_MEDIATOR (1 id(s))"), flowWarnings().map { it.msg })
        assertTrue(flowWarnings().none { "did:" in it.msg })
    }

    @Test
    fun `an ACK-typed queued delivery that fails the gate is ACKed by its delivery id and its waiter stays pending`() = runTest {
        // Given - someone who can route to one of our DIDs queues an anoncrypt ACK-typed frame
        stubInbound()
        val ackTracker = AckTracker()
        val manager = testManager(ackTracker)
        val waiter = ackTracker.register("m-1")
        val payload = unprovenFrame("p-ack")

        // When
        manager.onInboundFrame(delivery("delivery-1", payload))
        advanceUntilIdle()

        // Then - the delivery slot is released by its delivery id, never the inner id, and the
        // waiter is untouched
        assertEquals(listOf("delivery-1"), ackedIds())
        assertFalse(waiter.isCompleted)
        assertEquals(1, ackTracker.pendingCount)
        assertEquals(0, journalCount())

        // When - the mediator delivers it again
        manager.onInboundFrame(delivery("delivery-2", payload))
        advanceUntilIdle()

        // Then - the copy is ACKed by its own delivery id as well, and the waiter is still pending
        assertEquals(listOf("delivery-1", "delivery-2"), ackedIds())
        assertFalse(waiter.isCompleted)
    }

    @Test
    fun `an authenticated ACK-typed queued delivery leaves its waiter pending and is ACKed by its delivery id`() = runTest {
        // Given - a pending send, and an ACK-typed frame naming it that someone who can route to
        // one of our DIDs authcrypted from a DID of their own and queued: Navia proves its sender,
        // and it still arrives as a queued delivery, which the mediator's own ACK never does
        stubInbound()
        val ackTracker = AckTracker()
        val manager = testManager(ackTracker)
        val waiter = ackTracker.register("m-1")
        val pendingBefore = ackTracker.pendingCount
        val payload = frame(
            "p-ack",
            message("ack-1", TYPE_ACK, "{\"ids\":[\"m-1\"]}", from = THROWAWAY_DID),
        )

        // When
        manager.onInboundFrame(delivery("delivery-1", payload))
        advanceUntilIdle()

        // Then - the waiter is untouched, and the delivery slot is released by its delivery id
        assertFalse(waiter.isCompleted)
        assertEquals(pendingBefore, ackTracker.pendingCount)
        assertEquals(listOf("delivery-1"), ackedIds())

        // And - one fixed-text warning with the id count and no DID
        val warnings = flowWarnings()
        assertEquals(listOf("$ACK_QUEUED (1 id(s))"), warnings.map { it.msg })
        assertTrue(warnings.none { "did:" in it.msg })
        assertTrue(ShadowLog.getLogs().none { THROWAWAY_DID in it.msg })
    }

    @Test
    fun `every copy of an authenticated ACK-typed queued delivery is ACKed by its delivery id with no row and no handler`() = runTest {
        // Given - an ACK-typed frame a sender Navia proved queued to us, and a handler that
        // records everything it sees
        stubInbound()
        val manager = testManager()
        val events = mutableListOf<String>()
        manager.addMessageHandler(HANDLER_ID) { json -> events += idOf(json) }
        val payload = frame("p-ack", message("ack-1", TYPE_ACK, "{\"ids\":[\"m-1\"]}"))

        // When - it is delivered, and delivered again
        manager.onInboundFrame(delivery("delivery-1", payload))
        manager.onInboundFrame(delivery("delivery-2", payload))
        advanceUntilIdle()

        // Then - an ACK-typed frame is transport only: no handler saw it, no row was written, and
        // each copy was ACKed by its own delivery id
        assertEquals(emptyList<String>(), events)
        assertEquals(0, journalCount())
        assertEquals(listOf("delivery-1", "delivery-2"), ackedIds())
    }

    @Test
    fun `an ACK-typed frame without a delivery id is not ACKed`() = runTest {
        // Given - an unproven ACK-typed frame, bare and inside an older mediator's wrapper
        stubInbound()
        val manager = testManager()
        val bare = unprovenFrame("p-bare")
        unprovenFrame("p-wrapped")

        // When
        manager.onInboundFrame(bare)
        manager.onInboundFrame("{\"json\":\"p-wrapped\"}")
        advanceUntilIdle()

        // Then - there is no delivery id, and the inner id is never used for an ACK-typed frame
        verify(naviaManager, never()).packDirectIfOpen(any(), any(), any())
    }

    // queued frames org.json cannot read

    /**
     * A queued delivery of a stored JWE-shaped object with a top-level `1e999` member: the mediator
     * relays the number verbatim and inserts [deliveryId] beside it, and org.json refuses to read
     * the result. Navia ignores both extra members, so the frame itself is what gets unpacked.
     */
    private fun unreadableDelivery(deliveryId: String) = """{"protected":"eyJ","ciphertext":"c","x":1e999,"delivery_id":"$deliveryId"}"""

    @Test
    fun `an unreadable queued frame of a normal type is ACKed by its recovered delivery id`() = runTest {
        // Given
        stubInbound()
        val raw = unreadableDelivery("delivery-unreadable")
        val manager = testManager()
        val events = mutableListOf<String>()
        manager.addMessageHandler(HANDLER_ID) { json -> events += idOf(json) }
        frame(raw, message("m-1"))

        // When
        manager.onInboundFrame(raw)
        advanceUntilIdle()

        // Then - the handlers saw the message, and the ACK names the mediator's delivery id, not
        // the inner message id the mediator has no mapping for
        assertEquals(listOf("m-1"), events)
        assertEquals(listOf("delivery-unreadable"), ackedIds())
    }

    @Test
    fun `an unreadable queued ACK-typed frame leaves its waiter pending and is ACKed by its delivery id`() = runTest {
        // Given - a pending send, and an ACK-typed frame naming it, queued so org.json cannot read it
        stubInbound()
        val ackTracker = AckTracker()
        val manager = testManager(ackTracker)
        val waiter = ackTracker.register("m-1")
        val raw = unreadableDelivery("delivery-unreadable-ack")
        frame(raw, message("ack-1", TYPE_ACK, "{\"ids\":[\"m-1\"]}", from = THROWAWAY_DID))

        // When
        manager.onInboundFrame(raw)
        advanceUntilIdle()

        // Then - it counts as a queued delivery: the waiter is untouched and the slot is released
        // by the delivery id
        assertFalse(waiter.isCompleted)
        assertEquals(1, ackTracker.pendingCount)
        assertEquals(listOf("delivery-unreadable-ack"), ackedIds())
        assertEquals(listOf("$ACK_QUEUED (1 id(s))"), flowWarnings().map { it.msg })
    }

    @Test
    fun `an unreadable queued frame that can never be unpacked is ACKed by its recovered delivery id`() = runTest {
        // Given - the usual queued shape, the stored attachment under `json`, carrying a member
        // org.json refuses; the whole frame is no JWE, so Navia rejects it as malformed
        stubInbound()
        val raw = """{"delivery_id":"d-poison","json":{"protected":"eyJ","ciphertext":"c","x":1e999}}"""
        unpackFailures[raw] = DidCommException.UnpackingException("Unpacking error: Malformed message: not a JWE")
        val manager = testManager()

        // When
        manager.onInboundFrame(raw)
        advanceUntilIdle()

        // Then - the slot is released by the mediator's delivery id, so ten such frames cannot
        // stall delivery to the device
        assertEquals(listOf("d-poison"), ackedIds())
    }

    @Test
    fun `an authenticated direct mediator ACK is never ACKed`() = runTest {
        // Given - the mediator's own ACK for a pending send: a bare frame from its DID
        stubInbound()
        val ackTracker = AckTracker()
        val manager = testManager(ackTracker)
        val events = mutableListOf<String>()
        manager.addMessageHandler(HANDLER_ID) { json -> events += idOf(json) }
        val waiter = ackTracker.register("m-1")
        val ack = message("ack-1", TYPE_ACK, "{\"ids\":[\"m-1\"]}", from = BuildConfig.FIXED_MEDIATOR_DID)

        // When
        manager.onInboundFrame(frame("f-ack", ack))
        advanceUntilIdle()

        // Then - the waiter resolved and nothing went back, so the ACK exchange cannot loop
        assertTrue(waiter.isCompleted)
        verify(naviaManager, never()).packDirectIfOpen(any(), any(), any())

        // And - it leaves no journal row and reaches no handler
        assertEquals(0, journalCount())
        assertEquals(emptyList<String>(), events)
    }

    // unproven senders and the dedupe row

    @Test
    fun `an unproven message is never handed on or recorded, so the genuine message with its id still reaches the handlers`() = runTest {
        // Given - a spoofed frame that copies the id of a genuine message queued behind it
        stubInbound()
        val spoof = unprovenFrame("p-spoof")
        val genuine = frame("p-genuine", message("m-1", TYPE_CHAT, "genuine"))
        val manager = testManager()
        val seen = mutableListOf<String>()
        manager.addMessageHandler(HANDLER_ID) { json -> seen += JSONObject(json).getString("body") }

        // When
        manager.onInboundFrame(delivery("delivery-1", spoof))
        manager.onInboundFrame(delivery("delivery-2", genuine))
        advanceUntilIdle()

        // Then - only the genuine message reached the handlers and left a row; both deliveries
        // were ACKed
        assertEquals(listOf("genuine"), seen)
        assertEquals(1, journalCount())
        assertEquals(listOf("m-1"), journaledIds())
        assertEquals(listOf("delivery-1", "delivery-2"), ackedIds())

        // When - the genuine message is delivered again
        manager.onInboundFrame(delivery("delivery-3", genuine))
        advanceUntilIdle()

        // Then - the row it left makes the copy a duplicate, re-ACKed without the handlers
        assertEquals(1, seen.size)
        assertEquals(listOf("delivery-1", "delivery-2", "delivery-3"), ackedIds())
    }

    @Test
    fun `a redelivered unproven message never reaches the handlers and is ACKed each time`() = runTest {
        // Given
        stubInbound()
        val payload = unprovenFrame("p-1")
        val manager = testManager()
        val events = mutableListOf<String>()
        manager.addMessageHandler(HANDLER_ID) { json -> events += idOf(json) }

        // When
        manager.onInboundFrame(delivery("delivery-1", payload))
        manager.onInboundFrame(delivery("delivery-2", payload))
        advanceUntilIdle()

        // Then - nothing was recorded, no handler decided, and both deliveries were ACKed
        assertEquals(emptyList<String>(), events)
        assertEquals(0, journalCount())
        assertEquals(listOf("delivery-1", "delivery-2"), ackedIds())
    }

    // message id limits

    @Test
    fun `a message whose id breaks the section 2 limits is ACKed and dropped before any database write`() = runTest {
        // Given - six ids the gateway's validate_message_id refuses, each on its own delivery
        stubInbound()
        val badIds = listOf("", "a".repeat(129), "has space", "ümlaut", "nul\u0000", "del\u007F")
        val manager = testManager()
        val events = mutableListOf<String>()
        manager.addMessageHandler(HANDLER_ID) { json -> events += idOf(json) }

        // When
        badIds.forEachIndexed { index, id ->
            manager.onInboundFrame(delivery("delivery-$index", frame("p-$index", message(id))))
        }
        advanceUntilIdle()

        // Then - no handler saw any of them, none was journaled, and every delivery is
        // ACKed by its delivery id, in the order the frames arrived
        assertEquals(emptyList<String>(), events)
        assertEquals(0, journalCount())
        val ackMessages = argumentCaptor<String>()
        verify(naviaManager, times(badIds.size)).packDirectIfOpen(ackMessages.capture(), any(), any())
        assertEquals(badIds.indices.map { "delivery-$it" }, ackMessages.allValues.map(::ackIdOf))
    }

    @Test
    fun `an id of 128 printable ASCII characters reaches the handlers`() = runTest {
        // Given - the longest id section 2 allows
        stubInbound()
        val longest = "~".repeat(128)
        val manager = testManager()
        val events = mutableListOf<String>()
        manager.addMessageHandler(HANDLER_ID) { json -> events += idOf(json) }

        // When
        manager.onInboundFrame(delivery("delivery-1", frame("p-1", message(longest))))
        advanceUntilIdle()

        // Then
        assertEquals(listOf(longest), events)
        assertEquals(1, journalCount())
        val ackMessage = argumentCaptor<String>()
        verify(naviaManager, times(1)).packDirectIfOpen(ackMessage.capture(), any(), any())
        assertEquals("delivery-1", ackIdOf(ackMessage.firstValue))
    }

    @Test
    fun `the ACK for a dropped id waits for the handlers of the message ahead of it`() = runTest {
        // Given - m-1 is held in its handler, and a message with a bad id arrives behind it
        stubInbound()
        val gate = CompletableDeferred<Unit>()
        val manager = testManager()
        val events = mutableListOf<String>()
        manager.addMessageHandler(HANDLER_ID) { json ->
            val id = idOf(json)
            events += id
            if (id == "m-1") gate.await()
        }
        manager.onInboundFrame(delivery("delivery-1", frame("p-1", message("m-1"))))
        manager.onInboundFrame(delivery("delivery-2", frame("p-2", message("has space"))))
        runCurrent()

        // Then - nothing is ACKed while m-1's handler runs, the dropped one included
        verify(naviaManager, never()).packDirectIfOpen(any(), any(), any())
        assertEquals(listOf("m-1"), events)

        // When - m-1's handler returns
        gate.complete(Unit)
        advanceUntilIdle()

        // Then - both deliveries are ACKed in order, and only m-1 reached the handlers or the table
        val ackMessages = argumentCaptor<String>()
        verify(naviaManager, times(2)).packDirectIfOpen(ackMessages.capture(), any(), any())
        assertEquals(listOf("delivery-1", "delivery-2"), ackMessages.allValues.map(::ackIdOf))
        assertEquals(listOf("m-1"), events)
        assertEquals(1, journalCount())
    }

    @Test
    fun `a group control frame with an id outside section 2 is ACKed and dropped`() = runTest {
        // Given - the gate covers every inbound type, not only the chat and whistle messages
        stubInbound()
        val manager = testManager()
        val events = mutableListOf<String>()
        manager.addMessageHandler(HANDLER_ID) { json -> events += idOf(json) }
        val members = message("group members", TYPE_GROUP_MEMBERS, "{\"group_id\":\"group-1\",\"members\":[]}")

        // When
        manager.onInboundFrame(delivery("delivery-1", frame("p-1", members)))
        advanceUntilIdle()

        // Then
        assertEquals(emptyList<String>(), events)
        assertEquals(0, journalCount())
        val ackMessage = argumentCaptor<String>()
        verify(naviaManager, times(1)).packDirectIfOpen(ackMessage.capture(), any(), any())
        assertEquals("delivery-1", ackIdOf(ackMessage.firstValue))
    }

    @Test
    fun `a dropped message without a delivery id is ACKed by its inner id`() = runTest {
        // Given - an older mediator that wraps nothing, so the inner id is the only ACK target
        stubInbound()
        val manager = testManager()
        val events = mutableListOf<String>()
        manager.addMessageHandler(HANDLER_ID) { json -> events += idOf(json) }

        // When
        manager.onInboundFrame(frame("p-1", message("has space")))
        advanceUntilIdle()

        // Then
        assertEquals(emptyList<String>(), events)
        assertEquals(0, journalCount())
        val ackMessage = argumentCaptor<String>()
        verify(naviaManager, times(1)).packDirectIfOpen(ackMessage.capture(), any(), any())
        assertEquals("has space", ackIdOf(ackMessage.firstValue))
    }

    @Test
    fun `an ACK frame with an id outside section 2 still resolves its waiter and is dropped without an ACK`() = runTest {
        // Given - a pending send, and the mediator's ACK for it carrying an id the rule refuses
        stubInbound()
        val ackTracker = AckTracker()
        val manager = testManager(ackTracker)
        val events = mutableListOf<String>()
        manager.addMessageHandler(HANDLER_ID) { json -> events += idOf(json) }
        val waiter = ackTracker.register("m-1")

        // When
        manager.onInboundFrame(
            frame("f-ack", message("ack id", TYPE_ACK, "{\"ids\":[\"m-1\"]}", from = BuildConfig.FIXED_MEDIATOR_DID)),
        )
        advanceUntilIdle()

        // Then - the decode stage resolved the waiter; dispatch dropped the frame and ACKs no ACK
        assertTrue(waiter.isCompleted)
        assertEquals(emptyList<String>(), events)
        assertEquals(0, journalCount())
        verify(naviaManager, never()).packDirectIfOpen(any(), any(), any())
    }

    @Test
    fun `a redelivered copy of a message still held behind a slow handler is ACKed only after the original's handlers returned`() = runTest {
        // Given - the original m-1 is held in its handler, with its journal row PENDING
        stubInbound()
        unpacked["payload-1"] = message("m-1")
        val gate = CompletableDeferred<Unit>()
        val manager = testManager()
        val events = mutableListOf<String>()
        manager.addMessageHandler(HANDLER_ID) { json ->
            events += idOf(json)
            gate.await()
        }
        manager.onInboundFrame(delivery("delivery-1", "payload-1"))
        runCurrent()

        // When - the mediator redelivers m-1 while the original's handler is still running
        manager.onInboundFrame(delivery("delivery-2", "payload-1"))
        runCurrent()

        // Then - the copy waits behind the original, unmarked and unACKed
        verify(naviaManager, never()).packDirectIfOpen(any(), any(), any())
        assertEquals(1, journalCount())
        assertEquals(listOf("m-1"), events)

        // When - the original's handler returns
        gate.complete(Unit)
        advanceUntilIdle()

        // Then - the handlers saw m-1 once, and both deliveries are ACKed
        assertEquals(listOf("m-1"), events)
        val ackMessages = argumentCaptor<String>()
        verify(naviaManager, times(2)).packDirectIfOpen(ackMessages.capture(), any(), any())
        assertEquals(listOf("delivery-1", "delivery-2"), ackMessages.allValues.map(::ackIdOf).sorted())
    }

    @Test
    fun `a failed dedupe insert leaves the delivery unACKed for redelivery and the pipeline running`() = runTest {
        // Given - the first journal write fails, later ones succeed
        stubInbound()
        val inserts = AtomicInteger(0)
        journal.beforeAdmit = {
            if (inserts.incrementAndGet() == 1) throw IllegalStateException("database unavailable")
        }
        unpacked["payload-1"] = message("m-1")
        unpacked["payload-2"] = message("m-2")
        val manager = testManager()
        val events = mutableListOf<String>()
        manager.addMessageHandler(HANDLER_ID) { json -> events += idOf(json) }

        // When
        manager.onInboundFrame(delivery("delivery-1", "payload-1"))
        manager.onInboundFrame(delivery("delivery-2", "payload-2"))
        advanceUntilIdle()

        // Then - m-1 stays with the mediator for redelivery; m-2 is handled and ACKed
        assertEquals(listOf("m-2"), events)
        val ackMessages = argumentCaptor<String>()
        verify(naviaManager, times(1)).packDirectIfOpen(ackMessages.capture(), any(), any())
        assertEquals("delivery-2", ackIdOf(ackMessages.firstValue))
    }

    // liveness

    @Test
    fun `a throwing handler skips neither the other handlers nor later frames`() = runTest {
        // Given - one handler that throws on the first message, one that records everything
        stubInbound()
        val first = frame("f-1", message("m-1"))
        val second = frame("f-2", message("m-2"))
        val manager = testManager()
        val thrower = mutableListOf<String>()
        val recorder = mutableListOf<String>()
        manager.addMessageHandler("thrower") { json ->
            val id = idOf(json)
            if (id == "m-1") throw IllegalStateException("handler failure")
            thrower += id
        }
        manager.addMessageHandler(HANDLER_ID) { json -> recorder += idOf(json) }

        // When
        manager.onInboundFrame(first)
        manager.onInboundFrame(second)
        advanceUntilIdle()

        // Then
        assertEquals(listOf("m-1", "m-2"), recorder)
        assertEquals(listOf("m-2"), thrower)
    }

    @Test
    fun `a handler leaking a TimeoutCancellationException from withTimeout leaves the pipeline running`() = runTest {
        // Given - a handler whose withTimeout escapes it
        stubInbound()
        val first = frame("f-1", message("m-1"))
        val second = frame("f-2", message("m-2"))
        val manager = testManager()
        val events = mutableListOf<String>()
        manager.addMessageHandler(HANDLER_ID) { json ->
            val id = idOf(json)
            if (id == "m-1") withTimeout(10) { awaitCancellation() }
            events += id
        }

        // When
        manager.onInboundFrame(first)
        manager.onInboundFrame(second)
        advanceUntilIdle()

        // Then - the first message's handler was cut short, the pipeline carried on
        assertEquals(listOf("m-2"), events)

        // And - it keeps accepting frames afterwards
        manager.onInboundFrame(frame("f-3", message("m-3")))
        advanceUntilIdle()
        assertEquals(listOf("m-2", "m-3"), events)
    }

    @Test
    fun `an unpack failure reaches no handler, and the frames after it keep their order`() = runTest {
        // Given - the first frame is not DIDComm, the second is
        stubInbound()
        val second = frame("f-2", message("m-2"))
        val manager = testManager()
        val events = mutableListOf<String>()
        manager.addMessageHandler(HANDLER_ID) { json -> events += idOf(json) }

        // When
        manager.onInboundFrame("not-didcomm")
        manager.onInboundFrame(second)
        advanceUntilIdle()

        // Then - the failed frame is not dispatched, and the next one is
        assertEquals(listOf("m-2"), events)
    }

    @Test
    fun `an unpackable delivery is ACKed by its delivery id and no handler sees the raw frame`() = runTest {
        // Given - a delivery the FFI cannot unpack, and a held handler
        stubInbound()
        unpackFailures["poison-1"] = DidCommException.UnpackingException("Unpacking error: Malformed message: not a JWE")
        val raw = delivery("delivery-poison", "poison-1")
        val gate = CompletableDeferred<Unit>()
        val manager = testManager()
        val seen = mutableListOf<String>()
        manager.addMessageHandler(HANDLER_ID) { json ->
            seen += json
            gate.await()
        }

        // When
        manager.onInboundFrame(raw)
        runCurrent()

        // Then - no handler has the raw frame, and its delivery is ACKed once it is settled
        assertEquals(emptyList<String>(), seen)
        gate.complete(Unit)
        advanceUntilIdle()

        // Then - exactly one ACK, naming the delivery id; no dedupe row for a frame with no message id
        val ackMessages = argumentCaptor<String>()
        verify(naviaManager, times(1)).packDirectIfOpen(ackMessages.capture(), any(), any())
        assertEquals("delivery-poison", ackIdOf(ackMessages.firstValue))
        assertEquals(0, journalCount())

        // And - a fault of the frame itself settles without probing the store
        verify(naviaManager, never()).getIfOpen(any(), any())
    }

    @Test
    fun `a first DatabaseException, a GeneralException and a non-DIDComm failure are not ACKed`() = runTest {
        // Given - deliveries that fail for reasons that may clear on redelivery
        stubInbound()
        unpackFailures["general-1"] = DidCommException.GeneralException("General error: Not initialized")
        unpackFailures["database-1"] = DidCommException.DatabaseException("Database error: locked")
        val frames = listOf(
            delivery("delivery-general", "general-1"),
            delivery("delivery-database", "database-1"),
            // No unpack result registered: the default non-DIDComm failure
            delivery("delivery-plain", "no-entry"),
        )
        val manager = testManager()
        val seen = mutableListOf<String>()
        manager.addMessageHandler(HANDLER_ID) { json -> seen += json }

        // When
        frames.forEach(manager::onInboundFrame)
        advanceUntilIdle()

        // Then - no raw frame reached a handler, and none was ACKed
        assertEquals(emptyList<String>(), seen)
        verify(naviaManager, never()).packDirectIfOpen(any(), any(), any())
    }

    /**
     * Delivers the stored message [payload] [AppConstants.WebSocket.MAX_TRANSIENT_UNPACK_ATTEMPTS]
     * times, under a fresh delivery id each time, with every unpack failing with [failure] while
     * the store answers the probe, and checks that the delivery that reaches the cap is the only
     * one ACKed, by its own id.
     */
    private suspend fun TestScope.assertAckedOnCapDelivery(payload: String, failure: Exception) {
        val cap = AppConstants.WebSocket.MAX_TRANSIENT_UNPACK_ATTEMPTS
        unpackFailures[payload] = failure
        val deliveries = (1..cap).map { attempt -> delivery("delivery-$attempt", payload) }
        val manager = testManager()
        val seen = mutableListOf<String>()
        manager.addMessageHandler(HANDLER_ID) { json -> seen += json }

        // When - every delivery before the cap fails
        deliveries.dropLast(1).forEach(manager::onInboundFrame)
        advanceUntilIdle()

        // Then - no handler saw a raw frame, and none was ACKed
        assertEquals(emptyList<String>(), seen)
        verify(naviaManager, never()).packDirectIfOpen(any(), any(), any())

        // When - the delivery that reaches the cap fails the same way
        manager.onInboundFrame(deliveries.last())
        advanceUntilIdle()

        // Then - that delivery alone is ACKed, by its own id, after the store answered a probe for
        // every delivery; a frame with no message id writes no dedupe row
        assertEquals(emptyList<String>(), seen)
        assertEquals(listOf("delivery-$cap"), ackedIds())
        verify(naviaManager, times(cap)).getIfOpen(AppConstants.WebSocket.STORE_PROBE_CATEGORY, AppConstants.WebSocket.STORE_PROBE_KEY)
        assertEquals(0, journalCount())
    }

    @Test
    fun `a GeneralException frame is ACKed on the delivery that reaches the cap and not before`() = runTest {
        // Given - a stored message whose unpack task fails on every delivery, as a task that
        // panicked inside Navia's runtime does
        stubInbound()

        // When / Then
        assertAckedOnCapDelivery("general-1", DidCommException.GeneralException("General error: task 7 panicked"))
    }

    @Test
    fun `a non-DIDComm failure is ACKed on the delivery that reaches the cap and not before`() = runTest {
        // Given - a stored message whose unpack fails with an exception from outside Navia's error type
        stubInbound()

        // When / Then
        assertAckedOnCapDelivery("runtime-1", RuntimeException("unexpected failure"))
    }

    @Test
    fun `a Rust panic at the FFI is ACKed on the delivery that reaches the cap and not before`() = runTest {
        // Given - a stored message that panics the unpack on every delivery, which UniFFI reports as
        // InternalException
        stubInbound()

        // When / Then
        assertAckedOnCapDelivery("panic-1", InternalException("unpack panicked"))
    }

    @Test
    fun `a GeneralException frame is neither ACKed nor counted while the store probe fails`() = runTest {
        // Given - Navia cannot serve the unpack, and the probe read fails the same way
        stubInbound()
        val cap = AppConstants.WebSocket.MAX_TRANSIENT_UNPACK_ATTEMPTS
        unpackFailures["general-1"] = DidCommException.GeneralException("General error: Not initialized")
        doAnswer<String> { throw DidCommException.GeneralException("General error: Not initialized") }
            .whenever(naviaManager).getIfOpen(any(), any())
        val manager = testManager()
        val seen = mutableListOf<String>()
        manager.addMessageHandler(HANDLER_ID) { json -> seen += json }

        // When - more deliveries than the cap arrive while the probe fails
        (1..cap + 1).forEach { attempt -> manager.onInboundFrame(delivery("delivery-down-$attempt", "general-1")) }
        advanceUntilIdle()

        // Then - no raw frame reached a handler and the store was probed for each, but none was ACKed
        assertEquals(0, seen.size)
        verify(naviaManager, times(cap + 1)).getIfOpen(any(), any())
        verify(naviaManager, never()).packDirectIfOpen(any(), any(), any())

        // When - Navia is closed by the time the probe of one more delivery runs
        doThrow(NaviaClosedException()).whenever(naviaManager).getIfOpen(any(), any())
        manager.onInboundFrame(delivery("delivery-closed", "general-1"))
        advanceUntilIdle()

        // Then - that delivery is left uncounted and unACKed too
        verify(naviaManager, never()).packDirectIfOpen(any(), any(), any())

        // When - the store answers again and the frame fails on every delivery before the cap
        doReturn("").whenever(naviaManager).getIfOpen(any(), any())
        (1 until cap).forEach { attempt -> manager.onInboundFrame(delivery("delivery-$attempt", "general-1")) }
        advanceUntilIdle()

        // Then - the failures while the probe failed left no count behind
        verify(naviaManager, never()).packDirectIfOpen(any(), any(), any())

        // When - the delivery that reaches the cap since the store came back fails the same way
        manager.onInboundFrame(delivery("delivery-$cap", "general-1"))
        advanceUntilIdle()

        // Then - it is ACKed by its own id
        assertEquals(listOf("delivery-$cap"), ackedIds())
    }

    @Test
    fun `a CancellationException from the unpack is neither counted, probed, handed out nor ACKed`() = runTest {
        // Given - an unpack that raises a stray cancellation on every delivery of one frame, and a
        // message that unpacks behind it
        stubInbound()
        val cap = AppConstants.WebSocket.MAX_TRANSIENT_UNPACK_ATTEMPTS
        unpackFailures["cancelled-1"] = CancellationException("stray cancellation")
        val next = delivery("delivery-next", frame("p-next", message("m-next")))
        val manager = testManager()
        val seen = mutableListOf<String>()
        manager.addMessageHandler(HANDLER_ID) { json -> seen += json }

        // When - the frame arrives more often than the cap, then the message behind it
        (1..cap + 1).forEach { attempt -> manager.onInboundFrame(delivery("delivery-cancelled-$attempt", "cancelled-1")) }
        manager.onInboundFrame(next)
        advanceUntilIdle()

        // Then - the decode stage carried on to the message behind it, and the cancelled frame was
        // never handed to the handlers, probed or ACKed
        assertEquals(listOf("m-next"), seen.map(::idOf))
        verify(naviaManager, never()).getIfOpen(any(), any())
        assertEquals(listOf("delivery-next"), ackedIds())

        // When - the same frame then fails with a GeneralException on every delivery before the cap
        unpackFailures["cancelled-1"] = DidCommException.GeneralException("General error: task 7 panicked")
        (1 until cap).forEach { attempt -> manager.onInboundFrame(delivery("delivery-$attempt", "cancelled-1")) }
        advanceUntilIdle()

        // Then - the cancellations left no count behind
        assertEquals(listOf("delivery-next"), ackedIds())

        // When - the delivery that reaches the cap fails the same way
        manager.onInboundFrame(delivery("delivery-$cap", "cancelled-1"))
        advanceUntilIdle()

        // Then - it is ACKed by its own id
        assertEquals(listOf("delivery-next", "delivery-$cap"), ackedIds())
    }

    @Test
    fun `a DatabaseException frame is ACKed on its third delivery by that delivery's id`() = runTest {
        // Given - one stored message the FFI fails on with a DatabaseException every time, as Navia
        // 1.5.0 fails a frame whose sender kid its DID document does not list, delivered under a
        // fresh delivery id each time, and a handler held on the third delivery
        stubInbound()
        val payload = "{\"protected\":\"eyJhbGciOiJFQ0RILTEuUFUifQ\",\"ciphertext\":\"stuck-1\"}"
        unpackFailures[payload] = DidCommException.DatabaseException("Database error: Storage operation failed: unpack - DID URL not found: DID URL not found: Sender kid not found in did")
        val deliveries = listOf("delivery-1", "delivery-2", "delivery-3").map { objectDelivery(it, payload) }
        val gate = CompletableDeferred<Unit>()
        val manager = testManager()
        val seen = mutableListOf<String>()
        manager.addMessageHandler(HANDLER_ID) { json ->
            seen += json
            if (json == deliveries.last()) gate.await()
        }

        // When - the first two deliveries fail
        manager.onInboundFrame(deliveries[0])
        manager.onInboundFrame(deliveries[1])
        advanceUntilIdle()

        // Then - no handler saw a raw frame, and neither was ACKed
        assertEquals(emptyList<String>(), seen)
        verify(naviaManager, never()).packDirectIfOpen(any(), any(), any())

        // When - the third fails the same way
        manager.onInboundFrame(deliveries[2])
        runCurrent()

        // Then - no handler has the raw frame, and the ACK comes without waiting for one
        assertEquals(emptyList<String>(), seen)
        gate.complete(Unit)
        advanceUntilIdle()

        // Then - exactly one ACK, naming the third delivery id
        assertEquals(listOf("delivery-3"), ackedIds())
        assertEquals(0, journalCount())
    }

    @Test
    fun `two DatabaseException frames failing twice each are not ACKed`() = runTest {
        // Given - two different stored messages, interleaved, two deliveries each
        stubInbound()
        unpackFailures["database-a"] = DidCommException.DatabaseException("Database error: locked")
        unpackFailures["database-b"] = DidCommException.DatabaseException("Database error: locked")
        val frames = listOf(
            delivery("delivery-a1", "database-a"),
            delivery("delivery-b1", "database-b"),
            delivery("delivery-a2", "database-a"),
            delivery("delivery-b2", "database-b"),
        )
        val manager = testManager()
        val seen = mutableListOf<String>()
        manager.addMessageHandler(HANDLER_ID) { json -> seen += json }

        // When
        frames.forEach(manager::onInboundFrame)
        advanceUntilIdle()

        // Then - four failures, but two per frame, so neither frame reached the cap
        assertEquals(emptyList<String>(), seen)
        verify(naviaManager, never()).packDirectIfOpen(any(), any(), any())
    }

    @Test
    fun `a DatabaseException frame delivered again after the cap is ACKed again`() = runTest {
        // Given - the ACK for the third delivery was lost, so the mediator delivers a fourth time
        stubInbound()
        unpackFailures["database-1"] = DidCommException.DatabaseException("Database error: locked")
        val deliveries = (1..4).map { attempt -> delivery("delivery-$attempt", "database-1") }
        val manager = testManager()
        val seen = mutableListOf<String>()
        manager.addMessageHandler(HANDLER_ID) { json -> seen += json }

        // When
        deliveries.forEach(manager::onInboundFrame)
        advanceUntilIdle()

        // Then - the third and the fourth delivery are ACKed, each by its own id
        assertEquals(emptyList<String>(), seen)
        assertEquals(listOf("delivery-3", "delivery-4"), ackedIds())
    }

    @Test
    fun `a DatabaseException frame without a delivery id is neither counted nor ACKed`() = runTest {
        // Given - an older mediator's wrapper around a frame that fails with a DatabaseException
        stubInbound()
        unpackFailures["database-1"] = DidCommException.DatabaseException("Database error: locked")
        val withoutId = "{\"json\":\"database-1\"}"
        val manager = testManager()
        val seen = mutableListOf<String>()
        manager.addMessageHandler(HANDLER_ID) { json -> seen += json }

        // When - it arrives three times
        repeat(3) { manager.onInboundFrame(withoutId) }
        advanceUntilIdle()

        // Then - nothing to ACK, and nothing to count, so the store is left unprobed
        assertEquals(emptyList<String>(), seen)
        verify(naviaManager, never()).packDirectIfOpen(any(), any(), any())
        verify(naviaManager, never()).getIfOpen(any(), any())

        // When - the same stored message then arrives with delivery ids
        manager.onInboundFrame(delivery("delivery-1", "database-1"))
        manager.onInboundFrame(delivery("delivery-2", "database-1"))
        advanceUntilIdle()

        // Then - the count started at the first delivery that carried an id
        verify(naviaManager, never()).packDirectIfOpen(any(), any(), any())

        // When
        manager.onInboundFrame(delivery("delivery-3", "database-1"))
        advanceUntilIdle()

        // Then
        assertEquals(listOf("delivery-3"), ackedIds())
    }

    @Test
    fun `a frame that fails twice with DatabaseException and then unpacks is ACKed through the normal path`() = runTest {
        // Given - a store failure that clears before the third delivery
        stubInbound()
        unpackFailures["recovers-1"] = DidCommException.DatabaseException("Database error: locked")
        val manager = testManager()
        val seen = mutableListOf<String>()
        manager.addMessageHandler(HANDLER_ID) { json -> seen += json }
        val failing = listOf(delivery("delivery-1", "recovers-1"), delivery("delivery-2", "recovers-1"))

        // When - two deliveries fail
        failing.forEach(manager::onInboundFrame)
        advanceUntilIdle()

        // Then
        verify(naviaManager, never()).packDirectIfOpen(any(), any(), any())

        // When - the store recovers and the third delivery unpacks
        frame("recovers-1", message("m-recovered"))
        manager.onInboundFrame(delivery("delivery-3", "recovers-1"))
        advanceUntilIdle()

        // Then - the message reached the handler once, and no raw frame did, and its delivery
        // was ACKed by the delivery id once, as any unpacked message is
        assertEquals(1, seen.size)
        assertEquals("m-recovered", idOf(seen[0]))
        assertEquals(listOf("delivery-3"), ackedIds())
        assertEquals(1, journalCount())
    }

    @Test
    fun `an unpackable frame without a delivery id is not ACKed`() = runTest {
        // Given - a bare frame and an older mediator's wrapper, neither carrying a delivery id
        stubInbound()
        unpackFailures["bare-poison"] = DidCommException.UnpackingException("Unpacking error: Malformed message: not a JWE")
        unpackFailures["wrapped-poison"] = DidCommException.UnpackingException("Unpacking error: Malformed message: not a JWE")
        val bare = "bare-poison"
        val wrapped = "{\"json\":\"wrapped-poison\"}"
        val manager = testManager()
        val seen = mutableListOf<String>()
        manager.addMessageHandler(HANDLER_ID) { json -> seen += json }

        // When
        manager.onInboundFrame(bare)
        manager.onInboundFrame(wrapped)
        advanceUntilIdle()

        // Then - neither raw frame reached a handler, and there was nothing to ACK
        assertEquals(emptyList<String>(), seen)
        verify(naviaManager, never()).packDirectIfOpen(any(), any(), any())
        verify(naviaManager, never()).getIfOpen(any(), any())
    }

    @Test
    fun `a DatabaseException frame is neither ACKed nor counted while the store probe fails`() = runTest {
        // Given - the key store is down, so the frame fails with a DatabaseException and the probe
        // read fails the same way
        stubInbound()
        unpackFailures["database-1"] = DidCommException.DatabaseException("Database error: locked")
        whenever(naviaManager.getIfOpen(any(), any())).thenAnswer { throw DidCommException.DatabaseException("Database error: locked") }
        val outage = (1..3).map { attempt -> delivery("delivery-outage-$attempt", "database-1") }
        val manager = testManager()
        val seen = mutableListOf<String>()
        manager.addMessageHandler(HANDLER_ID) { json -> seen += json }

        // When - three deliveries arrive during the outage
        outage.forEach(manager::onInboundFrame)
        advanceUntilIdle()

        // Then - no raw frame reached a handler, the store was probed for each, none was ACKed
        assertEquals(emptyList<String>(), seen)
        verify(naviaManager, times(3)).getIfOpen(AppConstants.WebSocket.STORE_PROBE_CATEGORY, AppConstants.WebSocket.STORE_PROBE_KEY)
        verify(naviaManager, never()).packDirectIfOpen(any(), any(), any())

        // When - the store answers again and the frame fails on two further deliveries
        doReturn("").whenever(naviaManager).getIfOpen(any(), any())
        manager.onInboundFrame(delivery("delivery-1", "database-1"))
        manager.onInboundFrame(delivery("delivery-2", "database-1"))
        advanceUntilIdle()

        // Then - the outage left no count behind, so two failures stay below the cap
        verify(naviaManager, never()).packDirectIfOpen(any(), any(), any())

        // When - the third delivery since the store came back fails the same way
        manager.onInboundFrame(delivery("delivery-3", "database-1"))
        advanceUntilIdle()

        // Then - it is ACKed by its own id
        assertEquals(listOf("delivery-3"), ackedIds())
    }

    @Test
    fun `an UnpackingException is not counted toward the DatabaseException cap`() = runTest {
        // Given - a frame that fails as a fault of the frame itself on its first two deliveries
        stubInbound()
        unpackFailures["mixed-1"] = DidCommException.UnpackingException("Unpacking error: Malformed message: not a JWE")
        val manager = testManager()
        val seen = mutableListOf<String>()
        manager.addMessageHandler(HANDLER_ID) { json -> seen += json }

        // When - two deliveries fail with UnpackingException
        manager.onInboundFrame(delivery("delivery-1", "mixed-1"))
        manager.onInboundFrame(delivery("delivery-2", "mixed-1"))
        advanceUntilIdle()

        // And - the same frame then fails with DatabaseException on two more deliveries
        unpackFailures["mixed-1"] = DidCommException.DatabaseException("Database error: locked")
        manager.onInboundFrame(delivery("delivery-3", "mixed-1"))
        manager.onInboundFrame(delivery("delivery-4", "mixed-1"))
        advanceUntilIdle()

        // Then - each UnpackingException delivery was ACKed at once, and the DatabaseException
        // deliveries count one and two, below the cap
        assertEquals(0, seen.size)
        assertEquals(listOf("delivery-1", "delivery-2"), ackedIds())
    }

    /**
     * Delivers the stored message [payload] [AppConstants.WebSocket.MAX_TRANSIENT_UNPACK_ATTEMPTS]
     * times, under a fresh delivery id each time, with the unpack failing with [beforeCap] on every
     * delivery before the cap and with [atCap] on the delivery that reaches it, while the store
     * answers the probe. Checks that both failures count toward the frame's one cap: the delivery
     * that reaches it is the only one ACKed, by its own id.
     */
    private suspend fun TestScope.assertCountedTogether(payload: String, beforeCap: Exception, atCap: Exception) {
        val cap = AppConstants.WebSocket.MAX_TRANSIENT_UNPACK_ATTEMPTS
        unpackFailures[payload] = beforeCap
        val deliveries = (1..cap).map { attempt -> delivery("delivery-$attempt", payload) }
        val manager = testManager()
        val seen = mutableListOf<String>()
        manager.addMessageHandler(HANDLER_ID) { json -> seen += json }

        // When - every delivery before the cap fails with the first failure
        deliveries.dropLast(1).forEach(manager::onInboundFrame)
        advanceUntilIdle()

        // Then - none was ACKed, and no handler saw a raw frame
        assertEquals(emptyList<String>(), seen)
        verify(naviaManager, never()).packDirectIfOpen(any(), any(), any())

        // When - the delivery that reaches the cap fails with the other failure
        unpackFailures[payload] = atCap
        manager.onInboundFrame(deliveries.last())
        advanceUntilIdle()

        // Then - the earlier failures counted toward its cap, so that delivery alone is ACKed, by
        // its own id, after the store answered a probe for every delivery
        assertEquals(emptyList<String>(), seen)
        assertEquals(listOf("delivery-$cap"), ackedIds())
        verify(naviaManager, times(cap)).getIfOpen(AppConstants.WebSocket.STORE_PROBE_CATEGORY, AppConstants.WebSocket.STORE_PROBE_KEY)
    }

    @Test
    fun `DatabaseException failures and a GeneralException at the cap share one count`() = runTest {
        // Given - a stored message whose unpack fails with a DatabaseException on every delivery
        // before the cap and with a GeneralException on the delivery that reaches it
        stubInbound()

        // When / Then
        assertCountedTogether(
            payload = "mixed-db-1",
            beforeCap = DidCommException.DatabaseException("Database error: locked"),
            atCap = DidCommException.GeneralException("General error: task 7 panicked"),
        )
    }

    @Test
    fun `GeneralException failures and a DatabaseException at the cap share one count`() = runTest {
        // Given - a stored message whose unpack fails with a GeneralException on every delivery
        // before the cap and with a DatabaseException on the delivery that reaches it
        stubInbound()

        // When / Then
        assertCountedTogether(
            payload = "mixed-general-1",
            beforeCap = DidCommException.GeneralException("General error: task 7 panicked"),
            atCap = DidCommException.DatabaseException("Database error: locked"),
        )
    }

    // body decoding

    @Test
    fun `a plain chat body reaches handlers as the text itself`() = runTest {
        // Given - since AAR 1.3.3 the FFI hands a String body over verbatim
        stubInbound()
        val chat = frame("f-1", message("m-1", TYPE_CHAT, "Hello"))
        val manager = testManager()
        val bodies = mutableListOf<String>()
        manager.addMessageHandler(HANDLER_ID) { json -> bodies += JSONObject(json).optString("body") }

        // When
        manager.onInboundFrame(chat)
        advanceUntilIdle()

        // Then
        assertEquals(listOf("Hello"), bodies)
    }

    @Test
    fun `a chat body that looks like JSON reaches handlers as the text that arrived`() = runTest {
        // Given - chat text org.json would rewrite if it parsed it: [ok] as ["ok"], {a:1} as {"a":1}
        stubInbound()
        val first = frame("f-1", message("m-1", TYPE_CHAT, "[ok]"))
        val second = frame("f-2", message("m-2", TYPE_CHAT, "{a:1}"))
        val manager = testManager()
        val bodies = mutableListOf<String>()
        manager.addMessageHandler(HANDLER_ID) { json -> bodies += JSONObject(json).optString("body") }

        // When
        manager.onInboundFrame(first)
        manager.onInboundFrame(second)
        advanceUntilIdle()

        // Then - exactly how IncomingChatMessageHandler reads them
        assertEquals(listOf("[ok]", "{a:1}"), bodies)
    }

    // sender authentication

    @Test
    fun `a proven sender reaches handlers as the document's from, with no proof fields in it`() = runTest {
        // Given - an authcrypt frame, as Navia 2.0.0 unpacks genuine traffic
        stubInbound()
        val receipt = frame("f-1", message("r-1", TYPE_DELIVERED, "{\"ids\":[\"m-1\"]}"))
        val manager = testManager()
        val documents = mutableListOf<JSONObject>()
        manager.addMessageHandler(HANDLER_ID) { json -> documents += JSONObject(json) }

        // When
        manager.onInboundFrame(receipt)
        advanceUntilIdle()

        // Then
        val document = documents.single()
        assertEquals(PEER_DID, document.getString("from"))
        for (field in listOf("authenticated", "anonymous_sender", "encrypted_from_kid", "sign_from")) {
            assertFalse("$field must not be in the handler document", document.has(field))
        }
    }

    @Test
    fun `a frame whose sender Navia cannot prove is ACKed by its delivery id and never reaches a handler`() = runTest {
        // Given - an anoncrypt frame, whose from is only the sender's own claim
        stubInbound()
        val receipt = unprovenFrame("f-1")
        val manager = testManager()
        val events = mutableListOf<String>()
        manager.addMessageHandler(HANDLER_ID) { json -> events += idOf(json) }

        // When
        manager.onInboundFrame(delivery("delivery-1", receipt))
        advanceUntilIdle()

        // Then
        assertEquals(emptyList<String>(), events)
        assertEquals(0, journalCount())
        assertEquals(listOf("delivery-1"), ackedIds())
    }

    @Test
    fun `an expired or not-yet-valid frame is ACKed by its delivery id, counted, and never reaches a handler`() = runTest {
        // Given - one frame Navia refuses as expired and one as created too far ahead
        stubInbound()
        unpackFailures["f-expired"] = DidCommException.Expired("Expired")
        unpackFailures["f-future"] = DidCommException.NotYetValid("Not yet valid")
        val manager = testManager()
        manager.markAuthenticatedForTest()
        val events = mutableListOf<String>()
        manager.addMessageHandler(HANDLER_ID) { json -> events += idOf(json) }

        // When
        manager.onInboundFrame(delivery("delivery-1", "f-expired"))
        manager.onInboundFrame(delivery("delivery-2", "f-future"))
        advanceUntilIdle()

        // Then - ACKed at once (redelivery changes nothing), counted for the clock, never handled
        assertEquals(emptyList<String>(), events)
        assertEquals(0, journalCount())
        assertEquals(listOf("delivery-1", "delivery-2"), ackedIds())
        assertEquals(2, manager.timeDroppedCount())
    }

    @Test
    fun `a frame refused by Navia for its sender or its time is never handed on, whatever it claims for itself`() = runTest {
        // Given - the three verdicts, each on a queued delivery of a type a handler would claim
        stubInbound()
        val manager = testManager()
        val seen = mutableListOf<String>()
        manager.addMessageHandler(HANDLER_ID) { json -> seen += json }
        unproven("g-1", DidCommException.SenderNotProven("Sender not proven"))
        unproven("g-2", DidCommException.Expired("Expired"))
        unproven("g-3", DidCommException.NotYetValid("Not yet valid"))
        manager.markAuthenticatedForTest()

        // When
        for (i in 1..3) manager.onInboundFrame(delivery("delivery-$i", "g-$i"))
        advanceUntilIdle()

        // Then
        assertEquals(emptyList<String>(), seen)
        assertEquals(listOf("delivery-1", "delivery-2", "delivery-3"), ackedIds())
    }

    @Test
    fun `a time verdict on a connection that has not authenticated is counted but never ACKed`() = runTest {
        // Given - a phone whose clock is days behind: the mediator's AUTH ACK (a direct frame)
        // fails as not yet valid, so the connection never authenticates, and the queue the
        // mediator hands over fails the same way
        stubInbound()
        unpackFailures["{\"protected\":\"eyJ\",\"ciphertext\":\"auth-ack\"}"] = DidCommException.NotYetValid("Not yet valid")
        unpackFailures["q-1"] = DidCommException.NotYetValid("Not yet valid")
        unpackFailures["q-2"] = DidCommException.Expired("Expired")
        val manager = testManager()
        val seen = mutableListOf<String>()
        manager.addMessageHandler(HANDLER_ID) { json -> seen += json }

        // When
        manager.onInboundFrame("{\"protected\":\"eyJ\",\"ciphertext\":\"auth-ack\"}")
        manager.onInboundFrame(delivery("delivery-1", "q-1"))
        manager.onInboundFrame(delivery("delivery-2", "q-2"))
        advanceUntilIdle()

        // Then - nothing is ACKed, so the mediator keeps the messages; all three are counted
        assertEquals(emptyList<String>(), seen)
        assertEquals(emptyList<String>(), ackedIds())
        assertEquals(3, manager.timeDroppedCount())
    }

    @Test
    fun `a delivery that fails on the clock is ACKed once the connection has authenticated`() = runTest {
        // Given - the same frame, on a connection whose AUTH ACK unpacked: the clock is within a
        // day of the mediator's, so a frame this far off is the frame's own fault
        stubInbound()
        unpackFailures["q-1"] = DidCommException.NotYetValid("Not yet valid")
        val manager = testManager()
        manager.markAuthenticatedForTest()

        // When
        manager.onInboundFrame(delivery("delivery-1", "q-1"))
        advanceUntilIdle()

        // Then
        assertEquals(listOf("delivery-1"), ackedIds())
    }

    // clock fault

    @Test
    fun `the mediator's own frame refused on the time check raises the clock fault at once, before any authentication`() = runTest {
        // Given - a phone whose clock is days behind: the AUTH ACK, a direct frame, fails not yet valid
        stubInbound()
        unpackFailures["auth-ack"] = DidCommException.NotYetValid("Not yet valid")
        val manager = testManager()
        assertFalse(manager.clockFault.value)

        // When
        manager.onInboundFrame("auth-ack")
        advanceUntilIdle()

        // Then
        assertTrue(manager.clockFault.value)
    }

    @Test
    fun `queued frames refused on the time check raise it only when several fail in a row on an authenticated connection`() = runTest {
        stubInbound()
        for (i in 1..3) unpackFailures["q-$i"] = if (i % 2 == 0) DidCommException.Expired("Expired") else DidCommException.NotYetValid("Not yet valid")
        val manager = testManager()
        manager.markAuthenticatedForTest()

        // When - one frame fewer than the run that says it
        for (i in 1 until AppConstants.WebSocket.CLOCK_FAULT_TIME_VERDICTS) manager.onInboundFrame(delivery("delivery-$i", "q-$i"))
        advanceUntilIdle()

        // Then - a sender's clock may be the reason
        assertFalse(manager.clockFault.value)

        // When - the run is complete
        manager.onInboundFrame(delivery("delivery-3", "q-3"))
        advanceUntilIdle()

        // Then
        assertTrue(manager.clockFault.value)
    }

    @Test
    fun `a queued frame that fails on the time check before the connection authenticates is not enough`() = runTest {
        stubInbound()
        for (i in 1..4) unpackFailures["q-$i"] = DidCommException.Expired("Expired")
        val manager = testManager()

        for (i in 1..4) manager.onInboundFrame(delivery("delivery-$i", "q-$i"))
        advanceUntilIdle()

        assertFalse(manager.clockFault.value)
    }

    @Test
    fun `a frame that unpacks lowers the clock fault and ends the run`() = runTest {
        // Given - the fault raised by the mediator's own frame
        stubInbound()
        unpackFailures["auth-ack"] = DidCommException.NotYetValid("Not yet valid")
        val manager = testManager()
        manager.onInboundFrame("auth-ack")
        advanceUntilIdle()
        assertTrue(manager.clockFault.value)

        // When - a frame passes
        manager.onInboundFrame(delivery("delivery-ok", frame("ok-1", message("m-1"))))
        advanceUntilIdle()

        // Then - the banner clears
        assertFalse(manager.clockFault.value)
    }

    @Test
    fun `a passing frame between two failures starts the run of failures afresh`() = runTest {
        stubInbound()
        for (i in 1..4) unpackFailures["q-$i"] = DidCommException.Expired("Expired")
        val manager = testManager()
        manager.markAuthenticatedForTest()

        manager.onInboundFrame(delivery("delivery-1", "q-1"))
        manager.onInboundFrame(delivery("delivery-2", "q-2"))
        advanceUntilIdle()
        manager.onInboundFrame(delivery("delivery-ok", frame("ok-1", message("m-1"))))
        advanceUntilIdle()
        manager.onInboundFrame(delivery("delivery-3", "q-3"))
        manager.onInboundFrame(delivery("delivery-4", "q-4"))
        advanceUntilIdle()

        assertFalse(manager.clockFault.value)
    }

    @Test
    fun `frames refused for their sender, or failing for another reason, do not count against the clock`() = runTest {
        stubInbound()
        for (i in 1..5) unproven("q-$i", DidCommException.SenderNotProven("Sender not proven"))
        val manager = testManager()
        manager.markAuthenticatedForTest()

        for (i in 1..5) manager.onInboundFrame(delivery("delivery-$i", "q-$i"))
        manager.onInboundFrame("auth-ack-garbage")
        advanceUntilIdle()

        assertFalse(manager.clockFault.value)
    }

    @Test
    fun `a disconnect clears the clock fault`() = runTest {
        stubInbound()
        unpackFailures["auth-ack"] = DidCommException.Expired("Expired")
        val manager = testManager()
        manager.onInboundFrame("auth-ack")
        advanceUntilIdle()
        assertTrue(manager.clockFault.value)

        manager.disconnect()

        assertFalse(manager.clockFault.value)
    }

    private fun unproven(payload: String, failure: Exception) {
        unpackFailures[payload] = failure
    }

    @Test
    fun `a raw frame that claims an authenticated sender is ACKed and never reaches a handler`() = runTest {
        // Given - a crafted object delivered as the mediator stores it: the sender's object with
        // delivery_id added, no JWE, a handler type, a sender and a self-declared proof
        stubInbound()
        val crafted = "{\"type\":\"$TYPE_GROUP_MEMBERS\",\"from\":\"$PEER_DID\",\"authenticated\":true," +
            "\"encrypted_from_kid\":\"$PEER_DID#key-1\",\"body\":{\"group_id\":\"g-1\",\"members\":[]}," +
            "\"delivery_id\":\"delivery-raw\"}"
        unpackFailures[crafted] = DidCommException.UnpackingException("Unpacking error: Malformed message: not a JWE")
        val manager = testManager()
        val seen = mutableListOf<String>()
        manager.addMessageHandler(HANDLER_ID) { json -> seen += json }

        // When
        manager.onInboundFrame(crafted)
        advanceUntilIdle()

        // Then - no handler saw it, and the delivery was ACKed
        assertEquals(emptyList<String>(), seen)
        assertEquals(listOf("delivery-raw"), ackedIds())
    }

    // disconnect and a closed Navia

    @Test
    fun `a frame queued before disconnect is neither unpacked, recorded, handled nor ACKed`() = runTest {
        // Given - a delivery the socket received just before the app lock ended the connection
        stubInbound()
        val manager = testManager()
        val events = mutableListOf<String>()
        manager.addMessageHandler(HANDLER_ID) { json -> events += idOf(json) }
        manager.onInboundFrame(delivery("delivery-1", frame("p-1", message("m-1"))))

        // When - disconnect() lands before the decode stage reaches the frame
        manager.disconnect()
        advanceUntilIdle()

        // Then - Navia is never asked, and nothing is recorded, handed out or ACKed, so the
        // mediator redelivers the message after login
        verify(naviaManager, never()).unpackIfOpen(any())
        assertEquals(0, journalCount())
        verify(naviaManager, never()).packDirectIfOpen(any(), any(), any())
        assertEquals(emptyList<String>(), events)
    }

    @Test
    fun `a message decoded before disconnect is neither recorded, handled nor ACKed`() = runTest {
        // Given - m-1's handler is held, so m-2 waits decoded in the dispatch queue
        stubInbound()
        val gate = CompletableDeferred<Unit>()
        val manager = testManager()
        val events = mutableListOf<String>()
        manager.addMessageHandler(HANDLER_ID) { json ->
            val id = idOf(json)
            events += id
            if (id == "m-1") gate.await()
        }
        manager.onInboundFrame(delivery("delivery-1", frame("p-1", message("m-1"))))
        manager.onInboundFrame(delivery("delivery-2", frame("p-2", message("m-2"))))
        runCurrent()
        verify(naviaManager, times(2)).unpackIfOpen(any())
        assertEquals(listOf("m-1"), events)

        // When - the app lock ends the connection, and m-1's handler returns afterwards
        manager.disconnect()
        gate.complete(Unit)
        advanceUntilIdle()

        // Then - only m-1 was recorded and handled, and neither delivery was ACKed
        assertEquals(listOf("m-1"), events)
        assertEquals(1, journalCount())
        verify(naviaManager, never()).packDirectIfOpen(any(), any(), any())
    }

    @Test
    fun `a message whose handlers are running when disconnect lands keeps its row but is not ACKed`() = runTest {
        // Given - m-1's handler is running
        stubInbound()
        val gate = CompletableDeferred<Unit>()
        val manager = testManager()
        val events = mutableListOf<String>()
        manager.addMessageHandler(HANDLER_ID) { json ->
            events += idOf(json)
            gate.await()
        }
        manager.onInboundFrame(delivery("delivery-1", frame("p-1", message("m-1"))))
        runCurrent()
        assertEquals(1, journalCount())

        // When - disconnect() lands, and the handler then returns
        manager.disconnect()
        gate.complete(Unit)
        advanceUntilIdle()

        // Then - the row stays, so the redelivery after login is de-duplicated, and no ACK is
        // packed for a connection that is gone
        assertEquals(listOf("m-1"), events)
        assertEquals(1, journalCount())
        verify(naviaManager, never()).packDirectIfOpen(any(), any(), any())
    }

    @Test
    fun `the redelivery of a message whose handlers were removed before disconnect reaches the handlers once they are registered again`() = runTest {
        // Given - m-1 queued on the live connection
        stubInbound()
        val payload = frame("p-1", message("m-1"))
        val manager = testManager()
        val events = mutableListOf<String>()
        val handler: suspend (String) -> Unit = { json -> events += idOf(json) }
        manager.addMessageHandler(HANDLER_ID, handler)
        manager.onInboundFrame(delivery("delivery-1", payload))

        // When - the session is torn down with the handlers removed before disconnect()
        manager.removeMessageHandler(HANDLER_ID)
        manager.disconnect()
        advanceUntilIdle()

        // ...and after login the handlers are back and the mediator redelivers m-1
        manager.addMessageHandler(HANDLER_ID, handler)
        manager.onInboundFrame(delivery("delivery-2", payload))
        advanceUntilIdle()

        // Then - the redelivery reached the handlers, was recorded once and ACKed by its own id
        assertEquals(listOf("m-1"), events)
        assertEquals(listOf("m-1"), journaledIds())
        assertEquals(listOf("delivery-2"), ackedIds())
    }

    @Test
    fun `a frame tagged with a generation retired by disconnect is dropped`() = runTest {
        // Given - disconnect() has retired the first connection
        stubInbound()
        val manager = testManager()
        val events = mutableListOf<String>()
        manager.addMessageHandler(HANDLER_ID) { json -> events += idOf(json) }
        manager.disconnect()

        // When - a frame of that connection reaches the pipeline afterwards
        manager.onInboundFrame(delivery("delivery-1", frame("p-1", message("m-1"))), generation = 0)
        advanceUntilIdle()

        // Then - it is dropped before the unpack
        verify(naviaManager, never()).unpackIfOpen(any())
        assertEquals(emptyList<String>(), events)

        // When - a frame of the current generation arrives
        manager.onInboundFrame(delivery("delivery-2", frame("p-2", message("m-2"))))
        advanceUntilIdle()

        // Then - it goes through as usual
        assertEquals(listOf("m-2"), events)
        assertEquals(listOf("delivery-2"), ackedIds())
    }

    @Test
    fun `a DatabaseException frame queued before disconnect neither probes the store nor counts`() = runTest {
        // Given - two deliveries of a frame that fails with a DatabaseException, queued when the
        // app lock ends the connection
        stubInbound()
        unpackFailures["database-1"] = DidCommException.DatabaseException("Database error: locked")
        val manager = testManager()
        val seen = mutableListOf<String>()
        manager.addMessageHandler(HANDLER_ID) { json -> seen += json }
        manager.onInboundFrame(delivery("delivery-1", "database-1"))
        manager.onInboundFrame(delivery("delivery-2", "database-1"))

        // When
        manager.disconnect()
        advanceUntilIdle()

        // Then - the store was never probed and nothing reached the handlers
        verify(naviaManager, never()).getIfOpen(any(), any())
        assertEquals(emptyList<String>(), seen)

        // When - after login the mediator redelivers it twice on the live connection
        manager.onInboundFrame(delivery("delivery-3", "database-1"))
        manager.onInboundFrame(delivery("delivery-4", "database-1"))
        advanceUntilIdle()

        // Then - the count started at the first live delivery, so two stay below the cap
        verify(naviaManager, never()).packDirectIfOpen(any(), any(), any())

        // When - the third live delivery fails the same way
        manager.onInboundFrame(delivery("delivery-5", "database-1"))
        advanceUntilIdle()

        // Then - it is the one ACKed
        assertEquals(listOf("delivery-5"), ackedIds())
    }

    @Test
    fun `a DatabaseException frame whose unpack outlasts disconnect never probes the store`() = runTest {
        // Given - a delivery whose unpack is still running when the app lock ends the connection,
        // and then fails with a DatabaseException
        stubInbound()
        val unpackGate = CompletableDeferred<Unit>()
        // The stubber form: stubInbound's answer would throw if the stubbing call ran it
        doSuspendableAnswer<UnpackedMessage> {
            unpackGate.await()
            throw DidCommException.DatabaseException("Database error: locked")
        }.whenever(naviaManager).unpackIfOpen(eq("database-1"))
        val manager = testManager()
        val seen = mutableListOf<String>()
        manager.addMessageHandler(HANDLER_ID) { json -> seen += json }
        manager.onInboundFrame(delivery("delivery-1", "database-1"))
        runCurrent()
        verify(naviaManager, times(1)).unpackIfOpen(any())

        // When
        manager.disconnect()
        unpackGate.complete(Unit)
        advanceUntilIdle()

        // Then - the retired frame is dropped before the store probe, and reaches no handler
        verify(naviaManager, never()).getIfOpen(any(), any())
        assertEquals(emptyList<String>(), seen)
        verify(naviaManager, never()).packDirectIfOpen(any(), any(), any())
    }

    @Test
    fun `a DatabaseException frame whose store probe outlasts disconnect is not counted`() = runTest {
        // Given - a frame that fails with a DatabaseException, and a store probe that is still
        // reading when the app lock ends the connection. Navia is still open, so the probe then
        // answers.
        stubInbound()
        unpackFailures["database-1"] = DidCommException.DatabaseException("Database error: locked")
        val probeGate = CompletableDeferred<Unit>()
        whenever(naviaManager.getIfOpen(any(), any())).doSuspendableAnswer {
            probeGate.await()
            ""
        }
        val manager = testManager()
        val seen = mutableListOf<String>()
        manager.addMessageHandler(HANDLER_ID) { json -> seen += json }
        manager.onInboundFrame(delivery("delivery-1", "database-1"))
        runCurrent()
        verify(naviaManager, times(1)).getIfOpen(any(), any())

        // When
        manager.disconnect()
        probeGate.complete(Unit)
        advanceUntilIdle()

        // Then - the retired frame reached no handler
        assertEquals(emptyList<String>(), seen)

        // When - after login the mediator redelivers it twice on the live connection
        manager.onInboundFrame(delivery("delivery-2", "database-1"))
        manager.onInboundFrame(delivery("delivery-3", "database-1"))
        advanceUntilIdle()

        // Then - the retired delivery was not counted, so two live failures stay below the cap
        verify(naviaManager, never()).packDirectIfOpen(any(), any(), any())

        // When - the third live delivery fails the same way
        manager.onInboundFrame(delivery("delivery-4", "database-1"))
        advanceUntilIdle()

        // Then - it is the one ACKed
        assertEquals(listOf("delivery-4"), ackedIds())
    }

    @Test
    fun `a non-DIDComm failure whose store probe outlasts disconnect is not counted`() = runTest {
        // Given - a frame that fails with an exception from outside Navia's error type, and a store
        // probe that is still reading when the app lock ends the connection. Navia is still open,
        // so the probe then answers.
        stubInbound()
        val cap = AppConstants.WebSocket.MAX_TRANSIENT_UNPACK_ATTEMPTS
        unpackFailures["runtime-1"] = RuntimeException("unexpected failure")
        val probeGate = CompletableDeferred<Unit>()
        whenever(naviaManager.getIfOpen(any(), any())).doSuspendableAnswer {
            probeGate.await()
            ""
        }
        val manager = testManager()
        val seen = mutableListOf<String>()
        manager.addMessageHandler(HANDLER_ID) { json -> seen += json }
        manager.onInboundFrame(delivery("delivery-retired", "runtime-1"))
        runCurrent()
        verify(naviaManager, times(1)).getIfOpen(any(), any())

        // When
        manager.disconnect()
        probeGate.complete(Unit)
        advanceUntilIdle()

        // Then - the retired frame reached no handler
        assertEquals(emptyList<String>(), seen)

        // When - after login the mediator redelivers it on the live connection until just before the cap
        (1 until cap).forEach { attempt -> manager.onInboundFrame(delivery("delivery-$attempt", "runtime-1")) }
        advanceUntilIdle()

        // Then - the retired delivery was not counted, so the live failures stay below the cap
        verify(naviaManager, never()).packDirectIfOpen(any(), any(), any())

        // When - the live delivery that reaches the cap fails the same way
        manager.onInboundFrame(delivery("delivery-$cap", "runtime-1"))
        advanceUntilIdle()

        // Then - it is the one ACKed
        assertEquals(listOf("delivery-$cap"), ackedIds())
    }

    @Test
    fun `an authenticated message with no handler registered is neither recorded nor ACKed`() = runTest {
        // Given - no handler is registered yet
        stubInbound()
        val payload = frame("p-1", message("m-1"))
        val manager = testManager()

        // When
        manager.onInboundFrame(delivery("delivery-1", payload))
        advanceUntilIdle()

        // Then - no row and no ACK, so the mediator redelivers it
        assertEquals(0, journalCount())
        verify(naviaManager, never()).packDirectIfOpen(any(), any(), any())

        // When - a handler is registered and the mediator redelivers it
        val events = mutableListOf<String>()
        manager.addMessageHandler(HANDLER_ID) { json -> events += idOf(json) }
        manager.onInboundFrame(delivery("delivery-2", payload))
        advanceUntilIdle()

        // Then - it reaches the handler, and only that delivery is recorded and ACKed
        assertEquals(listOf("m-1"), events)
        assertEquals(listOf("m-1"), journaledIds())
        assertEquals(listOf("delivery-2"), ackedIds())
    }

    @Test
    fun `a frame whose unpack finds Navia closed is not handed to the handlers as a raw frame`() = runTest {
        // Given - the app lock closed Navia, so the unpack fails without reopening it. Every check
        // below turns on the NaviaClosedException catch: without it the frame would go to the
        // handlers raw and be settled like any other failure, so with the probe stub answering it
        // would be probed, counted and ACKed on its third delivery.
        stubInbound()
        unpackFailures["closed-1"] = NaviaClosedException()
        val manager = testManager()
        val seen = mutableListOf<String>()
        manager.addMessageHandler(HANDLER_ID) { json -> seen += json }

        // When - the frame arrives three times
        (1..3).forEach { attempt -> manager.onInboundFrame(delivery("delivery-$attempt", "closed-1")) }
        advanceUntilIdle()

        // Then - no raw frame reached the handlers, the store was not probed, and nothing was
        // recorded or ACKed
        assertEquals(emptyList<String>(), seen)
        verify(naviaManager, never()).getIfOpen(any(), any())
        assertEquals(0, journalCount())
        verify(naviaManager, never()).packDirectIfOpen(any(), any(), any())

        // When - Navia is open again and the frame now fails with a DatabaseException twice
        unpackFailures["closed-1"] = DidCommException.DatabaseException("Database error: locked")
        manager.onInboundFrame(delivery("delivery-4", "closed-1"))
        manager.onInboundFrame(delivery("delivery-5", "closed-1"))
        advanceUntilIdle()

        // Then - the closed-Navia deliveries were not counted, so two failures stay below the cap
        verify(naviaManager, never()).packDirectIfOpen(any(), any(), any())
    }

    @Test
    fun `an ACK whose pack finds Navia closed is dropped without failing the pipeline`() = runTest {
        // Given - Navia is closed, so every ACK pack fails without reopening it
        stubInbound()
        whenever(naviaManager.packDirectIfOpen(any(), any(), any())).thenThrow(NaviaClosedException())
        val manager = testManager()
        val events = mutableListOf<String>()
        manager.addMessageHandler(HANDLER_ID) { json -> events += idOf(json) }

        // When
        manager.onInboundFrame(delivery("delivery-1", frame("p-1", message("m-1"))))
        manager.onInboundFrame(delivery("delivery-2", frame("p-2", message("m-2"))))
        advanceUntilIdle()

        // Then - both messages were handled, each ACK was tried once and dropped as closed, and no
        // ACK failure was reported
        assertEquals(listOf("m-1", "m-2"), events)
        verify(naviaManager, times(2)).packDirectIfOpen(any(), any(), any())
        val flowLogs = ShadowLog.getLogsForTag(FLOW_TAG)
        // Logger.d writes only in debug builds
        if (BuildConfig.DEBUG) {
            assertEquals(2, flowLogs.count { it.msg == "ACK dropped: Navia closed - the mediator redelivers" })
        }
        assertTrue(flowLogs.none { it.type == Log.ERROR })
    }

    // the background and the key gate

    @Test
    fun `a frame on a socket opened in the foreground is handled, recorded and ACKed while the app is in the background`() = runTest {
        // Given - decision B: only the redial of a lost socket waits for the foreground
        stubInbound()
        inForeground = false
        val manager = testManager()
        val handled = mutableListOf<String>()
        manager.addMessageHandler(HANDLER_ID) { json -> handled += idOf(json) }

        // When
        manager.onInboundFrame(delivery("delivery-1", "payload-1").also { unpacked["payload-1"] = message("m-1") })
        advanceUntilIdle()

        // Then
        assertEquals(listOf("m-1"), handled)
        assertEquals(1, journalCount())
        assertEquals(listOf("delivery-1"), ackedIds())
    }

    @Test
    fun `awaitInboundIdle returns at once while no message is in the handlers`() = runTest {
        // Given - a message that has been through its handlers
        stubInbound()
        val manager = testManager()
        manager.addMessageHandler(HANDLER_ID) { }
        manager.onInboundFrame(frame("f-1", message("m-1")))
        advanceUntilIdle()

        // When
        val idle = async { manager.awaitInboundIdle() }
        runCurrent()

        // Then
        assertTrue(idle.isCompleted)
    }

    @Test
    fun `awaitInboundIdle after disconnect waits for a message already past its retire check, and no later message of that connection reaches a handler`() = runTest {
        // Given - m-1 passed the retire check and is journaling its row, which
        // takes a while; m-2 is queued behind it
        stubInbound()
        val insertGate = CompletableDeferred<Unit>()
        journal.beforeAdmit = { insertGate.await() }
        val manager = testManager()
        val handled = mutableListOf<String>()
        manager.addMessageHandler(HANDLER_ID) { json -> handled += idOf(json) }
        manager.onInboundFrame(frame("f-1", message("m-1")))
        manager.onInboundFrame(frame("f-2", message("m-2")))
        runCurrent()
        assertEquals(emptyList<String>(), handled)

        // When - the socket goes down and the session close waits for the handlers
        manager.disconnect()
        val idle = async { manager.awaitInboundIdle() }
        runCurrent()

        // Then - the wait holds while m-1 has yet to reach its handlers
        assertFalse("the wait returned before m-1's handlers ran", idle.isCompleted)

        // When - the row is written
        insertGate.complete(Unit)
        runCurrent()

        // Then - the wait returned once m-1's handlers had run, and m-2 reached none and wrote no
        // row, for the mediator to redeliver
        assertTrue(idle.isCompleted)
        advanceUntilIdle()
        assertEquals(listOf("m-1"), handled)
        assertEquals(1, journalCount())
        assertEquals(emptyList<String>(), ackedIds())
    }

    @Test
    fun `a handler running at the session close finishes its Navia read on the store still open, and Navia is shut after it`() = runTest {
        // Given - the handler's store is a real NaviaManager on the session's key gate, opened in
        // the session, and a message whose handler is still running when the session closes
        stubInbound()
        val settings = Mockito.withSettings().defaultAnswer(Answer<Any?> { invocation -> answerNavia(invocation) })
        Mockito.mockConstruction(DidComInterface::class.java, settings).use { construction ->
            val handlerNavia = NaviaManager(AndroidAppDirs(RuntimeEnvironment.getApplication()), StandardTestDispatcher(testScheduler), keyGate, MediatorOriginConfig("https://mediator.example.org"))
            handlerNavia.initialize()
            val resume = CompletableDeferred<Unit>()
            val manager = testManager()
            val reads = mutableListOf<String>()
            manager.addMessageHandler(HANDLER_ID) { json ->
                if (idOf(json) == "m-1") {
                    resume.await()
                    reads += try {
                        handlerNavia.get(CATEGORY, "pending-record")
                    } catch (e: Exception) {
                        "failed: ${e.javaClass.simpleName}"
                    }
                }
            }
            manager.onInboundFrame(frame("f-1", message("m-1")))
            runCurrent()

            // When - the session closes the way AuthenticationStateManager's endSession does: the
            // gate shuts, the socket goes down, the close waits for the handlers, and Navia is shut
            keyGate.close()
            manager.disconnect()
            val close = launch {
                manager.awaitInboundIdle()
                handlerNavia.close()
            }
            runCurrent()

            // Then - Navia stays open while the handler runs
            assertTrue("Navia was shut under a running handler", handlerNavia.isInitialized())

            // When - the handler carries on
            resume.complete(Unit)
            advanceUntilIdle()

            // Then - its read came from the store the session had open, and Navia was shut after it,
            // with nothing opened again and nothing refused
            assertEquals(listOf(STORED_VALUE), reads)
            assertTrue(close.isCompleted)
            assertFalse(handlerNavia.isInitialized())
            assertEquals("a DidComInterface was constructed after the session's open", 1, construction.constructed().size)
            assertEquals(0, keyGate.refusalCount())
            assertTrue(ShadowLog.getLogsForTag(TAG).none { it.msg == KEY_GATE_WARNING })
        }
    }

    @Test
    fun `a handler that outlasts the session close's wait and then needs the shut Navia is refused, without a crash and with a warning`() = runTest {
        // Given - the handlers' store is a real NaviaManager on the session's key gate, and a
        // message whose handlers are still running when the session closes and keep running past
        // the close's wait for them, so Navia is shut by the time they ask for it
        stubInbound()
        Mockito.mockConstruction(DidComInterface::class.java).use { construction ->
            val handlerNavia = NaviaManager(AndroidAppDirs(RuntimeEnvironment.getApplication()), StandardTestDispatcher(testScheduler), keyGate, MediatorOriginConfig("https://mediator.example.org"))
            val resume = CompletableDeferred<Unit>()
            val manager = testManager()
            val handled = mutableListOf<String>()
            // One handler turns the failure into an error result, as NaviaRepositoryImpl does; the
            // other lets it escape.
            manager.addMessageHandler("repository") { json ->
                if (idOf(json) == "m-1") {
                    resume.await()
                    runCatching { handlerNavia.get(CATEGORY, "pending-record") }
                }
                handled += idOf(json)
            }
            manager.addMessageHandler("escaping") { json ->
                if (idOf(json) == "m-1") {
                    resume.await()
                    handlerNavia.get(CATEGORY, "pending-record")
                }
            }
            manager.onInboundFrame(frame("f-1", message("m-1")))
            runCurrent()
            assertEquals("m-1 was not journaled before its handlers ran", 1, journalCount())

            // When - the session closes: the gate shuts and the socket goes down, and once the
            // close has stopped waiting for them, the handlers carry on and ask Navia, which the
            // close has shut, for a record
            keyGate.close()
            manager.disconnect()
            resume.complete(Unit)
            runCurrent()

            // Then - Navia was not opened again, and the refusals were counted
            assertTrue("a DidComInterface was constructed", construction.constructed().isEmpty())
            assertFalse(handlerNavia.isInitialized())
            assertEquals(2, keyGate.refusalCount(KeyGate.Site.NAVIA_OPEN))
            assertEquals(0, keyGate.checkCount(KeyGate.Site.DATABASE_PASSPHRASE))

            // Then - the message is left incomplete, and says so in every build: its row stays
            // PENDING with the attempt given back, for the replay at the next session start, and
            // nothing was ACKed
            assertEquals(listOf("m-1"), handled)
            assertEquals(InboxState.PENDING.name, journalState("m-1"))
            assertEquals(0, journalAttempts("m-1"))
            val warnings = ShadowLog.getLogsForTag(TAG).filter { it.type == Log.WARN }.map { it.msg }
            assertTrue("no warning for the incomplete message: $warnings", KEY_GATE_WARNING in warnings)
            verify(naviaManager, never()).packDirectIfOpen(any(), any(), any())

            // When - the next frame arrives
            manager.onInboundFrame(frame("f-2", message("m-2")))
            advanceUntilIdle()

            // Then - the pipeline carried on
            assertEquals(listOf("m-1", "m-2"), handled)
            assertEquals(1, ShadowLog.getLogsForTag(TAG).count { it.msg == KEY_GATE_WARNING })
        }
    }

    @Test
    fun `a message whose handlers need no key after the session close draws no key gate warning`() = runTest {
        // Given
        stubInbound()
        val manager = testManager()
        manager.addMessageHandler(HANDLER_ID) { }
        keyGate.close()

        // When
        manager.onInboundFrame(frame("f-1", message("m-1")))
        advanceUntilIdle()

        // Then
        assertTrue(ShadowLog.getLogsForTag(TAG).none { it.msg == KEY_GATE_WARNING })
    }

    @Test
    fun `a key gate refusal other than a Navia open while the handlers run draws no warning`() = runTest {
        // Given - the database passphrase, asked for while the gate is closed
        stubInbound()
        val manager = testManager()
        manager.addMessageHandler(HANDLER_ID) { runCatching { keyGate.requireOpen(KeyGate.Site.DATABASE_PASSPHRASE) } }
        keyGate.close()

        // When
        manager.onInboundFrame(frame("f-1", message("m-1")))
        advanceUntilIdle()

        // Then - refused, and not taken for a Navia open the session close cut off
        assertEquals(1, keyGate.refusalCount(KeyGate.Site.DATABASE_PASSPHRASE))
        assertTrue(ShadowLog.getLogsForTag(TAG).none { it.msg == KEY_GATE_WARNING })
    }

    // the control lane

    /**
     * Holds the unpack of [payload] until the returned gate completes, then unpacks it to
     * [message]. The stubber form: stubInbound's answer would throw if the stubbing call ran it.
     */
    private suspend fun holdUnpack(payload: String, message: UnpackedMessage): CompletableDeferred<Unit> {
        val gate = CompletableDeferred<Unit>()
        doSuspendableAnswer {
            gate.await()
            message
        }.whenever(naviaManager).unpackIfOpen(eq(payload))
        return gate
    }

    @Test
    fun `a direct mediator ACK resolves its waiter while the decode stage is still unpacking a queued delivery ahead of it`() = runTest {
        // Given - a queued delivery whose unpack takes a while, as Navia's does under load
        stubInbound()
        val ackTracker = AckTracker()
        val manager = testManager(ackTracker)
        manager.addMessageHandler(HANDLER_ID) { }
        val unpackGate = holdUnpack("p-held", message("m-held"))
        manager.onInboundFrame(delivery("delivery-1", "p-held"))
        runCurrent()
        val waiter = ackTracker.register("auth-1")

        // When - the mediator's ACK arrives behind it
        manager.onInboundFrame(directFrame("ack-1", mediatorMessage("ack-1", TYPE_ACK, "{\"ids\":[\"auth-1\"]}")))
        runCurrent()

        // Then - it resolved its waiter without waiting for that unpack
        assertTrue("the ACK waited behind the queued delivery's unpack", waiter.isCompleted)
        assertFalse(unpackGate.isCompleted)

        unpackGate.complete(Unit)
        advanceUntilIdle()
        assertEquals(listOf("delivery-1"), ackedIds())
    }

    @Test
    fun `a direct mediator NACK resolves its control waiter with its code while deliveries are queued, and is never ACKed, recorded or handed out`() = runTest {
        // Given - a backlog of deliveries behind one whose unpack is held, and a pending control request
        stubInbound()
        val correlator = ControlCorrelator()
        val manager = testManager(controlCorrelator = correlator)
        val events = mutableListOf<String>()
        manager.addMessageHandler(HANDLER_ID) { json -> events += idOf(json) }
        val unpackGate = holdUnpack("p-held", message("m-held"))
        manager.onInboundFrame(delivery("delivery-1", "p-held"))
        (2..5).forEach { index -> manager.onInboundFrame(delivery("delivery-$index", frame("p-$index", message("m-$index")))) }
        runCurrent()
        val waiter = correlator.register(connectionId = 0, id = "req-1") ?: error("not registered")

        // When - the mediator NACKs the request
        val nack = mediatorMessage("nack-1", TYPE_NACK, "{\"ids\":[\"req-1\"],\"code\":\"rate_limited\",\"retry_after_s\":600}")
        manager.onInboundFrame(directFrame("nack-1", nack))
        runCurrent()

        // Then - the waiter has the code and the wait, ahead of the backlog
        assertEquals(ControlResult.Nacked(NackCode.RATE_LIMITED, 600), waiter.getCompleted())

        // And - the NACK is transport only: no handler, no row, and no ACK of its own
        unpackGate.complete(Unit)
        advanceUntilIdle()
        assertEquals(listOf("m-held", "m-2", "m-3", "m-4", "m-5"), events)
        assertEquals(listOf("m-held", "m-2", "m-3", "m-4", "m-5"), journaledIds())
        assertEquals((1..5).map { "delivery-$it" }, ackedIds())
    }

    @Test
    fun `a direct mediator content reply resolves its control waiter with its type and body, and is never ACKed, recorded or handed out`() = runTest {
        // Given - a delivery whose unpack is held, and a pending control request
        stubInbound()
        val correlator = ControlCorrelator()
        val manager = testManager(controlCorrelator = correlator)
        val events = mutableListOf<String>()
        manager.addMessageHandler(HANDLER_ID) { json -> events += idOf(json) }
        val unpackGate = holdUnpack("p-held", message("m-held"))
        manager.onInboundFrame(delivery("delivery-1", "p-held"))
        runCurrent()
        val waiter = correlator.register(connectionId = 0, id = "req-1") ?: error("not registered")

        // When - the mediator answers with a content reply naming it
        val body = "{\"request_id\":\"req-1\",\"token\":\"$GRANT_TOKEN\"}"
        manager.onInboundFrame(directFrame("grant-1", mediatorMessage("grant-1", TYPE_GRANT, body)))
        runCurrent()

        // Then
        assertEquals(ControlResult.Replied(TYPE_GRANT, body), waiter.getCompleted())
        unpackGate.complete(Unit)
        advanceUntilIdle()
        assertEquals(listOf("m-held"), events)
        assertEquals(1, journalCount())
        assertEquals(listOf("delivery-1"), ackedIds())
    }

    @Test
    fun `a NACK whose sender is not proven or is not the mediator leaves the waiter pending, with a fixed warning`() = runTest {
        // Given
        stubInbound()
        val correlator = ControlCorrelator()
        val manager = testManager(controlCorrelator = correlator)
        val waiter = correlator.register(connectionId = 0, id = "req-1") ?: error("not registered")
        val body = "{\"ids\":[\"req-1\"],\"code\":\"gone\"}"

        // When - an unproven NACK and a proven one from a peer's DID
        manager.onInboundFrame(unprovenDirectFrame("nack-unproven"))
        manager.onInboundFrame(directFrame("nack-peer", message("nack-2", TYPE_NACK, body, from = THROWAWAY_DID)))
        advanceUntilIdle()

        // Then - the waiter is untouched, neither is ACKed, and the warnings carry the id count only
        assertFalse(waiter.isCompleted)
        verify(naviaManager, never()).packDirectIfOpen(any(), any(), any())
        assertEquals(
            listOf("NACK ignored: sender is not the mediator (1 id(s))"),
            flowWarnings().map { it.msg },
        )
        assertTrue(ShadowLog.getLogs().none { THROWAWAY_DID in it.msg || "req-1" in it.msg })
    }

    @Test
    fun `a reply whose sender is not proven or is not the mediator leaves the waiter pending`() = runTest {
        // Given
        stubInbound()
        val correlator = ControlCorrelator()
        val manager = testManager(controlCorrelator = correlator)
        manager.addMessageHandler(HANDLER_ID) { }
        val waiter = correlator.register(connectionId = 0, id = "req-1") ?: error("not registered")
        val body = "{\"request_id\":\"req-1\"}"

        // When
        manager.onInboundFrame(unprovenDirectFrame("grant-unproven"))
        manager.onInboundFrame(directFrame("grant-peer", message("grant-2", TYPE_GRANT, body, from = THROWAWAY_DID)))
        advanceUntilIdle()

        // Then
        assertFalse(waiter.isCompleted)
        assertEquals(1, correlator.pendingCount)
    }

    @Test
    fun `an ACK naming a control waiter leaves it pending when it is queued, unproven or from another DID`() = runTest {
        // Given
        stubInbound()
        val correlator = ControlCorrelator()
        val manager = testManager(controlCorrelator = correlator)
        val waiter = correlator.register(connectionId = 0, id = "req-1") ?: error("not registered")
        val body = "{\"ids\":[\"req-1\"]}"

        // When
        manager.onInboundFrame(delivery("delivery-1", frame("p-queued", mediatorMessage("ack-1", TYPE_ACK, body))))
        manager.onInboundFrame(unprovenDirectFrame("ack-unproven"))
        manager.onInboundFrame(directFrame("ack-peer", message("ack-3", TYPE_ACK, body, from = THROWAWAY_DID)))
        advanceUntilIdle()

        // Then - only the queued one is ACKed, by its delivery id
        assertFalse(waiter.isCompleted)
        assertEquals(listOf("delivery-1"), ackedIds())
    }

    @Test
    fun `a NACK-typed queued delivery is ACKed by its delivery id only, with no waiter completed, no row and no handler`() = runTest {
        // Given - a NACK-typed frame a peer queued to us, proven and claiming to come from the mediator
        stubInbound()
        val correlator = ControlCorrelator()
        val manager = testManager(controlCorrelator = correlator)
        val events = mutableListOf<String>()
        manager.addMessageHandler(HANDLER_ID) { json -> events += idOf(json) }
        val waiter = correlator.register(connectionId = 0, id = "req-1") ?: error("not registered")
        val payload = frame("p-nack", message("nack-1", TYPE_NACK, "{\"ids\":[\"req-1\"],\"code\":\"invalid\"}", from = THROWAWAY_DID))

        // When - it is delivered, and delivered again
        manager.onInboundFrame(delivery("delivery-1", payload))
        manager.onInboundFrame(delivery("delivery-2", payload))
        advanceUntilIdle()

        // Then
        assertFalse(waiter.isCompleted)
        assertEquals(emptyList<String>(), events)
        assertEquals(0, journalCount())
        assertEquals(listOf("delivery-1", "delivery-2"), ackedIds())
        assertEquals(2, flowWarnings().count { it.msg == "NACK ignored: arrived as a queued delivery (1 id(s))" })
    }

    @Test
    fun `a reply-typed queued delivery from the mediator's DID resolves no waiter and is ACKed by its delivery id`() = runTest {
        // Given - a pending control request, and a content reply naming it that arrives as a queued
        // delivery, proven and from the mediator's DID
        stubInbound()
        val correlator = ControlCorrelator()
        val manager = testManager(controlCorrelator = correlator)
        val events = mutableListOf<String>()
        manager.addMessageHandler(HANDLER_ID) { json -> events += idOf(json) }
        val waiter = correlator.register(connectionId = 0, id = "req-1") ?: error("not registered")

        // When
        manager.onInboundFrame(delivery("delivery-1", frame("p-grant", mediatorMessage("grant-1", TYPE_GRANT, "{\"request_id\":\"req-1\"}"))))
        advanceUntilIdle()

        // Then - the waiter is untouched, and the frame went the way of any delivery of a type no
        // handler takes: handed out, recorded, and ACKed by its delivery id
        assertFalse(waiter.isCompleted)
        assertEquals(1, correlator.pendingCount)
        assertEquals(listOf("grant-1"), events)
        assertEquals(1, journalCount())
        assertEquals(listOf("delivery-1"), ackedIds())
    }

    @Test
    fun `a direct mediator frame of an unknown type that names no request is dropped, never ACKed, recorded or handed out`() = runTest {
        // Given
        stubInbound()
        val correlator = ControlCorrelator()
        val manager = testManager(controlCorrelator = correlator)
        val events = mutableListOf<String>()
        manager.addMessageHandler(HANDLER_ID) { json -> events += idOf(json) }
        val waiter = correlator.register(connectionId = 0, id = "req-1") ?: error("not registered")

        // When - one on the control lane, one on the main lane as a bare string
        manager.onInboundFrame(directFrame("odd-1", mediatorMessage("odd-1", "https://didcomm.org/navia/1.0/something-new", "{\"x\":1}")))
        manager.onInboundFrame(frame("odd-2-bare", mediatorMessage("odd-2", "https://didcomm.org/navia/1.0/something-new", "{}")))
        advanceUntilIdle()

        // Then
        assertEquals(emptyList<String>(), events)
        assertEquals(0, journalCount())
        verify(naviaManager, never()).packDirectIfOpen(any(), any(), any())
        assertFalse(waiter.isCompleted)
    }

    @Test
    fun `a direct frame from a peer still reaches the handlers through the control stage, and the session close waits for it`() = runTest {
        // Given - a peer's frame that arrives as a bare JWE object, whose handler is running
        stubInbound()
        val manager = testManager()
        val handlerGate = CompletableDeferred<Unit>()
        val events = mutableListOf<String>()
        manager.addMessageHandler(HANDLER_ID) { json ->
            events += idOf(json)
            handlerGate.await()
        }
        manager.onInboundFrame(directFrame("peer-1", message("m-peer")))
        runCurrent()
        assertEquals(listOf("m-peer"), events)

        // When - the socket goes down and the session close waits for the handlers
        manager.disconnect()
        val idle = async { manager.awaitInboundIdle() }
        runCurrent()

        // Then - the wait holds until that handler returns
        assertFalse(idle.isCompleted)
        handlerGate.complete(Unit)
        runCurrent()
        assertTrue(idle.isCompleted)
    }

    @Test
    fun `a control frame of a connection retired by disconnect is dropped before any unpack`() = runTest {
        // Given
        stubInbound()
        val correlator = ControlCorrelator()
        val manager = testManager(controlCorrelator = correlator)
        val waiter = correlator.register(connectionId = 0, id = "req-1") ?: error("not registered")
        manager.disconnect()

        // When - an answer of that connection reaches the pipeline afterwards
        manager.onInboundFrame(directFrame("ack-1", mediatorMessage("ack-1", TYPE_ACK, "{\"ids\":[\"req-1\"]}")), generation = 0)
        advanceUntilIdle()

        // Then
        verify(naviaManager, never()).unpackIfOpen(any())
        assertEquals(ControlResult.ConnectionLost, waiter.getCompleted())
    }

    @Test
    fun `a control frame that finds Navia closed completes no waiter and reaches no handler`() = runTest {
        // Given
        stubInbound()
        val correlator = ControlCorrelator()
        val manager = testManager(controlCorrelator = correlator)
        val events = mutableListOf<String>()
        manager.addMessageHandler(HANDLER_ID) { json -> events += json }
        val waiter = correlator.register(connectionId = 0, id = "req-1") ?: error("not registered")
        val closedFrame = "{\"protected\":\"eyJ\",\"ciphertext\":\"closed\"}"
        unpackFailures[closedFrame] = NaviaClosedException()

        // When
        manager.onInboundFrame(closedFrame)
        advanceUntilIdle()

        // Then
        assertFalse(waiter.isCompleted)
        assertEquals(emptyList<String>(), events)
        verify(naviaManager, never()).getIfOpen(any(), any())
    }

    @Test
    fun `the lock deadline check runs before a control frame is unpacked`() = runTest {
        // Given
        stubInbound()
        val payload = "{\"protected\":\"eyJ\",\"ciphertext\":\"ack-1\"}"
        doSuspendableAnswer {
            steps += "unpack"
            mediatorMessage("ack-1", TYPE_ACK, "{\"ids\":[]}")
        }.whenever(naviaManager).unpackIfOpen(eq(payload))
        val manager = testManager()

        // When
        manager.onInboundFrame(payload)
        advanceUntilIdle()

        // Then
        assertEquals(listOf("deadline check", "unpack"), steps.toList())
    }

    @Test
    fun `a queued delivery whose escaped key hides its delivery id from the lane classifier keeps its place on the main lane`() = runTest {
        // Given - a delivery whose unpack is held, and behind it a delivery whose delivery_id is
        // spelled with an escape, which the classifier does not read as the key
        stubInbound()
        val manager = testManager()
        val events = mutableListOf<String>()
        manager.addMessageHandler(HANDLER_ID) { json -> events += idOf(json) }
        val unpackGate = holdUnpack("p-held", message("m-held"))
        val escaped = "{\"delivery\\u005fid\":\"delivery-escaped\",\"protected\":\"eyJ\",\"ciphertext\":\"escaped\"}"
        frame(escaped, message("m-escaped"))
        manager.onInboundFrame(delivery("delivery-1", "p-held"))
        manager.onInboundFrame(escaped)
        runCurrent()

        // Then - it waits behind the delivery ahead of it
        assertEquals(emptyList<String>(), events)

        // When
        unpackGate.complete(Unit)
        advanceUntilIdle()

        // Then - in order, and ACKed by its delivery id
        assertEquals(listOf("m-held", "m-escaped"), events)
        assertEquals(listOf("delivery-1", "delivery-escaped"), ackedIds())
    }

    @Test
    fun `main-lane order and one handler at a time hold while direct ACKs interleave, under a real multi-threaded dispatcher`() {
        // Given - deliveries and direct mediator ACKs from one producer thread, on a real thread pool
        val total = 400
        runBlocking { stubInbound() }
        val ackTracker = AckTracker()
        val manager = manager(CoroutineScope(Dispatchers.Default + SupervisorJob()), ackTracker)
        val waiters = (0 until total step 10).map { index -> ackTracker.register("w$index") }
        val frames = (0 until total).flatMap { index ->
            val delivery = frame("f$index", message("m$index"))
            if (index % 10 == 0) {
                listOf(delivery, directFrame("ack-$index", mediatorMessage("ack-$index", TYPE_ACK, "{\"ids\":[\"w$index\"]}")))
            } else {
                listOf(delivery)
            }
        }
        val recorded = Collections.synchronizedList(mutableListOf<Int>())
        val inFlight = AtomicInteger(0)
        val maxInFlight = AtomicInteger(0)
        val allSeen = CompletableDeferred<Unit>()
        manager.addMessageHandler(HANDLER_ID) { json ->
            maxInFlight.accumulateAndGet(inFlight.incrementAndGet()) { a, b -> maxOf(a, b) }
            yield()
            if (Random.nextBoolean()) delay(Random.nextLong(0, 2))
            recorded += idOf(json).removePrefix("m").toInt()
            inFlight.decrementAndGet()
            if (recorded.size == total) allSeen.complete(Unit)
        }

        // When
        thread { frames.forEach(manager::onInboundFrame) }.join()
        runBlocking {
            withTimeout(10_000) {
                allSeen.await()
                waiters.forEach { it.await() }
            }
        }

        // Then - every handler in order, one at a time, and every ACK waiter resolved
        assertEquals((0 until total).toList(), recorded.toList())
        assertEquals(1, maxInFlight.get())
    }

    @Test
    fun `no log line carries a request id or a reply body`() = runTest {
        // Given
        stubInbound()
        val correlator = ControlCorrelator()
        val manager = testManager(controlCorrelator = correlator)
        correlator.register(connectionId = 0, id = "req-secret-1")
        correlator.register(connectionId = 0, id = "req-secret-2")

        // When - a NACK and a reply naming them, and a reply that names nothing pending
        manager.onInboundFrame(directFrame("nack-1", mediatorMessage("nack-1", TYPE_NACK, "{\"ids\":[\"req-secret-1\"],\"code\":\"stale_session\"}")))
        manager.onInboundFrame(directFrame("grant-1", mediatorMessage("grant-1", TYPE_GRANT, "{\"request_id\":\"req-secret-2\",\"token\":\"$GRANT_TOKEN\"}")))
        manager.onInboundFrame(directFrame("grant-2", mediatorMessage("grant-2", TYPE_GRANT, "{\"request_id\":\"req-secret-3\",\"token\":\"$GRANT_TOKEN\"}")))
        advanceUntilIdle()

        // Then
        val lines = ShadowLog.getLogs().map { it.msg }
        listOf("req-secret-1", "req-secret-2", "req-secret-3", GRANT_TOKEN).forEach { secret ->
            assertTrue("$secret reached the log: $lines", lines.none { secret in it })
        }
    }

    /**
     * The default answer of a constructed `DidComInterface` mock: [STORED_VALUE] for a `get`, Unit
     * for any other suspending call, and Mockito's defaults for the plain ones, `destroy` among them.
     */
    private fun answerNavia(invocation: InvocationOnMock): Any? = when {
        invocation.rawArguments.lastOrNull() !is Continuation<*> -> Mockito.RETURNS_DEFAULTS.answer(invocation)
        invocation.method.name == "get" -> STORED_VALUE
        else -> Unit
    }

    // the inbound budget

    @Test
    fun `the inbound budget is empty again once every frame has been dispatched`() = runTest {
        // Given
        stubInbound()
        val manager = testManager()
        manager.addMessageHandler(HANDLER_ID) {}

        // When - frames of every kind pass through the stages
        manager.onInboundFrame(frame("f-1", message("m-1")))
        manager.onInboundFrame(directFrame("d-1", mediatorMessage("d-1", TYPE_ACK, "{\"ids\":[\"x\"]}")))
        manager.onInboundFrame("not a frame at all")
        advanceUntilIdle()

        // Then - the decode and dispatch stages gave back every share
        assertEquals(0 to 0L, manager.inboundQueued())
        assertEquals(0, manager.inboundDroppedCount())
    }

    @Test
    fun `frames wait in the budget while a handler is busy, and leave it when the handler returns`() = runTest {
        // Given - the first message's handler is held
        stubInbound()
        val gate = CompletableDeferred<Unit>()
        val manager = testManager()
        manager.addMessageHandler(HANDLER_ID) { json -> if (idOf(json) == "m-1") gate.await() }
        val frames = (1..5).map { frame("f-$it", message("m-$it")) }

        // When
        frames.forEach { manager.onInboundFrame(it) }
        runCurrent()

        // Then - all five are still held, decoded or not
        assertEquals(5, manager.inboundQueued().first)
        assertEquals(frames.sumOf { it.length }.toLong(), manager.inboundQueued().second)

        // When
        gate.complete(Unit)
        advanceUntilIdle()

        // Then
        assertEquals(0 to 0L, manager.inboundQueued())
    }

    @Test
    fun `a burst past the frame limit is dropped for redelivery, the socket is closed, and what was admitted is still handled`() = runTest {
        // Given - the first handler is held, so nothing leaves the pipeline
        stubInbound()
        val gate = CompletableDeferred<Unit>()
        val manager = testManager()
        val handled = Collections.synchronizedList(mutableListOf<String>())
        manager.addMessageHandler(HANDLER_ID) { json ->
            val id = idOf(json)
            if (id == "m-1") gate.await()
            handled += id
        }
        val socket: okhttp3.WebSocket = mock()
        val limit = AppConstants.WebSocket.MAX_INBOUND_QUEUED_FRAMES
        val extra = 7

        // When - more frames arrive than the pipeline may hold
        (1..limit + extra).forEach { manager.onInboundFrame(frame("f-$it", message("m-$it")), socket = socket) }
        runCurrent()

        // Then - the pipeline holds the limit, and refused the rest, closing the socket each time
        assertEquals(limit, manager.inboundQueued().first)
        assertEquals(extra, manager.inboundDroppedCount())
        verify(socket, times(extra)).close(eq(WebSocketManager.CLOSE_OVERLOADED), any())

        // When - the handler returns
        gate.complete(Unit)
        advanceUntilIdle()

        // Then - exactly the admitted frames were handled, in order, and the budget is empty
        assertEquals((1..limit).map { "m-$it" }, handled.toList())
        assertEquals(0 to 0L, manager.inboundQueued())
        // ...and none of the dropped frames was ACKed, so the mediator redelivers them
        assertFalse(ackedIds().any { it in (limit + 1..limit + extra).map { n -> "m-$n" } })
    }

    @Test
    fun `a burst past the character limit is dropped, however few frames it is`() = runTest {
        // Given - the pipeline is not run, so every admitted frame stays held
        val manager = testManager()
        val socket: okhttp3.WebSocket = mock()
        val bigFrame = "x".repeat(1024 * 1024)
        val fit = AppConstants.WebSocket.MAX_INBOUND_QUEUED_CHARS / bigFrame.length

        // When
        repeat(fit + 2) { manager.onInboundFrame(bigFrame, socket = socket) }

        // Then
        assertEquals(fit, manager.inboundQueued().first)
        assertEquals(fit.toLong() * bigFrame.length, manager.inboundQueued().second)
        assertEquals(2, manager.inboundDroppedCount())
        verify(socket, times(2)).close(eq(WebSocketManager.CLOSE_OVERLOADED), any())
    }

    @Test
    fun `a dropped frame leaves the budget as it was, so the next frame is admitted once there is room`() = runTest {
        stubInbound()
        val manager = testManager()
        manager.addMessageHandler(HANDLER_ID) {}
        val bigFrame = "x".repeat(1024 * 1024)
        val fit = AppConstants.WebSocket.MAX_INBOUND_QUEUED_CHARS / bigFrame.length
        repeat(fit + 1) { manager.onInboundFrame(bigFrame) }
        assertEquals(1, manager.inboundDroppedCount())

        // When the stages have drained what was admitted
        advanceUntilIdle()
        assertEquals(0 to 0L, manager.inboundQueued())
        manager.onInboundFrame(frame("f-after", message("m-after")))

        // Then
        assertEquals(1, manager.inboundDroppedCount())
        assertEquals(1, manager.inboundQueued().first)
    }

    // deliveries of a whistle link

    /** A whistle link's origin: records the ACKs it was asked to write, and can be retired. */
    private class FakeOrigin(override val whistleDid: String = WHISTLE_DID, override val isMailbox: Boolean = false) : InboundOrigin {
        val acks = Collections.synchronizedList(mutableListOf<String>())

        @Volatile var retired = false
        override fun isRetired(): Boolean = retired
        override fun ack(target: String) {
            acks += target
        }
    }

    @Test
    fun `a call-lane delivery from a mailbox link reaches the call sink once, is ACKed on that link and writes no journal row`() = runTest {
        stubInbound()
        val origin = FakeOrigin(isMailbox = true)
        val handed = mutableListOf<Pair<String, InboundOrigin?>>()
        val manager = testManager(
            callSink = CallFrameSink { frame, from, ack ->
                handed += frame to from
                ack("delivery-c1")
            },
        )

        assertTrue(manager.offer("{\"delivery_id\":\"delivery-c1\",\"lane\":\"call\",\"json\":\"payload-c1\"}", origin))
        advanceUntilIdle()

        assertEquals(1, handed.size)
        assertTrue("The sink is told which link it came on", handed.single().second === origin)
        assertEquals(listOf("delivery-c1"), origin.acks)
        verify(naviaManager, never()).packDirectIfOpen(any(), any(), any())
        assertEquals(0, journalCount())
    }

    @Test
    fun `a call-lane delivery past the lock deadline is neither unpacked nor ACKed`() = runTest {
        stubInbound()
        deadlinePassed = true
        val origin = FakeOrigin(isMailbox = true)
        var handed = 0
        val manager = testManager(callSink = CallFrameSink { _, _, _ -> handed++ })

        assertTrue(manager.offer("{\"delivery_id\":\"delivery-c3\",\"lane\":\"call\",\"json\":\"payload-c3\"}", origin))
        advanceUntilIdle()

        assertEquals(0, handed)
        assertEquals(emptyList<String>(), origin.acks)
    }

    @Test
    fun `a call-lane delivery from a whistle link stays on the main lane and never reaches the call sink`() = runTest {
        stubInbound()
        unpacked["payload-c2"] = messageTo("c-2", listOf(WHISTLE_DID))
        val origin = FakeOrigin(isMailbox = false)
        var handed = 0
        val manager = testManager(callSink = CallFrameSink { _, _, _ -> handed++ })

        manager.offer("{\"delivery_id\":\"delivery-c2\",\"lane\":\"call\",\"json\":\"payload-c2\"}", origin)
        advanceUntilIdle()

        assertEquals(0, handed)
    }

    private fun messageTo(id: String, to: List<String>) = unpackedOf(id = id, msgType = TYPE_CHAT, body = "{}", from = PEER_DID, to = to)

    @Test
    fun `a delivery offered by a whistle link reaches the handlers and is ACKed on its link, not on the main socket`() = runTest {
        stubInbound()
        unpacked["payload-w1"] = messageTo("w-1", listOf(WHISTLE_DID))
        val origin = FakeOrigin()
        val manager = testManager()
        val seen = mutableListOf<String>()
        manager.addMessageHandler(HANDLER_ID) { json -> seen += idOf(json) }

        assertTrue(manager.offer(delivery("delivery-w1", "payload-w1"), origin))
        advanceUntilIdle()

        assertEquals(listOf("w-1"), seen)
        assertEquals("The ACK goes to the link, once, naming the delivery", listOf("delivery-w1"), origin.acks)
        verify(naviaManager, never()).packDirectIfOpen(any(), any(), any())
        assertEquals("The journal is the main pipeline's", listOf("w-1"), journaledIds())
    }

    @Test
    fun `a link's delivery is stamped by the clock of its own link`() = runTest {
        stubInbound()
        unpacked["payload-w1"] = messageTo("w-1", listOf(WHISTLE_DID))
        val receivedAt = System.currentTimeMillis() - 60_000L
        val origin = object : InboundOrigin by FakeOrigin() {
            override fun onDeviceClock(receivedAt: Long, now: Long) = receivedAt + 5_000L
        }
        val manager = testManager()
        val stamps = mutableListOf<Long>()
        manager.addMessageHandler(HANDLER_ID) { json -> stamps += JSONObject(json).getLong("received_at") }

        manager.offer("{\"delivery_id\":\"delivery-w1\",\"received_at\":$receivedAt,\"json\":\"payload-w1\"}", origin)
        advanceUntilIdle()

        assertEquals(listOf(receivedAt + 5_000L), stamps)
    }

    @Test
    fun `a handler is bound to the mailbox its frame came on, and to none for a frame of another link`() = runTest {
        stubInbound()
        unpacked["payload-m1"] = messageTo("m-1", listOf(WHISTLE_DID))
        unpacked["payload-m2"] = messageTo("m-2", listOf(WHISTLE_DID))
        val manager = testManager()
        val reaches = mutableListOf<String?>()
        manager.addMessageHandler(HANDLER_ID) { reaches += MailboxReach.current()!!.mailbox }

        manager.offer("{\"delivery_id\":\"delivery-m1\",\"json\":\"payload-m1\"}", FakeOrigin(isMailbox = true))
        manager.offer("{\"delivery_id\":\"delivery-m2\",\"json\":\"payload-m2\"}", FakeOrigin())
        advanceUntilIdle()

        assertEquals(listOf(WHISTLE_DID, null), reaches)
    }

    @Test
    fun `a delivery on a link that is addressed to another DID reaches no handler and is settled on its link`() = runTest {
        stubInbound()
        unpacked["payload-w2"] = messageTo("w-2", listOf(OWN_DID))
        val origin = FakeOrigin()
        val manager = testManager()
        val seen = mutableListOf<String>()
        manager.addMessageHandler(HANDLER_ID) { json -> seen += idOf(json) }

        manager.offer(delivery("delivery-w2", "payload-w2"), origin)
        advanceUntilIdle()

        assertTrue("No handler saw a delivery for another account", seen.isEmpty())
        assertEquals(listOf("delivery-w2"), origin.acks)
        verify(naviaManager, never()).packDirectIfOpen(any(), any(), any())
        assertEquals(0, journalCount())
    }

    @Test
    fun `a delivery on a link that is addressed to its DID and another one is settled without a handler`() = runTest {
        stubInbound()
        unpacked["payload-w3"] = messageTo("w-3", listOf(WHISTLE_DID, OWN_DID))
        val origin = FakeOrigin()
        val manager = testManager()
        val seen = mutableListOf<String>()
        manager.addMessageHandler(HANDLER_ID) { json -> seen += idOf(json) }

        manager.offer(delivery("delivery-w3", "payload-w3"), origin)
        advanceUntilIdle()

        assertTrue(seen.isEmpty())
        assertEquals(listOf("delivery-w3"), origin.acks)
    }

    @Test
    fun `a main-socket delivery addressed to a whistle DID reaches no handler and writes no journal row`() = runTest {
        stubInbound()
        whenever(naviaManager.isWhistleDidIfOpen(WHISTLE_DID)).thenReturn(true)
        val crossing = frame("crossing", messageTo("w-4", listOf(WHISTLE_DID)))
        val manager = testManager()
        val seen = mutableListOf<String>()
        manager.addMessageHandler(HANDLER_ID) { json -> seen += idOf(json) }

        manager.onInboundFrame(delivery("delivery-w4", crossing))
        advanceUntilIdle()

        assertTrue("No handler saw a whistle account's delivery from the main socket", seen.isEmpty())
        assertEquals(0, journalCount())
        // Settled like an unpackable frame: ACKed on the main socket by its delivery id, and nothing more
        assertEquals(listOf("delivery-w4"), ackedIds())
    }

    @Test
    fun `a delivery offered with an origin that is already retired gets no handler, no row and no ACK`() = runTest {
        stubInbound()
        unpacked["payload-w5"] = messageTo("w-5", listOf(WHISTLE_DID))
        val origin = FakeOrigin().also { it.retired = true }
        val manager = testManager()
        val seen = mutableListOf<String>()
        manager.addMessageHandler(HANDLER_ID) { json -> seen += idOf(json) }

        manager.offer(delivery("delivery-w5", "payload-w5"), origin)
        advanceUntilIdle()

        assertTrue(seen.isEmpty())
        assertTrue(origin.acks.isEmpty())
        assertEquals(0, journalCount())
        verify(naviaManager, never()).packDirectIfOpen(any(), any(), any())
    }

    @Test
    fun `an origin retired while its delivery waits behind a handler gets no ACK and its handlers do not run`() = runTest {
        stubInbound()
        unpacked["payload-first"] = messageTo("w-first", listOf(WHISTLE_DID))
        unpacked["payload-second"] = messageTo("w-second", listOf(WHISTLE_DID))
        val origin = FakeOrigin()
        val gate = CompletableDeferred<Unit>()
        val manager = testManager()
        val seen = mutableListOf<String>()
        manager.addMessageHandler(HANDLER_ID) { json ->
            seen += idOf(json)
            gate.await()
        }

        manager.offer(delivery("delivery-first", "payload-first"), origin)
        manager.offer(delivery("delivery-second", "payload-second"), origin)
        runCurrent()
        // The session ends while the first handler runs and the second delivery waits behind it
        origin.retired = true
        gate.complete(Unit)
        advanceUntilIdle()

        assertEquals("Only the first was in a handler when the origin was retired", listOf("w-first"), seen)
        assertFalse("delivery-second" in origin.acks)
        verify(naviaManager, never()).packDirectIfOpen(any(), any(), any())
    }

    @Test
    fun `a frame without a delivery id that a link offers is dropped before it is unpacked`() = runTest {
        stubInbound()
        val direct = directFrame("w6", messageTo("w-6", listOf(WHISTLE_DID)))
        val origin = FakeOrigin()
        val manager = testManager()
        val seen = mutableListOf<String>()
        manager.addMessageHandler(HANDLER_ID) { json -> seen += idOf(json) }

        manager.offer(direct, origin)
        advanceUntilIdle()

        verify(naviaManager, never()).unpackIfOpen(any())
        assertTrue(seen.isEmpty())
        assertTrue(origin.acks.isEmpty())
    }

    @Test
    fun `an ACK-typed delivery offered by a link completes no waiter of the main socket`() = runTest {
        stubInbound()
        val tracker = AckTracker()
        val waiter = tracker.register("pending-id")
        unpacked["payload-w7"] = unpackedOf(
            id = "w-7",
            msgType = TYPE_ACK,
            body = "{\"ids\":[\"pending-id\"]}",
            from = BuildConfig.FIXED_MEDIATOR_DID,
            to = listOf(WHISTLE_DID),
        )
        val origin = FakeOrigin()
        val manager = testManager(ackTracker = tracker)

        manager.offer(delivery("delivery-w7", "payload-w7"), origin)
        advanceUntilIdle()

        assertFalse("The main socket's waiter stays pending", waiter.isCompleted)
    }
}
