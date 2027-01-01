package com.nyx.nyxchat.data.devices

import androidx.room.Room
import com.nyx.nyxchat.data.attachments.transfer.InlineTransactionRunner
import com.nyx.nyxchat.data.local.database.TestAppDatabase
import com.nyx.nyxchat.data.local.database.entity.OwnDeviceEntity
import com.nyx.nyxchat.data.local.database.entity.RatchetPeerEntity
import com.nyx.nyxchat.data.local.database.entity.RatchetSessionEntity
import com.nyx.nyxchat.data.sync.RecordingStore
import com.nyx.nyxchat.data.sync.RecordingWire
import com.nyx.nyxchat.data.sync.SyncOutbox
import com.nyx.nyxchat.domain.devices.Answer
import com.nyx.nyxchat.domain.devices.Ask
import com.nyx.nyxchat.domain.devices.FakeHistoryArrival
import com.nyx.nyxchat.domain.devices.LinkItems
import com.nyx.nyxchat.domain.devices.RootRequests
import com.nyx.nyxchat.domain.devices.maximumMode
import com.nyx.nyxchat.domain.sync.SyncItem
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.doSuspendableAnswer
import org.mockito.kotlin.mock
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.concurrent.Executor

/** When a contact can know a linked device, and how it asks the main device to tell them (protocol 7.6, 7.7). */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class IntroductionsTest {

    private companion object {
        const val OUR_ROOT = "did:peer:our-root"
        const val OURS = "did:peer:our-device-did"
        const val PEER = "did:peer:peer-root"
        const val PEERS_DEVICE = "did:peer:peer-device"
        const val OTHER_PEER = "did:peer:other-member"
        const val CHAT = "group-1"
        val PAUSE = Introductions.FIRST_PAUSE_MS
    }

    private lateinit var database: TestAppDatabase
    private val wire = RecordingWire()
    private var main = false
    private var maximum = false
    private val heard = mutableSetOf<String>()
    private var chat: String? = CHAT
    private val reread = mutableListOf<String>()
    private val ran = mutableListOf<String>()
    private var elapsed = 0L
    private var open = true
    private var mailbox = false
    private lateinit var made: Introductions

    @Before
    fun setUp() = runTest {
        val direct = Executor { it.run() }
        database = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), TestAppDatabase::class.java)
            .allowMainThreadQueries()
            .setQueryExecutor(direct)
            .setTransactionExecutor(direct)
            .build()
        database.deviceDao().putOwnDevice(OwnDeviceEntity("d-main", "Phone", "android", main = true, linkOurDid = "did:peer:l1", linkPeerDid = "did:peer:l2"))
    }

    @After
    fun tearDown() {
        database.close()
    }

    private lateinit var requests: RootRequests

    private fun TestScope.introductions(asking: RootRequests? = null): Introductions {
        val queue = OutboxSyncQueue(SyncOutbox(database.deviceDao(), DeviceDirectory(database.deviceDao()), RecordingStore(), wire) { 1L })
        requests = RootRequests(RoomDeviceBook(database.deviceDao(), InlineTransactionRunner), queue, mock(), maximumMode { false }, mock(), FakeHistoryArrival(), backgroundScope, late = dagger.Lazy { made }) { elapsed }
        made = Introductions(
            { main },
            { did ->
                if (did == OURS) {
                    OUR_ROOT
                } else if (did == PEERS_DEVICE) {
                    PEER
                } else {
                    did
                }
            },
            { root -> if (root == OUR_ROOT) OURS else root },
            { _, peer -> peer in heard },
            { _, _ -> chat },
            { asking ?: requests },
            { maximum },
            { reread += it },
            backgroundScope,
            { open },
            { mailbox && it == OURS },
        )
        return made
    }

    private fun asks(): List<Ask> = wire.sent.flatMap { it.items }.filterIsInstance<SyncItem.Other>().mapNotNull(LinkItems::parseAsk)

    private fun answer(ask: Ask, error: String? = null, vararg owed: String) = requests.onAnswer(
        Answer(
            ask.id,
            error == null,
            JSONObject().apply {
                error?.let { put("error", it) }
                if (owed.isNotEmpty()) put("owed", JSONArray(owed.toList()))
            },
        ),
    )

    private fun Introductions.waitFor(peer: String) = introduce(OURS, peer) { ran += peer }

    @Test
    fun `a pair that was heard from, our own, one of no chat, the main device and Maximum need no announcing`() = runTest {
        val introductions = introductions()
        assertFalse("a contact not heard from", introductions.known(OURS, PEER))

        for ((case, set) in listOf<Pair<String, () -> Unit>>(
            "heard" to { heard += PEER },
            "no chat" to { chat = null },
            "main device" to { main = true },
            "Maximum" to { maximum = true },
        )) {
            heard.clear()
            chat = CHAT
            main = false
            maximum = false
            set()

            assertTrue(case, introductions.known(OURS, PEER))
        }
        main = false
        maximum = false
        heard += PEER
        assertTrue("a device of a contact heard from", introductions.known(OURS, PEERS_DEVICE))
        assertTrue("our own root", introductions.known(OURS, OUR_ROOT))
        assertTrue(asks().isEmpty())

        main = true
        assertTrue(introductions.ensure(CHAT))
        maximum = true
        main = false
        assertTrue(introductions.ensure(CHAT))
        assertTrue("nothing is asked where nothing waits", asks().isEmpty())
    }

    @Test
    fun `below Maximum a chat on a mailbox is never asked for, by a call, a message or a connect`() = runTest {
        val introductions = introductions()
        mailbox = true

        assertFalse("a call", introductions.ensureFrom(OURS, CHAT, 100))
        introductions.waitFor(PEER)
        introductions.resume(OURS, PEER) { ran += PEER }
        runCurrent()

        assertTrue(asks().isEmpty())
        assertTrue(ran.isEmpty())

        maximum = true
        assertTrue("at Maximum nothing waits for an ask", introductions.ensureFrom(OURS, CHAT, 100))
        maximum = false
        mailbox = false
        val ensured = async { introductions.ensureFrom(OURS, CHAT, 100) }
        runCurrent()
        answer(asks().single())
        assertTrue(ensured.await())
    }

    @Test
    fun `an answer makes known every contact whose own DID it does not name as owed, and done and unsupported alone make any`() = runTest {
        // The error, whom the answer names as owed, whether PEER and OTHER_PEER are known after
        for ((error, owed, known) in listOf(
            Triple(null, emptyList<String>(), true to true),
            Triple(null, listOf(PEER), false to true),
            // The phone of that contact has the list, and its computer learns it from the phone
            Triple(null, listOf(PEERS_DEVICE), true to true),
            Triple(null, listOf(PEERS_DEVICE, OTHER_PEER), true to false),
            Triple(RootRequests.ERROR_UNSUPPORTED, emptyList(), true to true),
            Triple(RootRequests.ERROR_MAIN_ONLY, emptyList(), false to false),
            Triple(RootRequests.ERROR_STALE, emptyList(), false to false),
            Triple(RootRequests.ERROR_FAILED, emptyList(), false to false),
        )) {
            wire.sent.clear()
            val introductions = introductions()

            val ensured = async { introductions.ensure(CHAT) }
            runCurrent()
            assertEquals(CHAT, asks().single().args.getString("conv"))
            answer(asks().single(), error, *owed.toTypedArray())

            assertEquals("$error $owed", known.first && known.second, ensured.await())
            assertEquals("$error $owed", known, introductions.known(OURS, PEER) to introductions.known(OURS, OTHER_PEER))
            introductions.onLocked()
            assertFalse("$error after the lock", introductions.known(OURS, OTHER_PEER))
        }
    }

    @Test
    fun `pairs of one chat share one ask, and each runs once the answer is there, however late`() = runTest {
        val introductions = introductions()

        introductions.waitFor(PEER)
        introductions.waitFor(OTHER_PEER)
        introductions.waitFor(PEER)
        runCurrent()
        assertEquals(1, asks().size)
        // The phone is closed: the wait runs out, and it answers hours later
        advanceTimeBy(RootRequests.TIMEOUT_MS + 1)
        assertTrue(ran.isEmpty())
        answer(asks().single())
        runCurrent()

        assertEquals(listOf(PEER, OTHER_PEER), ran)
        assertEquals("what waits in the chat is read again", listOf(CHAT), reread)
    }

    @Test
    fun `a contact still owed its list holds up no other, and is asked for again after a pause that grows`() = runTest {
        val introductions = introductions()
        introductions.waitFor(PEER)
        introductions.waitFor(OTHER_PEER)
        runCurrent()

        answer(asks().last(), owed = arrayOf(PEER))
        runCurrent()
        assertEquals(listOf(OTHER_PEER), ran)

        for ((asked, pause) in listOf(2 to PAUSE, 3 to 2 * PAUSE, 4 to 4 * PAUSE)) {
            advanceTimeBy(pause - 1)
            runCurrent()
            assertEquals("before $pause ms", asked - 1, asks().size)
            advanceTimeBy(2)
            runCurrent()
            assertEquals("after $pause ms", asked, asks().size)
            answer(asks().last(), owed = arrayOf(PEER))
            runCurrent()
        }
        advanceTimeBy(8 * PAUSE + 2)
        answer(asks().last())
        runCurrent()

        assertEquals(listOf(OTHER_PEER, PEER), ran)
    }

    @Test
    fun `a stale answer to an ask that lay long is asked again at once, and to a young one after the pause`() = runTest {
        val introductions = introductions()
        introductions.waitFor(PEER)
        runCurrent()

        // Phones open for a moment: each ask is old by the time it is answered, however many there were
        repeat(3) { round ->
            advanceTimeBy(RootRequests.TIMEOUT_MS + 1)
            elapsed += 11 * 60_000L
            answer(asks().last(), RootRequests.ERROR_STALE)
            runCurrent()
            assertEquals("round $round", round + 2, asks().size)
        }
        // A young ask refused so: the clocks differ, and no ask follows at once
        answer(asks().last(), RootRequests.ERROR_STALE)
        runCurrent()
        assertEquals(4, asks().size)
        advanceTimeBy(Introductions.LAST_PAUSE_MS)
        runCurrent()
        assertEquals(5, asks().size)
        answer(asks().last())
        runCurrent()

        assertEquals(listOf(PEER), ran)
    }

    @Test
    fun `an ask that gets no answer is made again after a pause that grows`() = runTest {
        var made = 0
        val silent: RootRequests = mock { onBlocking { askOnce(any(), any(), any(), any(), anyOrNull()) } doSuspendableAnswer { RootRequests.Reply.TimedOut.also { made++ } } }
        introductions(silent).waitFor(PEER)
        runCurrent()
        assertEquals(1, made)

        for ((asked, pause) in listOf(2 to PAUSE, 3 to 2 * PAUSE, 4 to 4 * PAUSE)) {
            advanceTimeBy(pause - 1)
            runCurrent()
            assertEquals("before $pause ms", asked - 1, made)
            advanceTimeBy(1)
            runCurrent()
            assertEquals("after $pause ms", asked, made)
        }
        assertTrue(ran.isEmpty())
    }

    @Test
    fun `a connect resumes no pair of no chat, as of a member who left, but our own account's`() = runTest {
        val introductions = introductions()
        chat = null

        introductions.resume(OURS, PEER) { ran += PEER }
        introductions.resume(OURS, OUR_ROOT) { ran += OUR_ROOT }
        runCurrent()

        assertEquals(listOf(OUR_ROOT), ran)
        assertTrue(asks().isEmpty())
    }

    @Test
    fun `a lock keeps nothing, and the pair that the next connect brings back asks with a new ask`() = runTest {
        val introductions = introductions()
        introductions.waitFor(PEER)
        runCurrent()
        val before = asks().single()

        introductions.onLocked()
        requests.onLocked()
        // The answer to the ask of before the lock records nothing and runs nothing
        answer(before)
        runCurrent()
        assertTrue(ran.isEmpty())
        assertFalse(introductions.known(OURS, PEER))

        introductions.resume(OURS, PEER) { ran += PEER }
        runCurrent()
        assertEquals(2, asks().size)
        answer(asks().last())
        runCurrent()

        assertEquals(listOf(PEER), ran)
    }

    @Test
    fun `an answer that names its chat counts after a lock, in an open session and from the main device alone`() = runTest {
        val introductions = introductions()
        introductions.waitFor(PEER)
        runCurrent()
        val ask = asks().single()
        introductions.onLocked()
        requests.onLocked()
        val done = Answer(ask.id, true, JSONObject().put("announced", CHAT).put("owed", JSONArray().put(OTHER_PEER)))

        requests.onAnswer(done, fromMain = false)
        runCurrent()
        assertFalse("from a device that is not the main one", introductions.known(OURS, PEER))

        open = false
        requests.onAnswer(done, fromMain = true)
        runCurrent()
        assertFalse("with no open session", introductions.known(OURS, PEER))

        open = true
        requests.onAnswer(Answer(ask.id, true, JSONObject()), fromMain = true)
        runCurrent()
        assertFalse("one that names no chat", introductions.known(OURS, PEER))

        requests.onAnswer(done, fromMain = true)
        runCurrent()
        assertTrue(introductions.known(OURS, PEER))
        assertFalse(introductions.known(OURS, OTHER_PEER))
        assertEquals(1, asks().size)
    }

    @Test
    fun `an answer that was on its way at the lock records nothing`() = runTest {
        val introductions = introductions()
        introductions.waitFor(PEER)
        runCurrent()
        advanceTimeBy(RootRequests.TIMEOUT_MS + 1)
        runCurrent()

        // Taken by the requests, and not yet read here when the lock comes
        answer(asks().single())
        introductions.onLocked()
        runCurrent()

        assertFalse(introductions.known(OURS, PEER))
        assertTrue(reread.isEmpty())
    }

    @Test
    fun `a pair a connect brings back runs at once once the level is Maximum, and the main device resumes none`() = runTest {
        val introductions = introductions()
        introductions.waitFor(PEER)
        runCurrent()
        answer(asks().single(), RootRequests.ERROR_MAIN_ONLY)
        runCurrent()
        assertTrue(ran.isEmpty())

        maximum = true
        introductions.resume(OURS, PEER) { ran += PEER }

        assertEquals(listOf(PEER), ran)
        assertEquals(1, asks().size)
        main = true
        introductions.resume(OURS, PEER) { ran += "main" }
        runCurrent()
        assertEquals(listOf(PEER), ran)
    }

    @Test
    fun `a pair is heard once a frame or an init of theirs opened, and not by a session only made to send`() = runTest {
        val dao = database.ratchetDao()
        dao.putSession(RatchetSessionEntity("s1", OURS, PEER, ByteArray(1), createdAt = 1, lastRxAt = 0))
        dao.putPeer(RatchetPeerEntity(OURS, PEER, peerIk = null, lastInitTime = 0, initSentAt = 5))
        assertFalse(dao.heardFrom(OURS, PEER))

        dao.updateSessionAfterReceive("s1", ByteArray(1), 7)
        assertTrue("a frame opened", dao.heardFrom(OURS, PEER))

        // Their init replaces the session with one that has opened nothing yet
        dao.deleteSessionsOf(OURS, PEER)
        dao.putPeer(RatchetPeerEntity(OURS, PEER, peerIk = null, lastInitTime = 9, initSentAt = 5))
        assertTrue("an init was taken", dao.heardFrom(OURS, PEER))
        assertFalse(dao.heardFrom(OURS, OTHER_PEER))
    }
}
