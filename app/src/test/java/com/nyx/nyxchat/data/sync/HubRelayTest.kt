package com.nyx.nyxchat.data.sync

import androidx.room.Room
import com.nyx.nyxchat.data.devices.DeviceDirectory
import com.nyx.nyxchat.data.local.database.TestAppDatabase
import com.nyx.nyxchat.data.local.database.entity.ConversationEntity
import com.nyx.nyxchat.data.local.database.entity.DeviceEntity
import com.nyx.nyxchat.data.local.database.entity.MessageTombstoneEntity
import com.nyx.nyxchat.data.local.database.entity.OwnDeviceEntity
import com.nyx.nyxchat.domain.control.ChatDeleteCodec
import com.nyx.nyxchat.domain.control.ProfileCodec
import com.nyx.nyxchat.domain.control.Revisions
import com.nyx.nyxchat.domain.model.DidCommTypes
import com.nyx.nyxchat.domain.sync.SyncItem
import com.nyx.nyxchat.domain.sync.SyncWire
import com.nyx.nyxchat.domain.whistle.MailboxHold
import kotlinx.coroutines.test.runTest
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

/** The main device between two linked ones: d1, whose items arrive, and d2, which hears of them. */
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class HubRelayTest {

    private companion object {
        const val NOW = 1_800_000_000_000L
        const val DAY = 24 * 60 * 60 * 1000L
        const val D1_IN_CHAT = "did:peer:d1-in-c1"
    }

    /** Each device has a mailbox of its own in each chat of [pairs]; [ROOT] is ours there. */
    private class Routes(val pairs: MutableMap<String, String>) : SyncRoutes {
        override fun perConversation() = true
        override suspend fun pairOf(device: OwnDeviceEntity, conversationId: String) = pairs[conversationId]?.let { ours -> ours to "did:mb:$conversationId-${device.id}" }
        override suspend fun conversationOf(from: String, to: String) = pairs.entries.firstOrNull { it.value == from && from == to }?.key
    }

    private lateinit var database: TestAppDatabase
    private val wire = RecordingWire()
    private val store = RecordingStore()
    private var now = NOW

    @Before
    fun setUp() = runTest {
        val direct = Executor { it.run() }
        database = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), TestAppDatabase::class.java)
            .allowMainThreadQueries()
            .setQueryExecutor(direct)
            .setTransactionExecutor(direct)
            .build()
        for (id in listOf("d1", "d2")) database.deviceDao().putOwnDevice(OwnDeviceEntity(id, id, "android", main = false, linkOurDid = "did:peer:ours-$id", linkPeerDid = "did:peer:link-$id"))
    }

    @After
    fun tearDown() {
        database.close()
    }

    private fun outbox(routes: SyncRoutes = SyncRoutes.LinkPair) = SyncOutbox(
        database.deviceDao(),
        DeviceDirectory(database.deviceDao()),
        store,
        wire,
        routes,
        mailboxes = MailboxHold(mailbox = { it.startsWith("did:mb:") }) { it.startsWith("did:mb:") },
    ) { now }

    private fun applier(outbox: SyncOutbox, routes: SyncRoutes = SyncRoutes.LinkPair, syncStore: SyncStore = store) = SyncApplier(database.deviceDao(), DeviceDirectory(database.deviceDao()), syncStore, routes, clock = { now }, takeName = outbox::takeName, passOn = outbox::passOn) { _, _ -> }

    private suspend fun SyncApplier.fromD1(vararg items: SyncItem) = apply("did:peer:link-d1", "did:peer:ours-d1", SyncWire.body(items.toList()))

    private suspend fun chatExists() = database.conversationDao().insertConversation(ConversationEntity(id = "c1", displayName = "n", participants = "[]", timestamp = 0, type = "DIRECT"))

    private fun sent(id: String, type: String = DidCommTypes.CHAT_MESSAGE, conv: String = "c1", body: String = "hi") = SyncItem.Sent(conv, JSONObject().put("id", id).put("type", type).put("body", body).put("created_time", NOW).toString())

    private fun conv(rev: Long, pinned: Boolean = true) = SyncItem.Conv("c1", rev, 0, pinned, false, false, "Ana")

    private suspend fun owed(device: String) = database.deviceDao().syncItemsOf(device).mapNotNull { SyncWire.parseItem(it.item) }

    private fun wired(items: List<SyncItem>) = items.map { SyncWire.encode(it).toString() }

    @Test
    fun `what one linked device sends reaches the other through the main one, once, and never goes back`() = runTest {
        val items = listOf(sent("m1"), SyncItem.Read("c1", 5, listOf("w1")), conv(NOW), SyncItem.LocalDelete("c1", listOf("w2")), SyncItem.Settings(NOW, "Ana", null))
        val applier = applier(outbox())

        applier.fromD1(*items.toTypedArray())
        applier.fromD1(*items.toTypedArray())

        assertEquals(wired(items), wired(owed("d2")))
        assertTrue(owed("d1").isEmpty())
        assertTrue("nothing leaves for it here", wire.sent.isEmpty())
    }

    @Test
    fun `a name goes on with its revision, and one far past our clock or older than ours does not`() = runTest {
        val applier = applier(outbox())
        store.nameRev = NOW

        applier.fromD1(SyncItem.Settings(NOW, "Far", "maximum", nameRev = NOW + Revisions.MAX_AHEAD_MS + 1))
        applier.fromD1(SyncItem.Settings(NOW + 1, "Old", null, nameRev = NOW - 1))
        assertTrue(owed("d2").isEmpty())
        assertEquals(null, store.name)

        // A device whose clock is some hours ahead is not shut out, and the level never goes on
        val hours = NOW + 5 * 60 * 60 * 1000
        applier.fromD1(SyncItem.Settings(NOW + 2, "Ana", "tor", nameRev = hours))

        assertEquals("Ana" to hours, store.name to store.nameRev)
        assertEquals(wired(listOf(SyncItem.Settings(NOW + 2, "Ana", null, nameRev = hours))), wired(owed("d2")))
    }

    @Test
    fun `a name taken here rewrites the one still queued, with its revision`() = runTest {
        val outbox = outbox()
        wire.held += "did:peer:link-d2"
        store.name = "Old"
        store.nameRev = 5
        outbox.settingsChanged("Old", null)

        applier(outbox).fromD1(SyncItem.Settings(NOW + 60_000, "Ana", null, nameRev = 9))

        val queued = owed("d2").single() as SyncItem.Settings
        assertEquals("Ana" to 9L, queued.name to queued.nameRev)
    }

    private fun jpeg(size: Int = 4) = ByteArray(size).also { bytes -> listOf(0xFF, 0xD8, 0xFF).forEachIndexed { i, byte -> bytes[i] = byte.toByte() } }

    @Test
    fun `a picture goes on as it was stored here, and one refused or far past our clock does not`() = runTest {
        val applier = applier(outbox())

        store.unreadablePictures = true
        applier.fromD1(SyncItem.Picture(null, NOW, jpeg()))
        store.unreadablePictures = false
        applier.fromD1(SyncItem.Picture("c1", NOW + Revisions.MAX_AHEAD_MS + 1, jpeg()))
        assertTrue(owed("d2").isEmpty())
        assertTrue(store.pictures.isEmpty())

        val hours = NOW + 5 * 60 * 60 * 1000
        applier.fromD1(SyncItem.Picture("c1", hours, jpeg()))
        applier.fromD1(SyncItem.Picture("c1", hours - 1, null))

        assertEquals(wired(listOf(SyncItem.Picture("c1", hours, jpeg() + ANEW))), wired(owed("d2").filterIsInstance<SyncItem.Picture>()))
        assertTrue("the older removal changed nothing", store.pictures["c1"] != null)
    }

    @Test
    fun `a picture changed here is queued above the picture's own rev, the newer in the older's place`() = runTest {
        val outbox = outbox()
        wire.held += listOf("did:peer:link-d1", "did:peer:link-d2")
        store.avatarRev = NOW + 60_000
        store.pictures[null] = jpeg()

        outbox.pictureChanged(null)
        store.pictures[null] = null
        outbox.pictureChanged(null)
        store.unknownChats += "group"
        outbox.pictureChanged("group")

        for (device in listOf("d1", "d2")) {
            val queued = owed(device).single() as SyncItem.Picture
            assertEquals(listOf(null, NOW + 60_001, null), listOf(queued.conv, queued.rev, queued.jpeg))
        }
    }

    @Test
    fun `the largest picture leaves in a frame of its own`() = runTest {
        val outbox = outbox()
        store.pictures[null] = jpeg(ProfileCodec.MAX_AVATAR_BYTES)
        outbox.queueQuietFor("d2", listOf(conv(NOW)))

        outbox.queueQuietFor("d2", listOf(SyncItem.Picture(null, NOW, store.pictures[null])))
        outbox.queueQuietFor("d2", listOf(SyncItem.Read("c1", 5)))
        outbox.flush()

        assertEquals(listOf(listOf("conv"), listOf("picture"), listOf("read")), wire.sent.map { frame -> frame.items.map { it.t } })
        assertTrue(wire.sent.all { it.envelope.toByteArray().size < 65_536 })
    }

    @Test
    fun `the picture switched off and the unread mark go with the act alone, and only as a switch off`() = runTest {
        val outbox = outbox()
        wire.held += listOf("did:peer:link-d1", "did:peer:link-d2")
        store.convs["c1"] = conv(0)

        outbox.conversationsChanged(listOf("c1"), shareAvatar = false)
        outbox.conversationsChanged(listOf("c1"), unread = true)
        outbox.conversationsChanged(listOf("c1"), shareAvatar = true)

        assertEquals(listOf(false to null, null to true, null to null), owed("d2").filterIsInstance<SyncItem.Conv>().map { it.shareAvatar to it.unread })
    }

    @Test
    fun `it leaves at a connection, on the other device's pair alone`() = runTest {
        val outbox = outbox()
        applier(outbox).fromD1(sent("m1"))

        outbox.flush()

        assertEquals(listOf("did:peer:link-d2"), wire.sent.map { it.to })
        assertEquals(listOf(SyncItem.SENT), wire.sent.single().items.map { it.t })
    }

    @Test
    fun `what the main device did not take is not passed on`() = runTest {
        val applier = applier(outbox())
        store.unknownChats += "c9"
        applier.fromD1(conv(NOW))
        database.deviceDao().syncItemsOf("d2").forEach { database.deviceDao().removeSyncItem(it.id) }

        applier.fromD1(
            conv(NOW - 1, pinned = false),
            sent("m1", conv = "c9"),
            SyncItem.Read("c9", 5),
            SyncItem.LocalDelete("c9", listOf("w1")),
            SyncItem.Conv("c9", NOW, 0, true, false, false, null),
            sent("m2", type = DidCommTypes.GROUP_MEMBERS),
            sent("m3", type = DidCommTypes.GROUP_REMOVE),
        )

        assertTrue(owed("d2").isEmpty())
    }

    @Test
    fun `a leave keeps its own path`() = runTest {
        applier(outbox()).fromD1(sent("m1", type = DidCommTypes.GROUP_LEAVE))

        assertEquals(listOf("c1"), store.sentStored.map { it.first })
        assertTrue(owed("d2").isEmpty())
    }

    @Test
    fun `a message deleted here meanwhile is not passed on`() = runTest {
        store.ourDids["c1"] = "did:peer:us"
        chatExists()
        database.messageDao().insertTombstone(MessageTombstoneEntity("did:peer:us", "m1", "c1", createdAt = NOW, purgeAt = null))

        applier(outbox()).fromD1(sent("m1"), sent("m2"))

        assertEquals(listOf("m2"), owed("d2").map { JSONObject((it as SyncItem.Sent).inner).getString("id") })
    }

    @Test
    fun `nothing passed on waits longer than thirty days`() = runTest {
        val outbox = outbox()
        wire.held += "did:peer:link-d2"
        // A chat that is here, or its state goes after the same wait anyway
        chatExists()
        applier(outbox).fromD1(sent("m1"), SyncItem.Read("c1", 5), conv(NOW), SyncItem.LocalDelete("c1", listOf("w2")), SyncItem.Settings(NOW, "Ana", null))
        outbox.queueQuietFor("d2", listOf(conv(NOW + 1, pinned = false)))

        now = NOW + 30 * DAY
        outbox.flush()
        assertEquals(6, owed("d2").size)
        now++
        outbox.flush()

        assertEquals("ours stays owed", wired(listOf(conv(NOW + 1, pinned = false))), wired(owed("d2")))
    }

    @Test
    fun `a passed on message whose timer ran out is not sent`() = runTest {
        val outbox = outbox()
        val timed = JSONObject().put("text", "gone soon").put("timer", JSONObject().put("secs", 30).put("rev", 1)).toString()
        applier(outbox).fromD1(sent("m1", body = timed), sent("m2"))

        now = NOW + 30_000
        outbox.flush()

        assertEquals(listOf("m2"), wire.sent.single().items.map { JSONObject((it as SyncItem.Sent).inner).getString("id") })
        assertTrue("the marks kept here do not leave", "relayed" !in wire.sent.single().envelope)
    }

    @Test
    fun `at Maximum a passed on item waits for its chat's own frame, whichever way it came`() = runTest {
        val routes = Routes(mutableMapOf("c1" to "did:mb:c1-root"))
        database.deviceDao().putDevice(DeviceEntity(D1_IN_CHAT, "did:mb:c1-root", ik = null, ownerDeviceId = "d1"))
        val outbox = outbox(routes)
        val applier = applier(outbox, routes)

        // Over the chat's mailboxes, and over the link pair
        applier.apply("did:mb:c1-root", "did:mb:c1-root", SyncWire.body(listOf(sent("m1"))), via = D1_IN_CHAT)
        applier.fromD1(sent("m2"))
        outbox.flush()

        assertTrue(wire.sent.isEmpty())
        assertTrue(owed("d1").isEmpty())
        assertEquals(2, owed("d2").size)

        outbox.sent("c1", """{"id":"own","type":"${DidCommTypes.CHAT_MESSAGE}","body":"x"}""", NOW)

        assertEquals(listOf("did:mb:c1-d2"), wire.sent.map { it.to }.filter { it.endsWith("d2") })
        assertEquals(3, wire.sent.single { it.to.endsWith("d2") }.items.size)
    }

    @Test
    fun `an item of a device we cannot name is taken and passed on to nobody`() = runTest {
        val routes = Routes(mutableMapOf("c1" to "did:mb:c1-root"))

        applier(outbox(routes), routes).apply("did:mb:c1-root", "did:mb:c1-root", SyncWire.body(listOf(sent("m1"))), via = "did:peer:unknown")

        assertEquals(1, store.sentStored.size)
        assertTrue(owed("d1").isEmpty() && owed("d2").isEmpty())
    }

    @Test
    fun `at Maximum a chat a linked device deleted takes its mailboxes along to the other`() = runTest {
        val routes = Routes(mutableMapOf("c1" to "did:mb:c1-root"))
        val deleting = object : SyncStore by store {
            override suspend fun storeSent(conversationId: String, inner: JSONObject): Boolean {
                routes.pairs.remove(conversationId)
                return true
            }
        }
        val outbox = outbox(routes)

        applier(outbox, routes, deleting).fromD1(sent("m1", type = ChatDeleteCodec.TYPE_CHAT_DELETE, body = "{}"))
        outbox.fromMailbox("did:mb:c1-root", queuedBy = NOW)

        assertEquals(listOf("did:mb:c1-root" to "did:mb:c1-d2"), wire.sent.map { it.from to it.to })
        assertEquals(1, JSONObject(wire.sent.single().envelope).getJSONObject("body").getJSONArray("items").length())
        assertTrue(!wire.sent.single().envelope.contains("\"via\""))
    }
}
