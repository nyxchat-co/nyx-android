package com.nyx.nyxchat.data.sync

import androidx.room.Room
import com.nyx.nyxchat.data.devices.DeviceDirectory
import com.nyx.nyxchat.data.local.database.TestAppDatabase
import com.nyx.nyxchat.data.local.database.entity.ConversationEntity
import com.nyx.nyxchat.data.local.database.entity.DeviceEntity
import com.nyx.nyxchat.data.local.database.entity.MailboxEntity
import com.nyx.nyxchat.data.local.database.entity.MessageEntity
import com.nyx.nyxchat.data.local.database.entity.MessageTombstoneEntity
import com.nyx.nyxchat.data.local.database.entity.OwnDeviceEntity
import com.nyx.nyxchat.data.local.database.entity.SyncOutboxEntity
import com.nyx.nyxchat.domain.control.MessageDeleteCodec
import com.nyx.nyxchat.domain.control.MessageEditCodec
import com.nyx.nyxchat.domain.control.ReactionCodec
import com.nyx.nyxchat.domain.control.usecase.FlushControlOutboxUseCase
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.model.DidCommTypes
import com.nyx.nyxchat.domain.model.MessageStatus
import com.nyx.nyxchat.domain.model.MessageType
import com.nyx.nyxchat.domain.repository.ControlFlushSummary
import com.nyx.nyxchat.domain.repository.ControlOutboxRepository
import com.nyx.nyxchat.domain.sync.SyncItem
import com.nyx.nyxchat.domain.sync.SyncWire
import com.nyx.nyxchat.domain.whistle.MailboxHold
import kotlinx.coroutines.test.runTest
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.concurrent.Executor

/** What the main device keeps at Maximum for a linked device that has no DID in a chat yet: how much of it, for how long, and when it leaves. */
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class LinkedBacklogTest {

    private companion object {
        const val NOW = 1_800_000_000_000L
        const val DAY = 24L * 60 * 60 * 1000
        const val PEER = "did:peer:peer"
        const val OTHER = "did:peer:other"
        const val DEVICE = "did:mb:device1"
        const val TEXT = DidCommTypes.CHAT_MESSAGE
        const val DELETE = MessageDeleteCodec.TYPE_MESSAGE_DELETE
    }

    private var maximum = true
    private val pairs = mutableMapOf<String, Pair<String, String>>()
    private val routes = object : SyncRoutes {
        override fun perConversation() = maximum
        override suspend fun pairOf(device: OwnDeviceEntity, conversationId: String) = pairs[conversationId]
        override suspend fun conversationOf(from: String, to: String): String? = null
    }

    private lateinit var database: TestAppDatabase
    private lateinit var outbox: SyncOutbox
    private val wire = RecordingWire()
    private var now = NOW

    @Before
    fun setUp() = runTest {
        val direct = Executor { it.run() }
        database = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), TestAppDatabase::class.java)
            .allowMainThreadQueries()
            .setQueryExecutor(direct)
            .setTransactionExecutor(direct)
            .build()
        database.deviceDao().putOwnDevice(OwnDeviceEntity("d1", "Laptop", "desktop", main = false, linkOurDid = "did:peer:link-ours", linkPeerDid = "did:peer:link-theirs"))
        for (chat in listOf("c1", "c2")) database.conversationDao().insertConversation(ConversationEntity(id = chat, displayName = null, participants = "[]", timestamp = 0, type = ConversationType.DIRECT.name, status = ConversationStatus.ACTIVE.name))
        outbox = SyncOutbox(database.deviceDao(), DeviceDirectory(database.deviceDao()), RecordingStore(), wire, routes, mailboxes = MailboxHold { it.startsWith("did:mb:") }) { now }
    }

    @After
    fun tearDown() {
        database.close()
    }

    private fun inner(id: String, type: String = TEXT, body: String = "hello") = JSONObject().put("id", id).put("type", type).put("body", body).toString()

    private fun naming(vararg ids: String) = JSONObject().put("ids", JSONArray(ids.toList())).toString()

    private suspend fun relay(id: String, type: String = TEXT, body: String = "hello", conv: String = "c1", from: String = PEER, tookAway: Boolean = false) = outbox.relay(conv, from, now, inner(id, type, body), database.deviceDao().ownDevices(), tookAway)

    /** A row as the queue holds it, without the work of queuing it. */
    private suspend fun seed(item: SyncItem, queuedAt: Long = now) = database.deviceDao().enqueueSync(SyncOutboxEntity(ownDeviceId = "d1", item = SyncWire.encode(item).toString(), queuedAt = queuedAt))

    private fun recv(id: String, type: String = TEXT, body: String = "hello", conv: String = "c1", from: String = PEER) = SyncItem.Recv(conv, from, NOW, inner(id, type, body))

    private fun sent(id: String, type: String = TEXT, conv: String = "c1", body: String = "hello") = SyncItem.Sent(conv, inner(id, type, body))

    private suspend fun rows() = database.deviceDao().syncItemsOf("d1").map { JSONObject(it.item) }

    /** The inner ids queued, those of a chat when [conv] is given. */
    private suspend fun queued(conv: String? = null) = rows().filter { conv == null || it.getString("conv") == conv }.map { it.getJSONObject("inner").getString("id") }

    @Test
    fun `a session with our device on a chat's mailbox sends what waits for that mailbox, and a peer's does not`() = runTest {
        database.deviceDao().putDevice(DeviceEntity(DEVICE, "did:mb:ours1", ByteArray(32), ownerDeviceId = "d1"))
        pairs["c1"] = "did:mb:ours1" to DEVICE
        pairs["c2"] = "did:mb:ours2" to "did:mb:device2"
        relay("m1")
        relay("m2", conv = "c2")

        // As the ratchet reports a new session on a mailbox
        val controls: ControlOutboxRepository = mock { onBlocking { flushSession(any(), any()) } doReturn ControlFlushSummary(0, 0, 0) }
        val flush = FlushControlOutboxUseCase(controls, { outbox })
        flush.sessionOnMailbox("did:mb:ours1" to PEER)
        assertTrue(wire.sent.isEmpty())

        flush.sessionOnMailbox("did:mb:ours1" to DEVICE)

        assertEquals(listOf(Triple("did:mb:ours1", DEVICE, false)), wire.sent.map { Triple(it.from, it.to, it.dial) })
        assertEquals(listOf("m2"), queued())
    }

    @Test
    fun `at Maximum a chat keeps its newest copies for a device`() = runTest {
        // The level, how many wait, the size of each body, how many are kept once one more is queued
        for ((case, level, waiting, size, kept) in listOf(
            Cap("past the count", true, 1_000, 1, 1_000),
            Cap("past the bytes", true, 70, 32_000, 65),
            Cap("below Maximum", false, 1_000, 1, 1_001),
        )) {
            maximum = level
            database.deviceDao().clearSyncOutboxOf("d1")
            seed(recv("other-chat", conv = "c2"))
            repeat(waiting) { seed(if (it % 2 == 0) recv("m$it", body = "x".repeat(size)) else sent("m$it", body = "x".repeat(size))) }

            relay("newest", body = "x".repeat(size))

            val left = queued("c1")
            assertEquals(case, kept, left.size)
            assertEquals(case, "newest", left.last())
            assertEquals(case, listOf("other-chat"), queued("c2"))
        }
    }

    private data class Cap(val case: String, val maximum: Boolean, val waiting: Int, val size: Int, val kept: Int)

    @Test
    fun `what this account asks for itself is neither counted nor dropped for the cap`() = runTest {
        seed(sent("ours-delete", DELETE))
        repeat(1_000) { seed(recv("m$it")) }

        relay("newest")

        assertEquals(1_001, queued().size)
        assertEquals(listOf("ours-delete", "m1"), queued().take(2))
    }

    @Test
    fun `each sender's relayed deletes are capped alone, and one that took something away goes last`() = runTest {
        relay("real", DELETE, naming("w1"), tookAway = true)
        relay("other", DELETE, naming("w2"), from = OTHER)
        repeat(999) { seed(recv("made-up-$it", DELETE, naming("x$it"))) }
        relay("copy")

        relay("one-more", DELETE, naming("x"))

        val left = queued()
        assertTrue("real" in left && "other" in left && "copy" in left && "one-more" in left)
        assertEquals(listOf("made-up-0"), List(999) { "made-up-$it" }.filter { it !in left })
    }

    @Test
    fun `a relayed delete goes with its chat or after thirty days, and ours stays`() = runTest {
        val old = NOW - 30 * DAY - 1
        for (conv in listOf("c1", "c2")) {
            seed(recv("$conv-theirs", DELETE, conv = conv), old.takeIf { conv == "c2" } ?: NOW)
            seed(sent("$conv-ours", DELETE, conv = conv), old.takeIf { conv == "c2" } ?: NOW)
            seed(recv("$conv-copy", conv = conv), old.takeIf { conv == "c2" } ?: NOW)
        }

        database.messageDao().deleteSyncCopiesIn("c1")
        database.messageDao().deleteRelayedDeletesIn("c1")
        outbox.flush()

        assertEquals(listOf("c1-ours", "c2-ours"), queued())
    }

    @Test
    fun `a message that is gone here already is not queued, and its delete is`() = runTest {
        database.messageDao().insertTombstone(MessageTombstoneEntity(PEER, "gone", "c1", NOW, NOW + DAY))
        val once = MessageEntity(id = "local", wireId = "once", conversationId = "c1", senderId = PEER, content = "", timestamp = NOW, status = MessageStatus.DELIVERED.name, type = MessageType.TEXT.name, wireSenderId = PEER, viewOnce = true, viewedAt = NOW)
        database.messageDao().insertNewMessage(once)

        relay("gone")
        relay("once")
        relay("edit", MessageEditCodec.TYPE_MESSAGE_EDIT, JSONObject().put("id", "gone").put("text", "after").toString())
        relay("reaction", ReactionCodec.TYPE_REACTION, JSONObject().put("id", "once").put("from", PEER).toString())
        relay("live")
        relay("delete", DELETE, naming("gone"))
        // An id is its sender's choice: another may have used the same
        relay("gone", from = OTHER)

        assertEquals(listOf("live", "delete", "gone"), queued())
    }

    @Test
    fun `a message moved to another chat row takes its queued copies with it`() = runTest {
        seed(recv("m1"))
        seed(sent("m2"))
        seed(SyncItem.Read("c1", 5L))

        database.messageDao().moveMessagesToConversation("c1", "c2")

        assertEquals(listOf("c2", "c2", "c1"), rows().map { it.getString("conv") })
    }

    @Test
    fun `hiding a chat drops the received copies that wait and keeps the deletes`() = runTest {
        seed(recv("copy"))
        seed(recv("delete", DELETE))
        seed(sent("ours"))
        seed(recv("other-chat", conv = "c2"))

        database.conversationDao().setHidden(listOf("c1"), false)
        assertEquals(4, queued().size)
        database.conversationDao().setHidden(listOf("c1"), true)

        assertEquals(listOf("delete", "ours", "other-chat"), queued())
    }

    @Test
    fun `a message kept for a device that has no mailbox in the chat makes no mailbox due`() = runTest {
        database.mailboxDao().insert(MailboxEntity(did = "did:mb:ours1", conversation = "c1", wakeKey = "k1", state = "ACTIVE"))
        val before = database.mailboxDao().owing(NOW)

        relay("m1")
        relay("d1", DELETE, naming("w1"))

        assertEquals(before, database.mailboxDao().owing(NOW))
        assertTrue(!database.mailboxDao().owesSync("did:mb:ours1"))
        assertEquals(2, queued().size)
    }
}
