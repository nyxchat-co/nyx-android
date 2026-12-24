package com.nyx.nyxchat.data.sync

import androidx.room.Room
import com.nyx.nyxchat.data.devices.DeviceDirectory
import com.nyx.nyxchat.data.devices.OutboxSyncQueue
import com.nyx.nyxchat.data.local.database.TestAppDatabase
import com.nyx.nyxchat.data.local.database.entity.OwnDeviceEntity
import com.nyx.nyxchat.domain.control.WireResult
import com.nyx.nyxchat.domain.devices.LinkItems
import com.nyx.nyxchat.domain.devices.OwnList
import com.nyx.nyxchat.domain.devices.OwnLists
import com.nyx.nyxchat.domain.model.DidCommTypes
import com.nyx.nyxchat.domain.sync.QueuedLeave
import com.nyx.nyxchat.domain.sync.SyncItem
import kotlinx.coroutines.test.runTest
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.concurrent.Executor

@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class MailboxSyncTest {

    private companion object {
        const val OUR_LINK = "did:peer:link-ours"
        const val PEER_LINK = "did:peer:link-theirs"
        const val ENVELOPE = """{"id":"5f0b1c52-6a39-4f5e-9d0b-7c2d4a1e8b11","type":"https://example.org/protocols/basic/1.0/message","from":"did:peer:a","to":["did:peer:b"],"body":"hello"}"""
    }

    /** Chats [pairs] have a mailbox on each device; any other chat has none yet. [own] is the root a frame names when it is one of our devices talking. */
    private class Routes(val pairs: Map<String, Pair<String, String>>, val own: Map<String, String> = emptyMap()) : SyncRoutes {
        override fun perConversation() = true
        override suspend fun pairOf(device: OwnDeviceEntity, conversationId: String) = pairs[conversationId]
        override suspend fun conversationOf(from: String, to: String) = own[from]?.takeIf { from == to }
    }

    private lateinit var database: TestAppDatabase
    private val wire = RecordingWire()
    private val store = RecordingStore()

    @Before
    fun setUp() {
        val direct = Executor { it.run() }
        database = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), TestAppDatabase::class.java)
            .allowMainThreadQueries()
            .setQueryExecutor(direct)
            .setTransactionExecutor(direct)
            .build()
    }

    @After
    fun tearDown() {
        database.close()
    }

    private suspend fun pairWith(otherIsMain: Boolean) {
        database.deviceDao().putOwnDevice(OwnDeviceEntity("d1", "Laptop", "desktop", main = otherIsMain, linkOurDid = OUR_LINK, linkPeerDid = PEER_LINK))
    }

    private fun outbox(routes: SyncRoutes) = SyncOutbox(database.deviceDao(), DeviceDirectory(database.deviceDao()), store, wire, routes) { 1L }

    private fun applier(routes: SyncRoutes) = SyncApplier(database.deviceDao(), DeviceDirectory(database.deviceDao()), store, routes) { _, _ -> }

    @Test
    fun `at Maximum a chat's item waiting for its mailbox is not owed over the link pair`() = runTest {
        pairWith(otherIsMain = false)
        val outbox = outbox(Routes(emptyMap()))

        outbox.read("c1", 5L)
        outbox.queueFor("d1", listOf(LinkItems.bare(LinkItems.UNLINK)))
        outbox.flush()

        assertEquals(0, outbox.owedTo("d1"))
        assertTrue(outbox.nothingOwedTo("d1"))
    }

    @Test
    fun `a chat's items leave on that chat's own mailboxes, one chat to a frame`() = runTest {
        pairWith(otherIsMain = false)
        val outbox = outbox(Routes(mapOf("c1" to ("did:mb:ours1" to "did:mb:theirs1"), "c2" to ("did:mb:ours2" to "did:mb:theirs2"))))

        outbox.sent("c1", ENVELOPE, 1L)
        outbox.read("c2", 5L)
        outbox.flush()

        assertEquals(listOf("did:mb:ours1" to "did:mb:theirs1", "did:mb:ours2" to "did:mb:theirs2"), wire.sent.map { it.from to it.to })
        assertTrue(wire.sent.none { frame -> frame.from == OUR_LINK || frame.items.map { (it as? SyncItem.Sent)?.conv ?: (it as? SyncItem.Read)?.conv }.distinct().size > 1 })
    }

    @Test
    fun `a user frame of one chat carries that chat only, so the mailboxes of two chats are not linked in time`() = runTest {
        pairWith(otherIsMain = false)
        val outbox = outbox(Routes(mapOf("c1" to ("did:mb:ours1" to "did:mb:theirs1"), "c2" to ("did:mb:ours2" to "did:mb:theirs2"))))
        outbox.read("c2", 5L)

        outbox.sent("c1", ENVELOPE, 1L)

        assertEquals(listOf("did:mb:ours1" to "did:mb:theirs1"), wire.sent.map { it.from to it.to })
        assertEquals(listOf("read"), database.deviceDao().syncItemsOf("d1").map { JSONObject(it.item).getString("t") })

        outbox.flush()
        assertEquals("did:mb:ours2" to "did:mb:theirs2", wire.sent.last().let { it.from to it.to })
    }

    @Test
    fun `a user frame that is no send flushes no mailbox at Maximum`() = runTest {
        pairWith(otherIsMain = false)
        val outbox = outbox(Routes(mapOf("c2" to ("did:mb:ours2" to "did:mb:theirs2"))))
        outbox.read("c2", 5L)

        outbox.userFrame()

        assertTrue(wire.sent.isEmpty())
    }

    @Test
    fun `sending what linking queued writes to no chat's mailbox at Maximum`() = runTest {
        pairWith(otherIsMain = false)
        val outbox = outbox(Routes(mapOf("c2" to ("did:mb:ours2" to "did:mb:theirs2"))))
        outbox.read("c2", 5L)
        outbox.queueQuietFor("d1", listOf(LinkItems.bare(LinkItems.UNLINK)))

        OutboxSyncQueue(outbox).flush()

        assertEquals(listOf(OUR_LINK to PEER_LINK), wire.sent.map { it.from to it.to })
    }

    @Test
    fun `an item of a chat with no mailbox pair yet waits, and a relayed message is dropped`() = runTest {
        pairWith(otherIsMain = true)
        val outbox = outbox(Routes(emptyMap()))

        outbox.sent("c1", ENVELOPE, 1L)
        outbox.relay("c1", "did:peer:from", 2L, ENVELOPE)

        assertTrue(wire.sent.isEmpty())
        assertEquals(listOf("sent"), database.deviceDao().syncItemsOf("d1").map { JSONObject(it.item).getString("t") })
    }

    @Test
    fun `lists of two roots go as one frame each on the link pair`() = runTest {
        pairWith(otherIsMain = false)
        val outbox = outbox(Routes(emptyMap()))
        val lists = OwnLists(listOf(OwnList("did:peer:r1", ByteArray(4) { 1 }), OwnList("did:peer:r2", ByteArray(4) { 2 })), emptyList())

        outbox.queue(LinkItems.lists(lists))

        assertEquals(2, wire.sent.size)
        assertTrue(wire.sent.all { it.from == OUR_LINK && it.to == PEER_LINK })
        assertEquals(listOf("did:peer:r1", "did:peer:r2"), wire.sent.map { LinkItems.parseLists(it.items.single() as SyncItem.Other)!!.lists.single().root })
    }

    private fun readItem(conv: String) = JSONObject().put("t", "read").put("conv", conv).put("until", 9)

    private fun body(vararg items: JSONObject) = JSONObject().put("items", JSONArray(items.toList()))

    @Test
    fun `a frame between our devices in a chat applies that chat's items only`() = runTest {
        val applier = applier(Routes(emptyMap(), own = mapOf("did:peer:root1" to "c1")))

        applier.apply("did:peer:root1", "did:peer:root1", body(readItem("c1"), readItem("c2"), JSONObject().put("t", "settings").put("rev", 1).put("name", "x")))

        assertEquals(listOf("c1" to 9L), store.reads)
        assertTrue(store.settings.isEmpty())
    }

    @Test
    fun `at Maximum an item of linking leaves the waiting items of the chats where they are`() = runTest {
        pairWith(otherIsMain = false)
        val outbox = outbox(Routes(mapOf("c1" to ("did:mb:ours1" to "did:mb:theirs1"))))
        outbox.read("c1", 5L)

        outbox.queueFor("d1", listOf(LinkItems.bare(LinkItems.UNLINK)))
        outbox.queue(LinkItems.bare(LinkItems.ACCOUNT_DELETE))

        assertEquals(listOf(OUR_LINK to PEER_LINK, OUR_LINK to PEER_LINK), wire.sent.map { it.from to it.to })
        assertEquals(listOf("read"), database.deviceDao().syncItemsOf("d1").map { JSONObject(it.item).getString("t") })
    }

    @Test
    fun `a leave that was cut off is known by its queued item, and leaving again sends one`() = runTest {
        pairWith(otherIsMain = false)
        val outbox = outbox(Routes(mapOf("c1" to ("did:mb:ours1" to "did:mb:theirs1"))))
        outbox.read("c1", 5L)
        wire.result = WireResult.HELD
        outbox.leaving("c1", erase = true)

        assertEquals(listOf(QueuedLeave("c1", erase = true, at = 1L)), outbox.queuedLeaves())

        wire.result = WireResult.ACKED
        wire.sent.clear()
        outbox.leaving("c1", erase = true)
        assertEquals(listOf("read", "sent"), wire.sent.single().items.map { it.t })
        assertTrue(outbox.queuedLeaves().isEmpty())
    }

    @Test
    fun `a leave goes to our other devices before the group's mailbox closes, and one that did not go is dropped with it`() = runTest {
        pairWith(otherIsMain = false)
        val outbox = outbox(Routes(mapOf("c1" to ("did:mb:ours1" to "did:mb:theirs1"))))

        outbox.leaving("c1", erase = true)
        assertEquals("did:mb:ours1", wire.sent.single().from)
        outbox.groupLeft("c1", erase = true)
        outbox.flushChat("c1")
        assertEquals("told once", 1, wire.sent.size)

        wire.result = WireResult.HELD
        outbox.leaving("c1", erase = false)
        assertEquals(1, database.deviceDao().syncItemsOf("d1").size)
        outbox.groupLeft("c1", erase = false)
        assertTrue(database.deviceDao().syncItemsOf("d1").isEmpty())
    }

    @Test
    fun `below Maximum a leave waits for its transaction`() = runTest {
        pairWith(otherIsMain = false)
        val outbox = outbox(SyncRoutes.LinkPair)

        outbox.leaving("c1", erase = true)

        assertTrue(wire.sent.isEmpty())
        assertTrue(database.deviceDao().syncItemsOf("d1").isEmpty())
    }

    @Test
    fun `a member list between our devices in a chat is taken by a linked device and not by the main one`() = runTest {
        val applier = applier(Routes(emptyMap(), own = mapOf("did:peer:root1" to "c1")))
        val roster = JSONObject().put("t", "sent").put("conv", "c1")
            .put("inner", JSONObject().put("id", "w1").put("type", DidCommTypes.GROUP_MEMBERS).put("body", "{}").put("created_time", 1))

        pairWith(otherIsMain = false)
        applier.apply("did:peer:root1", "did:peer:root1", body(roster))
        assertTrue(store.sentStored.isEmpty())

        pairWith(otherIsMain = true)
        applier.apply("did:peer:root1", "did:peer:root1", body(roster))
        assertEquals(1, store.sentStored.size)
    }

    @Test
    fun `a frame from a DID that is neither a link pair nor our own root in a chat applies nothing`() = runTest {
        val applier = applier(Routes(emptyMap(), own = mapOf("did:peer:root1" to "c1")))

        applier.apply("did:peer:stranger", "did:peer:stranger", body(readItem("c1")))
        applier.apply("did:peer:root1", "did:peer:other", body(readItem("c1")))

        assertTrue(store.reads.isEmpty())
    }

    @Test
    fun `a frame between our devices in a chat is dropped while the main device is replaced and unconfirmed`() = runTest {
        val replaced = object : com.nyx.nyxchat.domain.devices.MainReplacedGuard {
            override val isReplaced = kotlinx.coroutines.flow.MutableStateFlow(true)

            override fun markReplaced() = Unit

            override fun confirm() = Unit
        }
        val applier = SyncApplier(database.deviceDao(), DeviceDirectory(database.deviceDao()), store, Routes(emptyMap(), own = mapOf("did:peer:root1" to "c1")), replaced) { _, _ -> }

        applier.apply("did:peer:root1", "did:peer:root1", body(readItem("c1")))

        assertTrue(store.reads.isEmpty())
    }
}
