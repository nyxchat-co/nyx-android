package com.nyx.nyxchat.data.devices

import androidx.room.Room
import com.nyx.nyxchat.data.attachments.transfer.InlineTransactionRunner
import com.nyx.nyxchat.data.local.database.TestAppDatabase
import com.nyx.nyxchat.data.local.database.entity.OwnDeviceEntity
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
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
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
    }

    private lateinit var database: TestAppDatabase
    private val wire = RecordingWire()
    private var main = false
    private var maximum = false
    private val heard = mutableSetOf<String>()
    private var chat: String? = CHAT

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

    private val requests by lazy {
        val queue = OutboxSyncQueue(SyncOutbox(database.deviceDao(), DeviceDirectory(database.deviceDao()), RecordingStore(), wire) { 1L })
        RootRequests(RoomDeviceBook(database.deviceDao(), InlineTransactionRunner), queue, mock(), maximumMode { false }, mock(), FakeHistoryArrival()) { 0L }
    }

    private fun TestScope.introductions() = Introductions(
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
        { _, peer -> peer in heard },
        { _, _ -> chat },
        { requests },
        { maximum },
        backgroundScope,
    )

    private fun asks(): List<Ask> = wire.sent.flatMap { it.items }.filterIsInstance<SyncItem.Other>().mapNotNull(LinkItems::parseAsk)

    private fun answer(ask: Ask, error: String?) = requests.onAnswer(Answer(ask.id, error == null, JSONObject().apply { error?.let { put("error", it) } }))

    @Test
    fun `a pair that was heard from, our own, one of no chat, the main device and Maximum need no announcing`() = runTest {
        val introductions = introductions()
        assertTrue("a contact not heard from", !introductions.known(OURS, PEER))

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
    fun `done and unsupported make the chat known and are remembered until the lock, and any other answer does not`() = runTest {
        for ((error, known) in listOf(null to true, RootRequests.ERROR_UNSUPPORTED to true, "later" to false, RootRequests.ERROR_MAIN_ONLY to false)) {
            wire.sent.clear()
            val introductions = introductions()

            val ensured = async { introductions.ensure(CHAT) }
            runCurrent()
            assertEquals(CHAT, asks().single().args.getString("conv"))
            answer(asks().single(), error)

            assertEquals("$error", known, ensured.await())
            assertEquals("$error", known, introductions.known(OURS, PEER))
            introductions.onLocked()
            assertTrue("$error after the lock", !introductions.known(OURS, PEER))
        }
    }

    @Test
    fun `pairs of one chat share one ask, and each runs once the answer is there, however late`() = runTest {
        val introductions = introductions()
        val ran = mutableListOf<String>()

        introductions.introduce(OURS, PEER) { ran += PEER }
        introductions.introduce(OURS, OTHER_PEER) { ran += OTHER_PEER }
        introductions.introduce(OURS, PEER) { ran += PEER }
        runCurrent()
        assertEquals(1, asks().size)
        // The phone is closed: the wait runs out, and it answers hours later
        advanceTimeBy(RootRequests.TIMEOUT_MS + 1)
        assertTrue(ran.isEmpty())
        answer(asks().single(), null)
        runCurrent()

        assertEquals(listOf(PEER, OTHER_PEER), ran)
    }

    @Test
    fun `a lock drops what waited`() = runTest {
        val introductions = introductions()
        val ran = mutableListOf<String>()
        introductions.introduce(OURS, PEER) { ran += PEER }
        runCurrent()

        introductions.onLocked()
        answer(asks().single(), null)
        runCurrent()

        assertTrue(ran.isEmpty())
    }
}
