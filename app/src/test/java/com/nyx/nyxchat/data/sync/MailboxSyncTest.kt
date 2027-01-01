package com.nyx.nyxchat.data.sync

import androidx.room.Room
import com.nyx.nyxchat.constants.AppConstants
import com.nyx.nyxchat.data.devices.DeviceDirectory
import com.nyx.nyxchat.data.devices.OutboxSyncQueue
import com.nyx.nyxchat.data.devices.RoomDeviceBook
import com.nyx.nyxchat.data.local.database.TestAppDatabase
import com.nyx.nyxchat.data.local.database.entity.ConversationEntity
import com.nyx.nyxchat.data.local.database.entity.DeviceEntity
import com.nyx.nyxchat.data.local.database.entity.OwnDeviceEntity
import com.nyx.nyxchat.data.local.database.entity.SyncOutboxEntity
import com.nyx.nyxchat.data.local.database.entity.SyncRevEntity
import com.nyx.nyxchat.data.local.database.transaction.DatabaseTransactionRunner
import com.nyx.nyxchat.domain.control.WireResult
import com.nyx.nyxchat.domain.control.handler.IncomingSyncHandler
import com.nyx.nyxchat.domain.control.usecase.FlushControlOutboxUseCase
import com.nyx.nyxchat.domain.devices.ContactRow
import com.nyx.nyxchat.domain.devices.DeviceKeys
import com.nyx.nyxchat.domain.devices.DidClosings
import com.nyx.nyxchat.domain.devices.LinkItems
import com.nyx.nyxchat.domain.devices.LinkTransport
import com.nyx.nyxchat.domain.devices.MainReplacedGuard
import com.nyx.nyxchat.domain.devices.OwedUnlinks
import com.nyx.nyxchat.domain.devices.OwnList
import com.nyx.nyxchat.domain.devices.OwnLists
import com.nyx.nyxchat.domain.devices.RingToken
import com.nyx.nyxchat.domain.devices.UnlinkDeviceUseCase
import com.nyx.nyxchat.domain.model.DidCommTypes
import com.nyx.nyxchat.domain.sync.QueuedLeave
import com.nyx.nyxchat.domain.sync.SentSync
import com.nyx.nyxchat.domain.sync.SyncFrameApplier
import com.nyx.nyxchat.domain.sync.SyncItem
import com.nyx.nyxchat.domain.sync.SyncWire
import com.nyx.nyxchat.domain.whistle.ChatSpacing
import com.nyx.nyxchat.domain.whistle.MailboxHold
import com.nyx.nyxchat.domain.whistle.MailboxReach
import com.nyx.nyxchat.domain.whistle.usecase.FlushMailboxOutboxUseCase
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.concurrent.Executor
import kotlin.random.Random

@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class MailboxSyncTest {

    private companion object {
        const val OUR_LINK = "did:peer:link-ours"
        const val PEER_LINK = "did:peer:link-theirs"
        const val ENVELOPE = """{"id":"5f0b1c52-6a39-4f5e-9d0b-7c2d4a1e8b11","type":"https://example.org/protocols/basic/1.0/message","from":"did:peer:a","to":["did:peer:b"],"body":"hello"}"""
    }

    /** Chats [pairs] have a mailbox on each device; any other chat has none yet. [own] is the root a frame names when it is one of our devices talking. */
    private class Routes(val pairs: Map<String, Pair<String, String>>, val own: Map<String, String> = emptyMap(), val perDevice: Boolean = false) : SyncRoutes {
        override fun perConversation() = true
        override suspend fun pairOf(device: OwnDeviceEntity, conversationId: String) = pairs[conversationId]?.let { (ours, theirs) -> ours to if (perDevice) "$theirs-${device.id}" else theirs }
        override suspend fun conversationOf(from: String, to: String) = own[from]?.takeIf { from == to }
    }

    private lateinit var database: TestAppDatabase
    private var now = 1L

    private val DAY = 24L * 60 * 60 * 1000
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

    private suspend fun pairWith(otherIsMain: Boolean, ourLink: String = OUR_LINK) {
        database.deviceDao().putOwnDevice(OwnDeviceEntity("d1", "Laptop", "desktop", main = otherIsMain, linkOurDid = ourLink, linkPeerDid = PEER_LINK))
    }

    /** Every `did:mb:` DID of ours is a mailbox at Maximum. */
    /** Mailboxes of ours that are no more. */
    private val goneMailboxes = mutableSetOf<String>()

    private val upLinks = mutableSetOf<String>()

    private fun outbox(routes: SyncRoutes, scope: CoroutineScope? = null, spacing: ChatSpacing = ChatSpacing.None, dials: PairDials = PairDials()) = SyncOutbox(database.deviceDao(), DeviceDirectory(database.deviceDao()), store, wire, routes, scope = scope, mailboxes = MailboxHold(linkUp = { it in upLinks }, mailbox = { it.startsWith("did:mb:") }) { it.startsWith("did:mb:") && it !in goneMailboxes }, spacing = spacing, dials = dials) { now }

    private val twoChats = Routes(mapOf("c1" to ("did:mb:ours1" to "did:mb:theirs1"), "c2" to ("did:mb:ours2" to "did:mb:theirs2")))

    @Test
    fun `a chat on a mailbox is told only to the devices whose pair is a mailbox`() = runTest {
        pairWith(otherIsMain = false, ourLink = "did:mb:link")
        database.deviceDao().putOwnDevice(OwnDeviceEntity("d2", "Tablet", "android", main = false, linkOurDid = "did:peer:link2", linkPeerDid = "did:peer:theirs2"))
        store.ourDids["boxed"] = "did:mb:root"
        store.ourDids["plain"] = "did:peer:root"
        for (id in listOf("boxed", "plain")) {
            database.conversationDao().insertConversation(ConversationEntity(id = id, displayName = id, participants = "[]", timestamp = 1L, status = "ACTIVE", type = "DIRECT"))
        }
        val source = object : ContactSource {
            override suspend fun chats(only: String?) = listOf("boxed", "plain")

            override suspend fun rows(conversation: String) = ContactRow(conversation, LinkItems.KIND_DIRECT, conversation, emptyList())

            override suspend fun file(items: List<ContactRow>, fromMain: Boolean): List<String> = emptyList()
        }
        database.deviceDao().putRev(SyncRevEntity(SyncOutbox.CONTACT_SEEDED, 1))
        val outbox = SyncOutbox(database.deviceDao(), DeviceDirectory(database.deviceDao()), store, wire, twoChats, MainReplacedGuard.None, source, mailboxes = MailboxHold(linkUp = { false }, mailbox = { it.startsWith("did:mb:") }) { it.startsWith("did:mb:") }) { now }

        // What is owed to the pair that is no mailbox leaves here, on the main connection; the other waits for its own link
        outbox.flush()
        outbox.queueQuietAbout("did:mb:root", LinkItems.ring(RingToken("did:peer:callee", ByteArray(32))))

        suspend fun told(device: String) = database.deviceDao().syncItemsOf(device).map { row ->
            val item = SyncWire.parseItem(row.item) as SyncItem.Other
            LinkItems.parseContact(item)?.single()?.conv ?: item.t
        }
        val contacts = wire.sent.filter { it.to == "did:peer:theirs2" }.flatMap { it.items }.map { LinkItems.parseContact(it as SyncItem.Other)!!.single().conv }
        assertEquals(listOf("plain"), contacts)
        assertEquals("no ring token either", emptyList<String>(), told("d2"))
        assertEquals(listOf("boxed", "plain", "ring"), told("d1"))
    }

    @Test
    fun `at Maximum the word to a removed device is written on its pair alone`() = runTest {
        pairWith(otherIsMain = false, ourLink = "did:mb:link")
        database.deviceDao().putOwnDevice(OwnDeviceEntity("d2", "Tablet", "android", main = false, linkOurDid = "did:peer:link2", linkPeerDid = "did:peer:theirs2"))
        database.deviceDao().enqueueSync(SyncOutboxEntity(ownDeviceId = "d2", item = SyncWire.encode(SyncItem.Settings(1, "Ana", null, null)).toString(), queuedAt = now))
        val transaction = object : DatabaseTransactionRunner {
            override suspend fun <R> invoke(block: suspend () -> R): R = block()
        }

        val book = RoomDeviceBook(database.deviceDao(), transaction)
        val transport: LinkTransport = mock { onBlocking { send(any(), any(), any(), any()) } doReturn WireResult.ACKED }

        UnlinkDeviceUseCase(book, { _, _ -> emptyList() }, OwedUnlinks(book, transport), transport, mock(), mock(), this, { mock() })("d1")

        verify(transport).send(any(), any(), eq("did:mb:link"), any())
        verify(transport).send(any(), any(), any(), any())
        assertEquals(emptyList<Any>(), wire.sent)
        assertEquals(1, database.deviceDao().syncItemsOf("d2").size)
    }

    @Test
    fun `a chat deleted for everyone at Maximum tells the other device while its route can still be read`() = runTest {
        pairWith(otherIsMain = false)

        val mapped = mutableMapOf("c1" to ("did:mb:ours1" to "did:mb:theirs1"))
        val outbox = outbox(Routes(mapped))
        outbox.chatDeleting("c1")
        assertTrue(wire.sent.isEmpty())
        // The chat is gone, and its route with it
        mapped.clear()
        outbox.chatDeleted("c1")

        assertEquals(listOf(Triple("did:mb:ours1", listOf("sent"), true)), wire.sent.map { Triple(it.from, it.items.map { item -> item.t }, it.dial) })
        assertTrue(owedTypes("d1").isEmpty())
    }

    private suspend fun owedTypes(device: String = "d1") = database.deviceDao().syncItemsOf(device).map { JSONObject(it.item).let { item -> item.getString("t") + item.optString("conv").let { conv -> if (conv.isEmpty()) "" else " $conv" } } }

    private fun applier(routes: SyncRoutes) = SyncApplier(database.deviceDao(), DeviceDirectory(database.deviceDao()), store, routes) { _, _ -> }

    @Test
    fun `the delete of a chat that did not go leaves from its mailbox after a restart`() = runTest {
        pairWith(otherIsMain = false)
        val mapped = mutableMapOf("c1" to ("did:mb:ours1" to "did:mb:theirs1"))
        wire.held += "did:mb:theirs1"
        val before = outbox(Routes(mapped))
        before.chatDeleting("c1")
        mapped.clear()
        before.chatDeleted("c1")
        wire.sent.clear()
        wire.held.clear()

        outbox(Routes(mapped)).fromMailbox("did:mb:ours1", queuedBy = now)

        assertEquals(listOf(Triple("did:mb:ours1", "did:mb:theirs1", false)), wire.sent.map { Triple(it.from, it.to, it.dial) })
        assertTrue("\"via\"" !in JSONObject(wire.sent.single().envelope).get("body").toString())
        assertTrue(owedTypes().isEmpty())
    }

    @Test
    fun `what a frame of another mailbox caused writes no link pair, and dials none`() = runTest {
        pairWith(otherIsMain = false, ourLink = "did:mb:link")
        val outbox = outbox(twoChats)

        withContext(MailboxReach("did:mb:ours1")) { outbox.queueForByPerson("d1", listOf(LinkItems.bare(LinkItems.UNLINK))) }
        assertTrue(wire.sent.isEmpty())

        withContext(MailboxReach("did:mb:link")) { outbox.queueForByPerson("d1", listOf(LinkItems.bare(LinkItems.LEFT))) }
        assertEquals(listOf("did:mb:link" to false), wire.sent.map { it.from to it.dial })
    }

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
    fun `a connection writes on no chat's mailbox at Maximum`() = runTest {
        pairWith(otherIsMain = false)
        val outbox = outbox(twoChats)
        outbox.read("c1", 5L)
        outbox.read("c2", 5L)

        outbox.flush()
        outbox.flushLinking()

        assertTrue(wire.sent.isEmpty())
        assertEquals(listOf("read c1", "read c2"), owedTypes())
    }

    @Test
    fun `a user frame of one chat carries that chat only and dials nothing`() = runTest {
        pairWith(otherIsMain = false)
        val outbox = outbox(twoChats)
        outbox.read("c2", 5L)

        outbox.sent("c1", ENVELOPE, 1L)

        assertEquals(listOf(Triple("did:mb:ours1", "did:mb:theirs1", false)), wire.sent.map { Triple(it.from, it.to, it.dial) })
        assertEquals(listOf("read c2"), owedTypes())
    }

    @Test
    fun `a mailbox that comes up sends what its chat owed, on its own pair and without a dial`() = runTest {
        pairWith(otherIsMain = false)
        val outbox = outbox(twoChats)
        outbox.read("c1", 5L)
        outbox.read("c2", 5L)

        outbox.fromMailbox("did:mb:ours2", queuedBy = now)

        assertEquals(listOf(Triple("did:mb:ours2", "did:mb:theirs2", false)), wire.sent.map { Triple(it.from, it.to, it.dial) })
        assertEquals(listOf("read c1"), owedTypes())
    }

    @Test
    fun `what is queued while a link is up waits for the next trigger`() = runTest {
        pairWith(otherIsMain = false)
        val outbox = outbox(twoChats)
        outbox.read("c2", 5L)
        val up = now
        now = up + 1
        outbox.localDelete("c2", listOf("w1"))

        outbox.fromMailbox("did:mb:ours2", queuedBy = up)

        assertEquals(listOf("read"), wire.sent.single().items.map { it.t })
        assertEquals(listOf("local-delete c2"), owedTypes())
    }

    @Test
    fun `a send into a link that is down is held, dials nothing and the pass goes on`() = runTest {
        pairWith(otherIsMain = false)
        database.deviceDao().putOwnDevice(OwnDeviceEntity("d2", "Desk", "desktop", main = false, linkOurDid = "did:peer:link-2", linkPeerDid = "did:peer:link-2b"))
        val outbox = outbox(Routes(twoChats.pairs, perDevice = true))
        wire.held += "did:mb:theirs1-d1"

        outbox.sent("c1", ENVELOPE, 1L)

        assertEquals(listOf("did:mb:theirs1-d1" to false, "did:mb:theirs1-d2" to false), wire.sent.map { it.to to it.dial })
        assertEquals(listOf("sent c1"), owedTypes("d1"))
        assertTrue(owedTypes("d2").isEmpty())
    }

    @Test
    fun `a link pair that is a mailbox is written by the person's own linking action or its own link, and never by a connection`() = runTest {
        pairWith(otherIsMain = false, ourLink = "did:mb:link")
        val outbox = outbox(twoChats)
        outbox.read("c1", 5L)
        outbox.queueQuietFor("d1", listOf(LinkItems.bare(LinkItems.UNLINK)))

        outbox.flush()
        outbox.flushLinking()
        outbox.queue(LinkItems.bare(LinkItems.ACCOUNT_DELETE))
        assertTrue(wire.sent.isEmpty())

        outbox.fromMailbox("did:mb:link", queuedBy = now)
        assertEquals(listOf(Triple("did:mb:link", listOf("unlink", "account-delete"), false)), wire.sent.map { Triple(it.from, it.items.map { item -> item.t }, it.dial) })

        wire.sent.clear()
        outbox.queueForByPerson("d1", listOf(LinkItems.bare(LinkItems.UNLINK)))
        assertEquals(listOf(Triple("did:mb:link", listOf("unlink"), true)), wire.sent.map { Triple(it.from, it.items.map { item -> item.t }, it.dial) })
        assertEquals(listOf("read c1"), owedTypes())
    }

    @Test
    fun `an account delete the person asked for reaches the second device when the first one's link is down`() = runTest {
        pairWith(otherIsMain = false, ourLink = "did:mb:link")
        database.deviceDao().putOwnDevice(OwnDeviceEntity("d2", "Desk", "desktop", main = false, linkOurDid = "did:mb:link2", linkPeerDid = "did:peer:link-2b"))
        wire.held += PEER_LINK

        outbox(twoChats).queueByPerson(LinkItems.bare(LinkItems.ACCOUNT_DELETE))

        assertEquals(listOf("did:mb:link" to true, "did:mb:link2" to true), wire.sent.map { it.from to it.dial })
    }

    private val arrived = """{"type":"${SyncWire.TYPE}","from":"$PEER_LINK","to":["did:mb:link"],"body":{"items":[]}}"""

    private val ignored = object : SyncFrameApplier {
        override suspend fun apply(fromDid: String, toDid: String, body: Any?, via: String?) = Unit
    }

    private fun handler(outbox: SyncOutbox) = IncomingSyncHandler(ignored, sync = dagger.Lazy<SentSync> { outbox })

    /** A link pair that is a mailbox, with an item of no chat and one of a chat waiting. */
    private suspend fun linkPairOwing(): SyncOutbox {
        pairWith(otherIsMain = false, ourLink = "did:mb:link")
        val outbox = outbox(twoChats)
        outbox.queueQuietFor("d1", listOf(LinkItems.bare(LinkItems.UNLINK), SyncItem.Read("c1", 5L)))
        return outbox
    }

    @Test
    fun `what a link pair that is a mailbox owes leaves on it behind a frame that arrived on it`() = runTest {
        val handler = handler(linkPairOwing())

        handler.handleMessage(arrived)
        assertTrue("a frame that did not come on a mailbox says nothing about one", wire.sent.isEmpty())
        withContext(MailboxReach("did:mb:link")) { handler.handleMessage(arrived) }

        assertEquals(listOf(Triple("did:mb:link", listOf(LinkItems.UNLINK), false)), wire.sent.map { Triple(it.from, it.items.map { item -> item.t }, it.dial) })
        assertEquals(listOf("read c1"), owedTypes())
    }

    @Test
    fun `what a link pair owes leaves as its link comes up, and no chat's item does`() = runTest {
        val outbox = linkPairOwing()
        val controls = FlushControlOutboxUseCase(mock(), dagger.Lazy<SentSync> { outbox })

        FlushMailboxOutboxUseCase(mock(), mock(), controls).flush("did:mb:link", now)

        assertEquals(listOf(listOf(LinkItems.UNLINK)), wire.sent.map { it.items.map { item -> item.t } })
        assertEquals(listOf("read c1"), owedTypes())
    }

    @Test
    fun `behind a note to self the rest of what the link pair owes leaves on it`() = runTest {
        val outbox = linkPairOwing()
        store.notes += "note"

        outbox.sent("note", ENVELOPE, 1L)

        assertEquals(setOf(LinkItems.UNLINK, "sent"), wire.sent.flatMap { it.items }.map { it.t }.toSet())
        assertEquals(setOf("did:mb:link"), wire.sent.map { it.from }.toSet())
        assertEquals(listOf("read c1"), owedTypes())
    }

    @Test
    fun `a note to self is the person's own message, so it may dial the link pair`() = runTest {
        pairWith(otherIsMain = false, ourLink = "did:mb:link")
        store.notes += "note"
        val outbox = outbox(twoChats)

        outbox.sent("note", ENVELOPE, 1L)

        assertEquals(listOf("did:mb:link" to true), wire.sent.map { it.from to it.dial })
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
    fun `an item of a chat with no mailbox pair yet waits, a relayed message too`() = runTest {
        pairWith(otherIsMain = false)
        val outbox = outbox(Routes(emptyMap()))

        outbox.sent("c1", ENVELOPE, 1L)
        outbox.relay("c1", "did:peer:from", 2L, ENVELOPE, database.deviceDao().ownDevices())
        outbox.flush()

        assertTrue(wire.sent.isEmpty())
        assertEquals(listOf("sent", "recv"), database.deviceDao().syncItemsOf("d1").map { JSONObject(it.item).getString("t") })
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
        outbox.leaving("c1", erase = true, successor = "did:next")

        assertEquals(listOf(QueuedLeave("c1", erase = true, at = 1L, successor = "did:next")), outbox.queuedLeaves())

        wire.result = WireResult.ACKED
        wire.sent.clear()
        outbox.leaving("c1", erase = true, successor = "did:next")
        assertEquals(listOf("read", "sent"), wire.sent.single().items.map { it.t })
        assertTrue("the choice stays on this phone", "did:next" !in JSONObject(wire.sent.single().envelope).get("body").toString())
        assertTrue(outbox.queuedLeaves().isEmpty())
    }

    @Test
    fun `a leave goes to our other devices before the group's mailbox closes, and one with no mailbox to name is dropped with it`() = runTest {
        pairWith(otherIsMain = false)
        val outbox = outbox(Routes(mapOf("c1" to ("did:mb:ours1" to "did:mb:theirs1"))))

        outbox.leaving("c1", erase = true)
        assertEquals("did:mb:ours1", wire.sent.single().from)
        outbox.groupLeft("c1", erase = true)
        outbox.flushChat("c1")
        assertEquals("told once", 1, wire.sent.size)

        wire.result = WireResult.HELD
        // A leave that had no mailbox to name has nothing to leave on once the group is gone
        val unnamed = outbox(Routes(emptyMap()))
        unnamed.leaving("c2", erase = false)
        assertEquals(1, database.deviceDao().syncItemsOf("d1").size)
        unnamed.groupLeft("c2", erase = false)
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
    fun `a linked device is heard to run 1-0-3 on a chat's mailbox as well, by the DID it speaks with there`() = runTest {
        pairWith(otherIsMain = false)
        database.deviceDao().putDevice(DeviceEntity("did:peer:d1-in-c1", "did:peer:root1", null, ownerDeviceId = "d1"))
        val heard = mutableListOf<String>()
        val routes = Routes(emptyMap(), own = mapOf("did:peer:root1" to "c1"))
        val applier = SyncApplier(database.deviceDao(), DeviceDirectory(database.deviceDao()), store, routes, heard103 = { heard += it }) { _, _ -> }
        val read = JSONObject().put("t", "read").put("conv", "c1").put("until", 9).put("ids", JSONArray())

        applier.apply("did:peer:root1", "did:peer:root1", body(read), via = "did:peer:nobody-we-know")
        applier.apply("did:peer:root1", "did:peer:root1", body(read), via = "did:peer:d1-in-c1")

        assertEquals(listOf("d1"), heard)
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

    @Test
    fun `a sync frame that came on a chat's mailbox writes nothing on a link pair that is no mailbox`() = runTest {
        pairWith(otherIsMain = false)
        val outbox = outbox(twoChats)
        outbox.queueQuietFor("d1", listOf(LinkItems.bare(LinkItems.UNLINK)))

        withContext(MailboxReach("did:mb:ours1")) { handler(outbox).handleMessage(arrived) }

        assertTrue(wire.sent.isEmpty())
    }

    @Test
    fun `a chat deleted for everyone before it moved to a mailbox still tells the other device`() = runTest {
        pairWith(otherIsMain = false)
        val mapped = mutableMapOf("c1" to ("did:peer:ours1" to "did:peer:theirs1"))
        val outbox = outbox(Routes(mapped))

        outbox.chatDeleting("c1")
        mapped.clear()
        outbox.chatDeleted("c1")

        assertEquals(listOf("did:peer:ours1" to "did:peer:theirs1"), wire.sent.map { it.from to it.to })
        assertTrue(owedTypes().isEmpty())
    }

    @Test
    fun `the delete of a chat whose mailbox is gone for good is dropped`() = runTest {
        pairWith(otherIsMain = false)
        val mapped = mutableMapOf("c1" to ("did:mb:ours1" to "did:mb:theirs1"))
        val outbox = outbox(Routes(mapped))
        outbox.chatDeleting("c1")
        mapped.clear()
        goneMailboxes += "did:mb:ours1"

        outbox.chatDeleted("c1")

        assertTrue(wire.sent.isEmpty())
        assertTrue(owedTypes().isEmpty())
    }

    @Test
    fun `a leave whose link was down is kept with its mailbox and leaves once that is up`() = runTest {
        pairWith(otherIsMain = false)
        val mapped = mutableMapOf("c1" to ("did:mb:ours1" to "did:mb:theirs1"))
        val outbox = outbox(Routes(mapped))
        wire.held += "did:mb:theirs1"
        outbox.leaving("c1", erase = true)
        mapped.clear()
        outbox.groupLeft("c1", erase = true)
        wire.held.clear()
        wire.sent.clear()

        outbox.fromMailbox("did:mb:ours1", queuedBy = now)

        assertEquals(listOf("did:mb:ours1" to "did:mb:theirs1"), wire.sent.map { it.from to it.to })
        assertTrue(owedTypes().isEmpty())
    }

    @Test
    fun `a leave heard under a bound reach dials nothing and keeps the reach`() = runTest {
        pairWith(otherIsMain = false)
        val outbox = outbox(Routes(mapOf("c1" to ("did:mb:ours1" to "did:mb:theirs1"))))

        withContext(MailboxReach("did:mb:ours2")) { outbox.leaving("c1", erase = true) }

        assertEquals(listOf(false to "did:mb:ours2"), wire.sent.map { it.dial to it.reach?.mailbox })
    }

    @Test
    fun `what waits on the queue being whole hears of it before anything is sent`() = runTest {
        pairWith(otherIsMain = false)
        var sentBefore = -1

        outbox(twoChats).queueForByPerson("d1", listOf(LinkItems.bare(LinkItems.UNLINK))) { sentBefore = wire.sent.size }

        assertEquals(0, sentBefore)
        assertEquals(1, wire.sent.size)
    }

    @Test
    fun `a report of this device's keys waits for its link pair's own link, whatever else passes on it`() = runTest {
        pairWith(otherIsMain = true, ourLink = "did:mb:link")
        val outbox = outbox(twoChats)
        outbox.queueQuietFor("d1", listOf(report("did:peer:r1"), LinkItems.bare(LinkItems.LEFT)))

        withContext(MailboxReach("did:mb:link")) { handler(outbox).handleMessage(arrived) }
        assertEquals(listOf(listOf(LinkItems.LEFT)), wire.sent.map { it.items.map { item -> item.t } })

        wire.sent.clear()
        now += DAY
        outbox.flush()
        outbox.userFrame()
        outbox.queueForByPerson("d1", listOf(LinkItems.bare(LinkItems.LEFT)))
        assertEquals(listOf(listOf(LinkItems.LEFT)), wire.sent.map { it.items.map { item -> item.t } })
    }

    @Test
    fun `closings wait and leave as a report of keys does`() = runTest {
        pairWith(otherIsMain = true, ourLink = "did:mb:link")
        val outbox = outbox(twoChats)
        outbox.queueQuietFor("d1", listOf(LinkItems.closings(DidClosings(null, byteArrayOf(1), emptyList())), LinkItems.bare(LinkItems.LEFT)))

        withContext(MailboxReach("did:mb:link")) { handler(outbox).handleMessage(arrived) }
        assertEquals(listOf(listOf(LinkItems.LEFT)), wire.sent.map { it.items.map { item -> item.t } })

        wire.sent.clear()
        now += DAY
        // The sweep dials the pair for it, and it leaves on that link-up
        assertTrue(outbox.reportDue())
        outbox.fromMailbox("did:mb:link", queuedBy = now, reports = true)
        assertEquals(listOf(LinkItems.CLOSINGS), wire.sent.flatMap { it.items }.map { it.t })
    }

    private fun report(root: String, did: String = "did:mb:$root") = LinkItems.deviceKeys(DeviceKeys(root, did, ByteArray(32), emptyList()))

    private fun reportedRoots() = wire.sent.flatMap { it.items }.filterIsInstance<SyncItem.Other>().mapNotNull { LinkItems.parseDeviceKeys(it)?.root }

    @Test
    fun `a report leaves alone, at a time of its own from three hours on, and the next one for the pair hours later`() = runTest {
        // The link pair as a mailbox, which its own link-up writes, and below Maximum as one that is none, which the pass at a
        // connection writes
        for (ourLink in listOf("did:mb:link", OUR_LINK)) {
            pairWith(otherIsMain = true, ourLink = ourLink)
            val outbox = outbox(if (ourLink == OUR_LINK) SyncRoutes.LinkPair else twoChats)
            val connect: suspend () -> Unit = { if (ourLink == OUR_LINK) outbox.flush() else outbox.fromMailbox(ourLink, queuedBy = now, reports = true) }
            now = 1_000
            connect()
            outbox.queueQuietFor("d1", listOf(report("did:peer:r1"), report("did:peer:r2")))
            assertTrue("a report that waits keeps no sign-out waiting", outbox.nothingOwedTo("d1"))

            now += SyncOutbox.REPORT_AFTER_MS - 1
            connect()
            assertEquals("$ourLink, too soon", emptyList<String>(), reportedRoots())

            now += SyncOutbox.REPORT_SPREAD_MS
            connect()
            assertEquals("$ourLink, one", 1, reportedRoots().size)

            now += SyncOutbox.REPORT_GAP_MIN_MS - 1
            connect()
            assertEquals("$ourLink, not the next one yet", 1, reportedRoots().size)

            now += SyncOutbox.REPORT_GAP_SPREAD_MS
            connect()
            assertEquals("$ourLink, the other one", setOf("did:peer:r1", "did:peer:r2"), reportedRoots().toSet())
            wire.sent.clear()
        }
    }

    @Test
    fun `a report leaves on a link-up the sweep dialled and on no other, nor with the items of linking`() = runTest {
        pairWith(otherIsMain = true, ourLink = "did:mb:link")
        val outbox = outbox(twoChats)
        outbox.queueQuietFor("d1", listOf(report("did:peer:r1")))
        now += DAY

        outbox.fromMailbox("did:mb:link", queuedBy = now)
        outbox.flushLinking()
        assertEquals(emptyList<String>(), reportedRoots())

        outbox.fromMailbox("did:mb:link", queuedBy = now, reports = true)
        assertEquals(listOf("did:peer:r1"), reportedRoots())
    }

    @Test
    fun `a report the person asked for leaves at once and alone, and moves no other report`() = runTest {
        pairWith(otherIsMain = true, ourLink = "did:mb:link")
        val outbox = outbox(twoChats)
        outbox.queueQuietFor("d1", listOf(report("did:peer:r1")))
        now += DAY
        outbox.queueQuietFor("d1", listOf(report("did:peer:r2")))

        assertFalse(outbox.releaseReports("did:mb:did:peer:none"))
        assertTrue(outbox.releaseReports("did:mb:did:peer:r2"))
        outbox.sendAsked()
        assertEquals(listOf("did:peer:r2"), reportedRoots())
        // What is kept with the row here is never sent
        assertFalse(wire.sent.any { sent -> sent.items.any { it is SyncItem.Other && "kept_" in it.json } })

        // The one that had its time was not sent with it, and no gap was left behind
        outbox.fromMailbox("did:mb:link", queuedBy = now, reports = true)
        assertEquals(listOf("did:peer:r2", "did:peer:r1"), reportedRoots())
    }

    @Test
    fun `no report leaves with the items of linking where the pair is no mailbox`() = runTest {
        pairWith(otherIsMain = true)
        val outbox = outbox(SyncRoutes.LinkPair)
        outbox.queueQuietFor("d1", listOf(report("did:peer:r1")))
        now += DAY

        outbox.flushLinking()
        assertEquals(emptyList<String>(), reportedRoots())

        outbox.flush()
        assertEquals(listOf("did:peer:r1"), reportedRoots())
    }

    @Test
    fun `what the person sends on a link pair takes the next link-up from the sweep`() = runTest {
        pairWith(otherIsMain = true, ourLink = "did:mb:link")
        store.notes += "note"
        val dials = PairDials()
        val outbox = outbox(twoChats, dials = dials)

        dials.sweeping("did:mb:link")
        outbox.sent("note", ENVELOPE, 1L)

        assertFalse(dials.take("did:mb:link"))
    }

    @Test
    fun `what the person sends on a link pair that is up leaves no mark for a later link-up`() = runTest {
        pairWith(otherIsMain = true, ourLink = "did:mb:link")
        store.notes += "note"
        upLinks += "did:mb:link"
        val dials = PairDials()

        outbox(twoChats, dials = dials).sent("note", ENVELOPE, 1L)
        dials.sweeping("did:mb:link")

        assertTrue("the next link-up is the sweep's own", dials.take("did:mb:link"))
    }

    @Test
    fun `a clock set back does not hold a report whose own time has come`() = runTest {
        pairWith(otherIsMain = true, ourLink = "did:mb:link")
        val outbox = outbox(twoChats)
        now = 10 * DAY
        outbox.queueQuietFor("d1", listOf(report("did:peer:r1")))

        now = DAY
        outbox.fromMailbox("did:mb:link", queuedBy = now, reports = true)
        now += DAY
        outbox.fromMailbox("did:mb:link", queuedBy = now, reports = true)

        assertEquals(listOf("did:peer:r1"), reportedRoots())
    }

    @Test
    fun `a report is due once its time has come and until another left on its pair`() = runTest {
        pairWith(otherIsMain = true, ourLink = "did:mb:link")
        val outbox = outbox(twoChats)
        outbox.queueQuietFor("d1", listOf(report("did:peer:r1"), report("did:peer:r2")))
        assertFalse(outbox.reportDue())

        now += DAY
        assertTrue(outbox.reportDue())

        outbox.fromMailbox("did:mb:link", queuedBy = now, reports = true)
        assertFalse(outbox.reportDue())
    }

    @Test
    fun `at Maximum no report leaves on a link pair that is no mailbox`() = runTest {
        pairWith(otherIsMain = true)
        val outbox = outbox(twoChats)
        outbox.queueQuietFor("d1", listOf(report("did:peer:r1")))
        now += 10 * DAY

        outbox.flush()

        assertEquals(emptyList<String>(), reportedRoots())
        assertFalse(outbox.reportDue())
    }

    @Test
    fun `at Maximum a report of a DID that is no mailbox does not leave, and the DID goes with it`() = runTest {
        pairWith(otherIsMain = true, ourLink = "did:mb:link")
        val outbox = outbox(twoChats)
        database.deviceDao().putDevice(DeviceEntity("did:peer:plain", "did:peer:r1", ByteArray(32), thisDevice = true))
        outbox(SyncRoutes.LinkPair).queueQuietFor("d1", listOf(report("did:peer:r1", "did:peer:plain")))
        outbox.queueQuietFor("d1", listOf(report("did:peer:r2")))
        now += DAY

        outbox.fromMailbox("did:mb:link", queuedBy = now, reports = true)

        assertEquals(listOf("did:peer:r2"), reportedRoots())
        assertNull(database.deviceDao().thisDeviceOf("did:peer:r1"))
        assertEquals(emptyList<String>(), owedTypes())
    }

    @Test
    fun `what a move queued leaves on a link-up the sweep dialled and on no other, until it is days late`() = runTest {
        pairWith(otherIsMain = false, ourLink = "did:mb:link")
        val outbox = outbox(twoChats)
        val notice = LinkItems.lists(OwnLists(listOf(OwnList("did:peer:r1", ByteArray(8))), emptyList()))
        suspend fun queued() = withContext(QueuedAtMove) { outbox.queueQuietFor("d1", listOf(notice)) }
        queued()

        // One a wake had dialled, a frame that came on the pair, and the items of linking
        outbox.fromMailbox("did:mb:link", queuedBy = now)
        withContext(MailboxReach("did:mb:link")) { handler(outbox).handleMessage(arrived) }
        outbox.flushLinking()
        assertEquals(emptyList<Any>(), wire.sent)

        outbox.fromMailbox("did:mb:link", queuedBy = now, reports = true)
        assertEquals(listOf(listOf(LinkItems.LISTS)), wire.sent.map { it.items.map { item -> item.t } })
        assertFalse("what is kept with the row here is never sent", wire.sent.any { sent -> sent.items.any { it is SyncItem.Other && "sweep_by" in it.json } })

        queued()
        now += SyncOutbox.REPORT_LATE_MIN_MS + SyncOutbox.REPORT_LATE_SPREAD_MS
        outbox.fromMailbox("did:mb:link", queuedBy = now)
        assertEquals(2, wire.sent.size)
    }

    @Test
    fun `a report that is days late takes the next link-up of its pair, whatever caused it`() = runTest {
        pairWith(otherIsMain = true, ourLink = "did:mb:link")
        val outbox = outbox(twoChats)
        outbox.queueQuietFor("d1", listOf(report("did:peer:r1")))

        // Not three days past its own time, which is 3 to 24 hours after it was queued
        now += SyncOutbox.REPORT_AFTER_MS + SyncOutbox.REPORT_LATE_MIN_MS - 1
        outbox.fromMailbox("did:mb:link", queuedBy = now)
        assertEquals(emptyList<String>(), reportedRoots())

        now += SyncOutbox.REPORT_SPREAD_MS + SyncOutbox.REPORT_LATE_SPREAD_MS
        outbox.flushLinking()
        assertEquals("linking is no link-up", emptyList<String>(), reportedRoots())
        outbox.fromMailbox("did:mb:link", queuedBy = now)
        assertEquals(listOf("did:peer:r1"), reportedRoots())

        // One that waited behind the gap counts its days from the end of that gap, not from its own time
        outbox.queueQuietFor("d1", listOf(report("did:peer:r2"), report("did:peer:r3")))
        now += 3 * DAY
        outbox.fromMailbox("did:mb:link", queuedBy = now, reports = true)
        assertEquals(2, reportedRoots().size)
        // By now more than 5 days past its own time, and not yet 3 past the gap
        now += 3 * DAY
        outbox.fromMailbox("did:mb:link", queuedBy = now)
        assertEquals(2, reportedRoots().size)

        now += 3 * DAY
        outbox.fromMailbox("did:mb:link", queuedBy = now)
        assertEquals(setOf("did:peer:r1", "did:peer:r2", "did:peer:r3"), reportedRoots().toSet())
    }

    @Test
    fun `a report made at Maximum, or of a mailbox, keeps its rules below it`() = runTest {
        for (madeAtMaximum in listOf(true, false)) {
            pairWith(otherIsMain = true)
            val below = outbox(SyncRoutes.LinkPair)
            val did = { root: String -> if (madeAtMaximum) "$root-device" else "did:mb:$root" }
            (if (madeAtMaximum) outbox(twoChats) else below).queueQuietFor("d1", listOf("did:peer:r1", "did:peer:r2").map { report(it, did(it)) })

            below.flush()
            assertEquals("made at Maximum: $madeAtMaximum", emptyList<String>(), reportedRoots())

            now += DAY
            below.flush()
            assertEquals("made at Maximum: $madeAtMaximum", 1, reportedRoots().size)

            now += DAY
            below.flush()
            assertEquals(2, reportedRoots().size)
            wire.sent.clear()
        }
    }

    @Test
    fun `a report under the rules is filled to the size of a full one, and one under none goes as it is, beside the others`() = runTest {
        pairWith(otherIsMain = true)
        val below = outbox(SyncRoutes.LinkPair)
        fun sent() = wire.sent.map { frame ->
            val items = JSONObject(frame.envelope).getString("body").let(::JSONObject).getJSONArray("items")
            (0 until items.length()).map { items.getJSONObject(it) }
        }.also { wire.sent.clear() }

        below.queueFor("d1", listOf(report("did:peer:r1", "did:peer:d1"), report("did:peer:r2", "did:peer:d2")))
        assertEquals(listOf(listOf(false, false)), sent().map { frame -> frame.map { it.has("pad") } })

        // Of a mailbox, so under the rules below Maximum too
        below.queueQuietFor("d1", listOf(report("did:peer:r3")))
        now += DAY
        below.flush()
        val reports = sent().map { it.single() }
        assertEquals(listOf("did:peer:r3"), reports.map { it.getString("root") })
        for (item in reports) {
            assertEquals(item.getString("root"), LinkItems.FULL_REPORT_BYTES, item.toString().length)
            assertEquals(setOf("t", "root", "did", "ik", "bundles", "pad"), item.keys().asSequence().toSet())
        }
    }

    @Test
    fun `a note to self reaches the mailboxes of two link pairs a gap apart at Maximum`() = runTest {
        pairWith(otherIsMain = false, ourLink = "did:mb:link")
        database.deviceDao().putOwnDevice(OwnDeviceEntity("d2", "Desk", "desktop", main = false, linkOurDid = "did:mb:link2", linkPeerDid = "did:peer:link-2b"))
        store.notes += "note"
        val outbox = outbox(twoChats, backgroundScope, ChatSpacing({ true }, Random(1)))

        outbox.sent("note", ENVELOPE, 1L)
        runCurrent()
        assertEquals(listOf("did:mb:link"), wire.sent.map { it.from })

        advanceTimeBy(AppConstants.Mailbox.CATCH_UP_GAP_MAX_MS)
        runCurrent()
        assertEquals(listOf("did:mb:link", "did:mb:link2"), wire.sent.map { it.from })
    }
}
