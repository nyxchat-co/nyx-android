package com.nyx.nyxchat.data.sync

import android.database.sqlite.SQLiteFullException
import androidx.room.Room
import com.nyx.nyxchat.data.devices.DeviceDirectory
import com.nyx.nyxchat.data.local.database.TestAppDatabase
import com.nyx.nyxchat.data.local.database.entity.ConversationEntity
import com.nyx.nyxchat.data.local.database.entity.OwnDeviceEntity
import com.nyx.nyxchat.data.local.database.entity.SyncRevEntity
import com.nyx.nyxchat.data.local.database.mapper.ConversationMapper
import com.nyx.nyxchat.domain.control.ChatDeleteCodec
import com.nyx.nyxchat.domain.control.ControlWire
import com.nyx.nyxchat.domain.control.WireResult
import com.nyx.nyxchat.domain.devices.ContactRow
import com.nyx.nyxchat.domain.devices.LinkItems
import com.nyx.nyxchat.domain.devices.MainReplacedGuard
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.model.DidCommTypes
import com.nyx.nyxchat.domain.model.MessageId
import com.nyx.nyxchat.domain.sync.HeardAction
import com.nyx.nyxchat.domain.sync.SyncItem
import com.nyx.nyxchat.domain.sync.SyncWire
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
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
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doSuspendableAnswer
import org.mockito.kotlin.mock
import org.mockito.kotlin.spy
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.concurrent.Executor

@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class SyncOutboxTest {

    private companion object {
        const val CONV = "c1"
        const val OUR_LINK = "did:peer:link-ours"
        const val PEER_LINK = "did:peer:link-theirs"
        const val NOW = 1_800_000_000_000L
        const val ENVELOPE = """{"id":"5f0b1c52-6a39-4f5e-9d0b-7c2d4a1e8b11","type":"https://example.org/protocols/basic/1.0/message","from":"did:peer:a","to":["did:peer:b"],"body":"hello"}"""
    }

    private lateinit var database: TestAppDatabase
    private lateinit var outbox: SyncOutbox
    private val wire = RecordingWire()
    private val store = RecordingStore()
    private var now = NOW

    @Before
    fun setUp() {
        val direct = Executor { it.run() }
        database = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), TestAppDatabase::class.java)
            .allowMainThreadQueries()
            .setQueryExecutor(direct)
            .setTransactionExecutor(direct)
            .build()
        outbox = SyncOutbox(database.deviceDao(), DeviceDirectory(database.deviceDao()), store, wire) { now++ }
    }

    @After
    fun tearDown() {
        database.close()
    }

    /** The other device of the account; [otherIsMain] says this device is the linked one. */
    private suspend fun pairWith(otherIsMain: Boolean, id: String = "d1", link: String = PEER_LINK) {
        database.deviceDao().putOwnDevice(OwnDeviceEntity(id, "Laptop", "desktop", main = otherIsMain, linkOurDid = OUR_LINK, linkPeerDid = link))
    }

    private suspend fun owed() = database.deviceDao().syncItemsOf("d1").map { JSONObject(it.item).getString("t") }

    @Test
    fun `a sent item names when its message left, beside the inner message and not in it`() = runTest {
        pairWith(otherIsMain = true)

        outbox.sent(CONV, ENVELOPE, NOW, sentAt = NOW + 5)
        outbox.flush()

        val item = wire.sent.flatMap { it.items }.filterIsInstance<SyncItem.Sent>().single()
        assertEquals(NOW + 5, item.sentAt)
        assertFalse(JSONObject(item.inner).has("sent_at"))
    }

    @Test
    fun `the times kept for a group's ring key go with its chat at a pass`() = runTest {
        pairWith(otherIsMain = false)
        val dao = database.deviceDao()
        database.conversationDao().insertConversation(
            ConversationMapper.toEntity(Conversation("kept", "kept", emptyList(), null, 0, false, 0L, 0L, ConversationType.GROUP, ConversationStatus.ACTIVE, null)),
        )
        val scopes = listOf("ring-key:kept", "ring-key-wait:kept", "ring-key-last", "ring-key:gone", "ring-key-wait:gone")
        scopes.forEach { dao.putRev(SyncRevEntity(it, 1)) }

        outbox.flush()

        assertEquals(listOf(true, true, true, false, false), scopes.map { dao.revOf(it) != null })
    }

    @Test
    fun `an account of one device stores nothing and sends nothing`() = runTest {
        outbox.sent(CONV, ENVELOPE, NOW)
        outbox.read(CONV, NOW)
        outbox.conversationsChanged(listOf(CONV))
        outbox.flush()

        assertTrue(wire.sent.isEmpty())
        assertTrue(database.deviceDao().syncItemsOf("d1").isEmpty())
    }

    @Test
    fun `what is queued behind an acknowledged message or with other rows fails when it cannot be stored, and the rest stays quiet`() = runTest {
        pairWith(otherIsMain = false)
        val dao = spy(database.deviceDao())
        doAnswer { throw SQLiteFullException("database or disk is full (code 13 SQLITE_FULL)") }.whenever(dao).enqueueSync(any())
        val outbox = SyncOutbox(dao, DeviceDirectory(dao), store, wire) { NOW }
        val item = SyncItem.LocalDelete(CONV, listOf("w1"))
        val calls = listOf<Pair<Boolean, suspend () -> Unit>>(
            true to { outbox.relay(CONV, "did:peer:them", NOW, JSONObject().put("id", "m1").toString(), database.deviceDao().ownDevices()) },
            true to { outbox.queueQuiet(item) },
            true to { outbox.queueQuietFor("d1", listOf(item)) },
            false to { outbox.queue(item) },
            false to { outbox.queueFor("d1", listOf(item)) },
        )

        for ((index, call) in calls.withIndex()) assertEquals("call $index", call.first, runCatching { call.second() }.isFailure)
    }

    @Test
    fun `a sent message leaves over the link pair as the inner message and is removed once ACKed`() = runTest {
        pairWith(otherIsMain = false)

        outbox.sent(CONV, ENVELOPE, NOW)

        val frame = wire.sent.single()
        assertEquals(OUR_LINK, frame.from)
        assertEquals(PEER_LINK, frame.to)
        val item = frame.items.single() as SyncItem.Sent
        assertEquals(CONV, item.conv)
        val inner = JSONObject(item.inner)
        assertEquals("hello", inner.getString("body"))
        assertEquals(NOW, inner.getLong("created_time"))
        assertEquals(false, inner.has("from"))
        assertTrue(owed().isEmpty())
    }

    @Test
    fun `a note leaves as a sent item of the note's sync id, with no contact announced`() = runTest {
        pairWith(otherIsMain = false)
        store.notes += CONV

        outbox.sent(CONV, ENVELOPE, NOW)

        val item = wire.sent.single().items.single() as SyncItem.Sent
        assertEquals(Conversation.NOTE_TO_SELF_SYNC_ID, item.conv)
        assertEquals("hello", JSONObject(item.inner).getString("body"))
    }

    @Test
    fun `a note deleted here is deleted on the other devices under the note's sync id`() = runTest {
        pairWith(otherIsMain = false)
        store.notes += CONV

        outbox.localDelete(CONV, listOf("w1"))
        outbox.flush()

        val item = wire.sent.single().items.single() as SyncItem.LocalDelete
        assertEquals(Conversation.NOTE_TO_SELF_SYNC_ID, item.conv)
        assertEquals(listOf("w1"), item.ids)
    }

    @Test
    fun `a queued word of a ring is dropped at a pass while Tor is in use, and nothing leaves where it cannot be`() = runTest {
        pairWith(otherIsMain = false)
        var tor = false
        val word = SyncItem.Sent(CONV, JSONObject().put("id", "m1").put("type", DidCommTypes.GCALL_HANDLED).put("body", "{}").toString())
        val dao = spy(database.deviceDao())
        val outbox = SyncOutbox(dao, DeviceDirectory(dao), store, wire, torInUse = { tor }) { now++ }
        wire.result = WireResult.HELD
        outbox.queue(word)
        outbox.sent(CONV, ENVELOPE, NOW)
        assertEquals(listOf("sent", "sent"), owed())
        wire.sent.clear()
        wire.result = WireResult.ACKED

        tor = true
        doAnswer { throw SQLiteFullException("full") }.whenever(dao).removeCallWords()
        outbox.flush()
        assertTrue(wire.sent.isEmpty())

        doAnswer { runBlocking { database.deviceDao().removeCallWords() } }.whenever(dao).removeCallWords()
        outbox.flush()

        val sent = wire.sent.single().items.single() as SyncItem.Sent
        assertEquals("https://example.org/protocols/basic/1.0/message", JSONObject(sent.inner).getString("type"))
        assertTrue(owed().isEmpty())
    }

    @Test
    fun `an item stays owed while the wire cannot send, and goes at the next pass`() = runTest {
        pairWith(otherIsMain = false)
        wire.result = WireResult.HELD

        outbox.sent(CONV, ENVELOPE, NOW)
        assertEquals(listOf("sent"), owed())

        wire.result = WireResult.ACKED
        outbox.flush()

        assertTrue(owed().isEmpty())
        assertEquals(2, wire.sent.size)
    }

    @Test
    fun `a read waits in the outbox for a user frame or a connect and never leaves alone`() = runTest {
        pairWith(otherIsMain = false)

        outbox.read(CONV, NOW)
        assertTrue(wire.sent.isEmpty())
        assertEquals(listOf("read"), owed())

        outbox.sent(CONV, ENVELOPE, NOW)

        assertEquals(listOf("read", "sent"), wire.sent.single().items.map { it.t })
    }

    @Test
    fun `below Maximum a read and a mute leave on their own after the debounce, in one frame`() = runTest {
        pairWith(otherIsMain = false)
        val prompt = SyncOutbox(database.deviceDao(), DeviceDirectory(database.deviceDao()), store, wire, scope = backgroundScope) { now++ }

        prompt.read(CONV, NOW)
        prompt.conversationsChanged(listOf(CONV))
        advanceTimeBy(SyncOutbox.FLUSH_DEBOUNCE_MS - 1)
        assertTrue(wire.sent.isEmpty())
        advanceTimeBy(2)

        assertEquals(listOf("read"), wire.sent.single().items.map { it.t })
    }

    @Test
    fun `a read made while a frame is on its way leaves after a debounce of its own`() = runTest {
        pairWith(otherIsMain = false)
        val slow = object : ControlWire {
            override suspend fun send(envelope: String, from: String, to: String, dial: Boolean): WireResult {
                delay(SyncOutbox.FLUSH_DEBOUNCE_MS)
                return wire.send(envelope, from, to, dial)
            }
        }
        val prompt = SyncOutbox(database.deviceDao(), DeviceDirectory(database.deviceDao()), store, slow, scope = backgroundScope) { now++ }

        prompt.read(CONV, NOW)
        advanceTimeBy(SyncOutbox.FLUSH_DEBOUNCE_MS + 1)
        prompt.read("other", NOW)
        advanceTimeBy(SyncOutbox.FLUSH_DEBOUNCE_MS * 3)

        assertEquals(listOf(CONV, "other"), wire.sent.flatMap { it.items }.map { (it as SyncItem.Read).conv })
    }

    @Test
    fun `at Maximum a read still waits for a frame of its chat`() = runTest {
        pairWith(otherIsMain = false)
        val perChat = object : SyncRoutes {
            override fun perConversation() = true

            override suspend fun pairOf(device: OwnDeviceEntity, conversationId: String) = OUR_LINK to PEER_LINK

            override suspend fun conversationOf(from: String, to: String): String? = null
        }
        val quiet = SyncOutbox(database.deviceDao(), DeviceDirectory(database.deviceDao()), store, wire, perChat, scope = backgroundScope) { now++ }

        quiet.read(CONV, NOW)
        advanceTimeBy(SyncOutbox.FLUSH_DEBOUNCE_MS * 5)

        assertTrue(wire.sent.isEmpty())
    }

    @Test
    fun `a read goes at a connect`() = runTest {
        pairWith(otherIsMain = false)
        outbox.read(CONV, NOW)

        outbox.flush()

        assertEquals(listOf("read"), wire.sent.single().items.map { it.t })
        assertTrue(owed().isEmpty())
    }

    @Test
    fun `the same item is not queued twice`() = runTest {
        pairWith(otherIsMain = false)
        wire.result = WireResult.HELD

        outbox.sent(CONV, ENVELOPE, NOW)
        outbox.sent(CONV, ENVELOPE, NOW)

        assertEquals(listOf("sent"), owed())
    }

    @Test
    fun `a chat change goes out with its state and a rev above the last one`() = runTest {
        pairWith(otherIsMain = false)
        store.convs[CONV] = SyncItem.Conv(CONV, 0, Long.MAX_VALUE, pinned = true, archived = false, blocked = false, nickname = "Ana")

        outbox.conversationsChanged(listOf(CONV))
        outbox.conversationsChanged(listOf(CONV))
        outbox.flush()

        val items = wire.sent.flatMap { it.items }.filterIsInstance<SyncItem.Conv>()
        assertEquals(2, items.size)
        assertTrue(items[1].rev > items[0].rev)
        assertEquals(Long.MAX_VALUE, items[0].muteUntil)
        assertEquals("Ana", items[0].nickname)
    }

    @Test
    fun `of two changes of one chat made at once the newest state has the highest rev`() = runTest {
        pairWith(otherIsMain = false)
        val gate = CompletableDeferred<Unit>()
        var held = false
        val slow = object : SyncStore by store {
            override suspend fun conversationState(conversationId: String) = store.conversationState(conversationId).also {
                if (!held) {
                    held = true
                    gate.await()
                }
            }
        }
        val outbox = SyncOutbox(database.deviceDao(), DeviceDirectory(database.deviceDao()), slow, wire) { now++ }
        store.convs[CONV] = SyncItem.Conv(CONV, 0, Long.MAX_VALUE, pinned = false, archived = false, blocked = false, nickname = null)
        val muting = launch { outbox.conversationsChanged(listOf(CONV)) }
        runCurrent()

        store.convs[CONV] = SyncItem.Conv(CONV, 0, Long.MAX_VALUE, pinned = true, archived = false, blocked = false, nickname = null)
        val pinning = launch { outbox.conversationsChanged(listOf(CONV)) }
        runCurrent()
        gate.complete(Unit)
        joinAll(muting, pinning)

        val queued = database.deviceDao().syncItemsOf("d1").map { SyncWire.parseItem(it.item) as SyncItem.Conv }
        assertTrue(queued.maxBy { it.rev }.pinned)
    }

    @Test
    fun `of two settings changes made at once the queued item keeps both under the higher rev`() = runTest {
        pairWith(otherIsMain = false)
        val gate = CompletableDeferred<Unit>()
        var held = false
        val directory = mock<DeviceDirectory> {
            onBlocking { isMain() } doSuspendableAnswer {
                if (!held) {
                    held = true
                    gate.await()
                }
                true
            }
        }
        val outbox = SyncOutbox(database.deviceDao(), directory, store, wire) { now++ }
        val naming = async { outbox.settingsChanged(name = "Ana") }
        runCurrent()

        val raising = async { outbox.settingsChanged(level = "tor") }
        runCurrent()
        gate.complete(Unit)
        naming.await()
        val later = raising.await()

        val queued = database.deviceDao().syncItemsOf("d1").map { SyncWire.parseItem(it.item) as SyncItem.Settings }.single()
        assertEquals(Triple("Ana", "tor", later), Triple(queued.name, queued.level, queued.rev))
    }

    @Test
    fun `a linked device's rename reaches a queued item that a change of ours is replacing`() = runTest {
        pairWith(otherIsMain = false)
        wire.result = WireResult.HELD
        val gate = CompletableDeferred<Unit>()
        val dao = spy(database.deviceDao())
        doSuspendableAnswer {
            gate.await()
            database.deviceDao().removeSyncItem(it.getArgument(0))
        }.whenever(dao).removeSyncItem(any())
        val outbox = SyncOutbox(dao, DeviceDirectory(dao), store, wire) { now++ }
        val applier = SyncApplier(dao, DeviceDirectory(dao), store, clock = { now }, takeName = outbox::takeName) { _, _ -> }
        outbox.settingsChanged(name = "Ana")
        val raising = launch { outbox.settingsChanged(level = "tor") }
        runCurrent()

        val rename = JSONObject().put("t", "settings").put("rev", now + 1_000).put("name", "Bo")
        val renaming = launch { applier.apply(PEER_LINK, OUR_LINK, JSONObject().put("items", JSONArray(listOf(rename)))) }
        runCurrent()
        gate.complete(Unit)
        joinAll(raising, renaming)

        val queued = database.deviceDao().syncItemsOf("d1").map { SyncWire.parseItem(it.item) as SyncItem.Settings }.single()
        assertEquals("Bo" to "tor", queued.name to queued.level)
    }

    @Test
    fun `a change of ours that comes late queues the name and level in force, not the ones it was told`() = runTest {
        pairWith(otherIsMain = false)
        wire.result = WireResult.HELD
        store.name = "Bea"
        store.level = "tor"

        outbox.settingsChanged(name = "Ana")
        outbox.levelByItself("standard")

        val queued = database.deviceDao().syncItemsOf("d1").map { SyncWire.parseItem(it.item) as SyncItem.Settings }.single()
        assertEquals("Bea" to "tor", queued.name to queued.level)
        assertEquals("tor", outbox.toldLevel())
    }

    @Test
    fun `a name another device gave is not taken back by a change of ours made while it is written`() = runTest {
        pairWith(otherIsMain = false)
        wire.result = WireResult.HELD
        val gate = CompletableDeferred<Unit>()
        store.name = "Ana"
        val slow = object : SyncStore by store {
            override suspend fun setDisplayName(name: String, rev: Long?): Boolean {
                gate.await()
                return store.setDisplayName(name, rev)
            }
        }
        val outbox = SyncOutbox(database.deviceDao(), DeviceDirectory(database.deviceDao()), slow, wire) { now++ }
        val applier = SyncApplier(database.deviceDao(), DeviceDirectory(database.deviceDao()), slow, clock = { now }, takeName = outbox::takeName) { _, _ -> }
        val rename = JSONObject().put("t", "settings").put("rev", now + 1_000).put("name", "Bea")
        val renaming = launch { applier.apply(PEER_LINK, OUR_LINK, JSONObject().put("items", JSONArray(listOf(rename)))) }
        runCurrent()

        val saving = launch { outbox.settingsChanged(name = "Ana") }
        runCurrent()
        gate.complete(Unit)
        joinAll(renaming, saving)

        val queued = database.deviceDao().syncItemsOf("d1").map { SyncWire.parseItem(it.item) as SyncItem.Settings }.single()
        assertEquals("Bea", queued.name)
    }

    @Test
    fun `a rev stored past our clock is not built on`() = runTest {
        pairWith(otherIsMain = false)
        database.deviceDao().putRev(SyncRevEntity("${SyncOutbox.CONV_SCOPE}$CONV", Long.MAX_VALUE - 1))
        store.convs[CONV] = SyncItem.Conv(CONV, 0, 0, pinned = true, archived = false, blocked = false, nickname = null)

        outbox.conversationsChanged(listOf(CONV))
        outbox.flush()

        val rev = wire.sent.flatMap { it.items }.filterIsInstance<SyncItem.Conv>().single().rev
        assertTrue("$rev", rev in 1..now)
    }

    @Test
    fun `a linked device queues no item the main device alone sends, and the main device does`() = runTest {
        pairWith(otherIsMain = true)

        outbox.relay(CONV, "did:peer:peer", NOW, """{"id":"5f0b1c52-6a39-4f5e-9d0b-7c2d4a1e8b11","type":"t","body":"b"}""", database.deviceDao().ownDevices())
        assertTrue(wire.sent.isEmpty())
        assertTrue(owed().isEmpty())

        database.deviceDao().putOwnDevice(OwnDeviceEntity("d1", "Phone", "android", main = false, linkOurDid = OUR_LINK, linkPeerDid = PEER_LINK))
        outbox.relay(CONV, "did:peer:peer", NOW, """{"id":"5f0b1c52-6a39-4f5e-9d0b-7c2d4a1e8b11","type":"t","body":"b"}""", database.deviceDao().ownDevices())
        outbox.flush()

        assertEquals(listOf("recv"), wire.sent.single().items.map { it.t })
    }

    @Test
    fun `a delete for me leaves with the wire ids read before the rows went`() = runTest {
        pairWith(otherIsMain = false)

        val wireIds = outbox.wireIdsOf(CONV, listOf("m1", "m2"))
        outbox.localDelete(CONV, wireIds)
        outbox.flush()

        val item = wire.sent.single().items.single() as SyncItem.LocalDelete
        assertEquals(listOf("wire-m1", "wire-m2"), item.ids)
    }

    @Test
    fun `a settings change goes out with what changed`() = runTest {
        pairWith(otherIsMain = false)

        outbox.settingsChanged(name = "Ana")
        outbox.flush()

        val item = wire.sent.single().items.single() as SyncItem.Settings
        assertEquals("Ana", item.name)
        assertEquals(null, item.level)
        assertTrue("a main device says it keeps reports, whatever the item tells", item.holdsUnmoved)
    }

    @Test
    fun `a linked device's settings say nothing of keeping reports`() = runTest {
        pairWith(otherIsMain = true)

        outbox.settingsChanged(name = "Ana")
        outbox.flush()

        assertFalse((wire.sent.single().items.single() as SyncItem.Settings).holdsUnmoved)
    }

    @Test
    fun `a level told by itself is one above the rev held, without the clock, and is noted as told`() = runTest {
        pairWith(otherIsMain = false)
        wire.result = WireResult.HELD
        val dao = database.deviceDao()
        assertEquals(null, outbox.toldLevel())

        assertEquals(1L, outbox.levelByItself("tor"))
        assertEquals("tor", outbox.toldLevel())
        dao.putRev(SyncRevEntity(SyncOutbox.SETTINGS_SCOPE, 40))
        assertEquals(41L, outbox.levelByItself("maximum"))
        assertEquals("maximum", outbox.toldLevel())
        // A change the person makes takes the clock, and is told as well
        val byPerson = checkNotNull(outbox.settingsChanged(level = "standard"))
        assertTrue(byPerson >= NOW)
        assertEquals("standard", outbox.toldLevel())
        assertEquals(byPerson + 1, outbox.levelByItself("standard"))
        // A rev held past the ceiling counts for nothing, and the clock is taken
        dao.putRev(SyncRevEntity(SyncOutbox.SETTINGS_SCOPE, NOW + 400L * 24 * 60 * 60 * 1000))
        assertTrue(checkNotNull(outbox.levelByItself("tor")) in NOW..NOW + 1_000)
    }

    @Test
    fun `a settings change keeps the name or level still queued and replaces the queued item`() = runTest {
        pairWith(otherIsMain = false)
        wire.result = WireResult.HELD

        outbox.settingsChanged(name = "Ana")
        outbox.settingsChanged(level = "tor")
        outbox.settingsChanged(level = "maximum")

        val queued = database.deviceDao().syncItemsOf("d1").map { SyncWire.parseItem(it.item) as SyncItem.Settings }
        assertEquals(1, queued.size)
        assertEquals("Ana", queued.single().name)
        assertEquals("maximum", queued.single().level)
    }

    @Test
    fun `reads of one chat wait as one, up to the latest time and with the messages of all`() = runTest {
        pairWith(otherIsMain = false)

        outbox.read(CONV, NOW, listOf("w1"))
        outbox.read(CONV, NOW + 5, listOf("w3"))
        outbox.read(CONV, NOW + 2, listOf("w2"))
        outbox.read("c2", NOW)

        val reads = database.deviceDao().syncItemsOf("d1").map { SyncWire.parseItem(it.item) as SyncItem.Read }
        assertEquals(listOf(CONV to NOW + 5, "c2" to NOW), reads.map { it.conv to it.until })
        assertEquals(setOf("w1", "w2", "w3") to emptySet<String>(), reads.first().ids!!.toSet() to reads.last().ids!!.toSet())
    }

    @Test
    fun `a read names the newest 500 messages, and fewer when their ids are long`() = runTest {
        pairWith(otherIsMain = false)
        fun ids(range: IntRange) = range.map { "id$it" }
        val long = (1..500).map { "$it".padEnd(MessageId.MAX_CHARS, '"') }

        outbox.read(CONV, NOW, ids(1..400))
        outbox.read(CONV, NOW + 1, ids(401..600))
        outbox.read("c2", NOW, long.take(250))
        outbox.read("c2", NOW + 1, long.drop(250))

        val rows = database.deviceDao().syncItemsOf("d1").map { it.item }
        val (short, cut) = rows.map { (SyncWire.parseItem(it) as SyncItem.Read).ids!! }
        assertEquals(ids(101..600), short)
        assertTrue(cut.isNotEmpty() && cut == long.takeLast(cut.size))
        assertTrue(rows.all { it.length <= SyncWire.MAX_READ_BYTES })
    }

    @Test
    fun `a chat deleted for everyone leaves as a chat-delete for the chat`() = runTest {
        pairWith(otherIsMain = false)

        outbox.chatDeleted(CONV)

        val item = wire.sent.single().items.single() as SyncItem.Sent
        assertEquals(CONV, item.conv)
        assertEquals(ChatDeleteCodec.TYPE_CHAT_DELETE, JSONObject(item.inner).getString("type"))
    }

    @Test
    fun `a structured body goes out as text`() = runTest {
        pairWith(otherIsMain = false)

        outbox.sent(CONV, JSONObject(ENVELOPE).put("body", JSONObject().put("id", "w1")).toString(), NOW)

        assertEquals("""{"id":"w1"}""", JSONObject((wire.sent.single().items.single() as SyncItem.Sent).inner).get("body"))
    }

    @Test
    fun `a removal and a leave go out as the frames a member gets`() = runTest {
        pairWith(otherIsMain = false)

        outbox.memberRemoved(CONV, "did:peer:carol")
        outbox.groupLeft(CONV, erase = true)
        assertTrue("called in a transaction", wire.sent.isEmpty())
        outbox.flushChat(CONV)

        val inners = wire.sent.flatMap { it.items }.map { JSONObject((it as SyncItem.Sent).inner) }
        assertEquals(listOf(DidCommTypes.GROUP_REMOVE, DidCommTypes.GROUP_LEAVE), inners.map { it.getString("type") })
        val bodies = inners.map { JSONObject(it.getString("body")) }
        assertEquals(CONV to "did:peer:carol", bodies[0].getString("group_id") to bodies[0].getString("did"))
        assertEquals(CONV to true, bodies[1].getString("group_id") to bodies[1].getBoolean("erase"))
    }

    @Test
    fun `the main device alone passes on what another device did, with the id and time it came with`() = runTest {
        val heard = HeardAction("5f0b1c52-6a39-4f5e-9d0b-7c2d4a1e8b11", NOW - 5)
        pairWith(otherIsMain = false)
        outbox.groupLeft(CONV, erase = false, heard)
        outbox.flushChat(CONV)
        val inner = JSONObject((wire.sent.single().items.single() as SyncItem.Sent).inner)
        assertEquals(heard, HeardAction(inner.getString("id"), inner.getLong("created_time")))

        pairWith(otherIsMain = true)
        outbox.memberRemoved(CONV, "did:peer:carol", heard)
        outbox.groupLeft(CONV, erase = false, heard)
        assertTrue(owed().isEmpty())
    }

    @Test
    fun `the main device alone queues the member list its members got, and a linked one never does`() = runTest {
        pairWith(otherIsMain = false)
        outbox.rosterSent(CONV, JSONObject(ENVELOPE).put("type", DidCommTypes.GROUP_MEMBERS).toString())
        assertTrue("called under a lock", wire.sent.isEmpty())
        outbox.flushChat(CONV)
        assertEquals(DidCommTypes.GROUP_MEMBERS, JSONObject((wire.sent.single().items.single() as SyncItem.Sent).inner).getString("type"))

        pairWith(otherIsMain = true)
        outbox.rosterSent(CONV, ENVELOPE)
        assertTrue(owed().isEmpty())
    }

    @Test
    fun `a frame refused for good drops its items`() = runTest {
        pairWith(otherIsMain = false)
        wire.result = WireResult.REFUSED

        outbox.sent(CONV, ENVELOPE, NOW)

        assertTrue(owed().isEmpty())
    }

    @Test
    fun `a chat, a delete for me, a setting and a relayed message wait for a user frame or a connect`() = runTest {
        pairWith(otherIsMain = false)
        store.convs[CONV] = SyncItem.Conv(CONV, 0, 0, pinned = true, archived = false, blocked = false, nickname = null)

        outbox.conversationsChanged(listOf(CONV))
        outbox.localDelete(CONV, listOf("w1"))
        outbox.settingsChanged(name = "Ana")

        assertTrue(wire.sent.isEmpty())
        assertEquals(listOf("conv", "local-delete", "settings"), owed())
    }

    @Test
    fun `a relayed message waits behind the inbound frame that brought it`() = runTest {
        database.deviceDao().putOwnDevice(OwnDeviceEntity("d1", "Phone", "android", main = false, linkOurDid = OUR_LINK, linkPeerDid = PEER_LINK))

        outbox.relay(CONV, "did:peer:peer", NOW, """{"id":"5f0b1c52-6a39-4f5e-9d0b-7c2d4a1e8b11","type":"t","body":"b"}""", database.deviceDao().ownDevices())

        assertTrue(wire.sent.isEmpty())
        assertEquals(listOf("recv"), owed())
    }

    @Test
    fun `nothing leaves while the main device is thought replaced`() = runTest {
        pairWith(otherIsMain = true)
        val replaced = object : MainReplacedGuard {
            override val isReplaced = kotlinx.coroutines.flow.MutableStateFlow(true)
            override fun markReplaced() = Unit
            override fun confirm() = Unit
        }
        val held = SyncOutbox(database.deviceDao(), DeviceDirectory(database.deviceDao()), store, wire, SyncRoutes.LinkPair, replaced) { now++ }

        held.sent(CONV, ENVELOPE, NOW)
        held.flush()

        assertTrue(wire.sent.isEmpty())
        assertEquals(listOf("sent"), owed())

        replaced.isReplaced.value = false
        held.flush()

        assertEquals(listOf("sent"), wire.sent.single().items.map { it.t })
    }

    @Test
    fun `a chat made after linking is announced ahead of its first message, and a chat the link carried is not`() = runTest {
        pairWith(otherIsMain = true)
        val chats = mutableListOf(ContactRow("old", LinkItems.KIND_DIRECT, "Old", emptyList()))
        val source = object : ContactSource {
            override suspend fun chats(only: String?) = chats.map { it.conv }.filter { only == null || it == only }

            override suspend fun rows(conversation: String) = chats.firstOrNull { it.conv == conversation }

            override suspend fun file(items: List<ContactRow>, fromMain: Boolean): List<String> = emptyList()
        }
        val announcing = SyncOutbox(database.deviceDao(), DeviceDirectory(database.deviceDao()), store, wire, SyncRoutes.LinkPair, MainReplacedGuard.None, source) { now++ }

        announcing.flush()
        assertTrue(wire.sent.isEmpty())

        chats += ContactRow("fresh", LinkItems.KIND_GROUP, "Fresh", emptyList())
        database.conversationDao().insertConversation(ConversationEntity(id = "fresh", displayName = "Fresh", participants = "[]", timestamp = 1L, status = "ACTIVE", type = "GROUP"))
        announcing.sent("fresh", ENVELOPE, NOW)

        val items = wire.sent.single().items
        assertEquals(listOf("contact", "sent"), items.map { it.t })
        assertEquals("fresh", LinkItems.parseContact(items.first() as SyncItem.Other)!!.single().conv)

        announcing.sent("fresh", ENVELOPE.replace("5f0b1c52", "6a0b1c52"), NOW)
        assertEquals(listOf("sent"), wire.sent.last().items.map { it.t })

        announcing.joined("fresh")
        announcing.flush()
        assertEquals("a group joined again is told of again", listOf("contact"), wire.sent.last().items.map { it.t })
    }

    @Test
    fun `no chat counts as told while the join is still filing its snapshot`() = runTest {
        pairWith(otherIsMain = true)
        var joining = true
        val chats = mutableListOf(ContactRow("old", LinkItems.KIND_DIRECT, "Old", emptyList()))
        val source = object : ContactSource {
            override suspend fun chats(only: String?) = chats.map { it.conv }.filter { only == null || it == only }

            override suspend fun rows(conversation: String) = chats.firstOrNull { it.conv == conversation }

            override suspend fun file(items: List<ContactRow>, fromMain: Boolean): List<String> = emptyList()
        }
        val announcing = SyncOutbox(database.deviceDao(), DeviceDirectory(database.deviceDao()), store, wire, SyncRoutes.LinkPair, MainReplacedGuard.None, source, joining = { joining }) { now++ }

        announcing.flush()
        assertEquals(null, database.deviceDao().revOf(SyncOutbox.CONTACT_SEEDED))

        joining = false
        announcing.flush()

        assertEquals(1L, database.deviceDao().revOf(SyncOutbox.CONTACT_SEEDED))
        assertTrue(wire.sent.isEmpty())
    }

    @Test
    fun `a flush with every chat already announced reads no rows`() = runTest {
        pairWith(otherIsMain = true)
        val chats = (1..5).map { ContactRow("chat$it", LinkItems.KIND_DIRECT, "Chat $it", emptyList()) }
        var reads = 0
        val source = object : ContactSource {
            override suspend fun chats(only: String?) = chats.map { it.conv }

            override suspend fun rows(conversation: String): ContactRow? {
                reads++
                return chats.firstOrNull { it.conv == conversation }
            }

            override suspend fun file(items: List<ContactRow>, fromMain: Boolean): List<String> = emptyList()
        }
        val announcing = SyncOutbox(database.deviceDao(), DeviceDirectory(database.deviceDao()), store, wire, SyncRoutes.LinkPair, MainReplacedGuard.None, source) { now++ }

        announcing.flush()
        announcing.flush()

        assertEquals(0, reads)
    }
}
