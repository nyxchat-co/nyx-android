package com.nyx.nyxchat.data.sync

import androidx.room.Room
import com.nyx.nyxchat.data.devices.DeviceDirectory
import com.nyx.nyxchat.data.local.database.TestAppDatabase
import com.nyx.nyxchat.data.local.database.dao.MAIN_HOLDS_SCOPE
import com.nyx.nyxchat.data.local.database.entity.DeviceEntity
import com.nyx.nyxchat.data.local.database.entity.GroupMemberEntity
import com.nyx.nyxchat.data.local.database.entity.OwnDeviceEntity
import com.nyx.nyxchat.data.local.database.entity.SyncRevEntity
import com.nyx.nyxchat.domain.control.Revisions
import com.nyx.nyxchat.domain.control.WireResult
import com.nyx.nyxchat.domain.devices.MainReplacedGuard
import com.nyx.nyxchat.domain.model.DidCommTypes
import com.nyx.nyxchat.domain.sync.SyncItem
import com.nyx.nyxchat.domain.sync.SyncWire
import kotlinx.coroutines.flow.MutableStateFlow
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
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.concurrent.Executor

@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class SyncApplierTest {

    private companion object {
        const val CLOCK = 1_800_000_000_000L
        const val PEER_LINK = "did:peer:link-theirs"
        const val OUR_LINK = "did:peer:link-ours"
        const val ROOT = "did:peer:our-group-root"
        const val LISTED = "did:peer:d1-in-the-group"
        const val INNER = """{"id":"5f0b1c52-6a39-4f5e-9d0b-7c2d4a1e8b11","type":"t","body":"b"}"""
    }

    private lateinit var database: TestAppDatabase
    private lateinit var applier: SyncApplier
    private val store = RecordingStore()
    private val others = mutableListOf<String>()
    private val guard = object : MainReplacedGuard {
        override val isReplaced = MutableStateFlow(false)

        override fun markReplaced() {
            isReplaced.value = true
        }

        override fun confirm() {
            isReplaced.value = false
        }
    }

    @Before
    fun setUp() {
        val direct = Executor { it.run() }
        database = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), TestAppDatabase::class.java)
            .allowMainThreadQueries()
            .setQueryExecutor(direct)
            .setTransactionExecutor(direct)
            .build()
        applier = SyncApplier(database.deviceDao(), DeviceDirectory(database.deviceDao()), store, mainReplaced = guard, clock = { CLOCK }) { _, item -> others += item.t }
    }

    @After
    fun tearDown() {
        database.close()
    }

    private suspend fun pairWith(otherIsMain: Boolean) {
        database.deviceDao().putOwnDevice(OwnDeviceEntity("d1", "Laptop", "desktop", main = otherIsMain, linkOurDid = OUR_LINK, linkPeerDid = PEER_LINK))
    }

    private fun body(vararg items: JSONObject) = JSONObject().put("items", JSONArray(items.toList()))

    private fun conv(rev: Long, pinned: Boolean = true) = JSONObject().put("t", "conv").put("conv", "c1").put("rev", rev)
        .put("mute_until", 0).put("pinned", pinned).put("archived", false).put("blocked", false)

    private fun item(t: String) = JSONObject().put("t", t)

    @Test
    fun `a frame from a DID that is no link pair applies nothing`() = runTest {
        pairWith(otherIsMain = true)

        applier.apply("did:peer:somebody-else", OUR_LINK, body(conv(1)))

        assertTrue(store.appliedConvs.isEmpty())
    }

    @Test
    fun `a frame that came to a DID of ours that is not our end of the link pair applies nothing`() = runTest {
        pairWith(otherIsMain = true)

        applier.apply(PEER_LINK, "did:peer:another-of-ours", body(conv(1)))
        applier.apply(PEER_LINK, "", body(conv(1)))

        assertTrue(store.appliedConvs.isEmpty())
    }

    @Test
    fun `a group removal is applied from the main device, and from a linked one only while it is in the signed list of our DID in that group`() = runTest {
        val removal = JSONObject().put("t", "sent").put("conv", "g1").put("inner", JSONObject(INNER).put("type", DidCommTypes.GROUP_REMOVE))
        suspend fun applied(): Boolean {
            store.sentStored.clear()
            applier.apply(PEER_LINK, OUR_LINK, body(removal))
            return store.sentStored.isNotEmpty()
        }
        database.groupMemberDao().insertMember(GroupMemberEntity("g1", ROOT, "Me", isSelf = true, addedAt = 1, adminDid = ROOT))

        pairWith(otherIsMain = false)
        assertFalse("never listed", applied())
        database.deviceDao().putDevice(DeviceEntity("did:peer:d1-elsewhere", "did:peer:other-root", ik = null, ownerDeviceId = "d1"))
        assertFalse("listed in another chat only", applied())
        database.deviceDao().putDevice(DeviceEntity(LISTED, ROOT, ik = null, ownerDeviceId = "d1"))
        assertTrue("listed", applied())
        database.deviceDao().retireDevice(LISTED, 5)
        assertFalse("taken off the list", applied())
        database.deviceDao().putDevice(DeviceEntity(LISTED, ROOT, ik = null, ownerDeviceId = "d1"))
        database.deviceDao().deleteOwnDevice("d1")
        assertFalse("unlinked", applied())

        pairWith(otherIsMain = true)
        assertTrue("the main device", applied())
    }

    @Test
    fun `the main device's level is told on with its rev, past a later change made here, and a linked device's is not`() = runTest {
        fun settings(rev: Long, level: String) = body(JSONObject().put("t", "settings").put("rev", rev).put("level", level))
        pairWith(otherIsMain = true)

        applier.apply(PEER_LINK, OUR_LINK, settings(5, "maximum"))
        // A change made here since is under a higher rev, which must not hide what the main device says of its level
        database.deviceDao().putRev(SyncRevEntity(SyncOutbox.SETTINGS_SCOPE, 1_000))
        applier.apply(PEER_LINK, OUR_LINK, settings(6, "standard"))
        database.deviceDao().deleteOwnDevice("d1")
        pairWith(otherIsMain = false)
        applier.apply(PEER_LINK, OUR_LINK, settings(2_000, "maximum"))

        assertEquals(listOf("maximum" to 5L, "standard" to 6L), store.mainLevels)
    }

    @Test
    fun `the main device answers a linked device's level with its own, applied or dropped, and a linked device answers nothing`() = runTest {
        fun settings(rev: Long, level: String?) = body(JSONObject().put("t", "settings").put("rev", rev).put("name", "Ana").apply { level?.let { put("level", it) } })
        pairWith(otherIsMain = false)

        applier.apply(PEER_LINK, OUR_LINK, settings(5, "tor"))
        // Under a rename of ours made since, so the item is dropped and the raise it carries with it
        database.deviceDao().putRev(SyncRevEntity(SyncOutbox.SETTINGS_SCOPE, 1_000))
        applier.apply(PEER_LINK, OUR_LINK, settings(6, "maximum"))
        applier.apply(PEER_LINK, OUR_LINK, settings(2_000, null))
        assertEquals(2, store.levelsTold)

        database.deviceDao().deleteOwnDevice("d1")
        pairWith(otherIsMain = true)
        applier.apply(PEER_LINK, OUR_LINK, settings(3_000, "maximum"))
        assertEquals(2, store.levelsTold)
    }

    @Test
    fun `a word of a ring goes to its own taker from a link pair alone, and is filed nowhere`() = runTest {
        val word = JSONObject().put("t", "sent").put("conv", "c1").put("inner", JSONObject(INNER).put("type", DidCommTypes.GCALL_HANDLED))
        val taken = mutableListOf<Pair<String, String>>()
        val routes = object : SyncRoutes by SyncRoutes.LinkPair {
            override suspend fun conversationOf(peerDid: String, ourDid: String): String? = "c1".takeIf { peerDid == "did:peer:in-the-chat" }
        }
        val applier = SyncApplier(database.deviceDao(), DeviceDirectory(database.deviceDao()), store, routes, guard, { CLOCK }, callWord = { from, item -> taken += from.id to item.conv }) { _, _ -> }
        pairWith(otherIsMain = false)

        applier.apply("did:peer:somebody-else", OUR_LINK, body(word))
        applier.apply("did:peer:in-the-chat", OUR_LINK, body(word))
        assertTrue(taken.isEmpty())
        applier.apply(PEER_LINK, OUR_LINK, body(word))

        assertEquals(listOf("d1" to "c1"), taken)
        assertTrue(store.sentStored.isEmpty())
    }

    /** This device as the main one: a real outbox on a wire that holds everything, so what is queued can be read. */
    private fun mainOutbox(clock: Long = CLOCK) = SyncOutbox(database.deviceDao(), DeviceDirectory(database.deviceDao()), store, RecordingWire(WireResult.HELD)) { clock }

    private suspend fun queued() = database.deviceDao().syncItemsOf("d1").map { SyncWire.parseItem(it.item) as SyncItem.Settings }

    private fun settingsItem(rev: Long, level: String? = null, name: String? = null) = JSONObject().put("t", "settings").put("rev", rev).put("level", level).put("name", name)

    @Test
    fun `a change a linked device made after one that was answered is not lost, and each answer is one above what is held`() = runTest {
        // Given - two changes made while this main device was offline, its clock well past both
        pairWith(otherIsMain = false)
        val outbox = mainOutbox()
        val answering = object : SyncStore by store {
            override suspend fun tellLevel() {
                outbox.levelByItself("tor")
            }
        }
        val applier = SyncApplier(database.deviceDao(), DeviceDirectory(database.deviceDao()), answering, mainReplaced = guard, clock = { CLOCK }) { _, _ -> }
        val first = CLOCK - 2_000
        val second = CLOCK - 1_000

        // When - the first arrives and is answered, then the second
        applier.apply(PEER_LINK, OUR_LINK, body(settingsItem(first, level = "tor")))
        assertEquals(listOf(first + 1), queued().map { it.rev })
        applier.apply(PEER_LINK, OUR_LINK, body(settingsItem(second, level = "maximum", name = "Ana")))

        // Then
        assertEquals(listOf("tor", "maximum"), store.settings.map { it.level })
        assertEquals("Ana", store.name)
        assertEquals(listOf(second + 1), queued().map { it.rev })
    }

    @Test
    fun `a name a linked device set takes the place of one still queued for it, so no answer takes it back`() = runTest {
        pairWith(otherIsMain = false)
        val outbox = mainOutbox()
        outbox.settingsChanged(name = "Ana", level = "tor")
        val applier = SyncApplier(database.deviceDao(), DeviceDirectory(database.deviceDao()), store, mainReplaced = guard, clock = { CLOCK }, takeName = outbox::takeName) { _, _ -> }

        applier.apply(PEER_LINK, OUR_LINK, body(settingsItem(CLOCK + 10, name = "Bea")))
        outbox.levelByItself("tor")

        assertEquals(listOf("Bea" to CLOCK + 11), queued().map { it.name to it.rev })
    }

    @Test
    fun `a level that cannot be taken over leaves the rest of the frame applied and the frame to run again`() = runTest {
        var broken = true
        val failing = object : SyncStore by store {
            override suspend fun takeMainLevel(level: String, rev: Long) = if (broken) throw LevelNotTaken() else store.takeMainLevel(level, rev)

            override suspend fun applySettings(item: SyncItem.Settings) {
                store.applySettings(item)
                if (broken && item.level != null) throw LevelNotTaken()
            }
        }
        val applier = SyncApplier(database.deviceDao(), DeviceDirectory(database.deviceDao()), failing, mainReplaced = guard, clock = { CLOCK }) { _, _ -> }
        val frame = body(settingsItem(5, level = "tor", name = "Ana"), conv(1))

        for (otherIsMain in listOf(true, false)) {
            database.deviceDao().dropRev(SyncOutbox.SETTINGS_SCOPE)
            database.deviceDao().dropRev("${SyncOutbox.CONV_SCOPE}c1")
            database.deviceDao().deleteOwnDevice("d1")
            pairWith(otherIsMain)
            store.settings.clear()
            store.name = null
            store.appliedConvs.clear()
            store.mainLevels.clear()
            store.levelsTold = 0
            broken = true

            assertTrue(runCatching { applier.apply(PEER_LINK, OUR_LINK, frame) }.exceptionOrNull() is LevelNotTaken)

            assertEquals("main sender $otherIsMain", 1, store.appliedConvs.size)
            assertEquals("Ana", store.name)
            assertEquals(1, store.settings.size)
            // From the main device the name is in; a linked device's item stays unrecorded, and nothing is answered
            assertEquals("main sender $otherIsMain", if (otherIsMain) 5L else null, database.deviceDao().revOf(SyncOutbox.SETTINGS_SCOPE))
            assertEquals(0, store.levelsTold)

            broken = false
            applier.apply(PEER_LINK, OUR_LINK, frame)

            assertEquals(5L, database.deviceDao().revOf(SyncOutbox.SETTINGS_SCOPE))
            assertEquals(if (otherIsMain) listOf("tor" to 5L) else emptyList<Pair<String, Long>>(), store.mainLevels)
            assertEquals(if (otherIsMain) 0 else 1, store.levelsTold)
        }
    }

    @Test
    fun `a member list is taken from the main device only`() = runTest {
        val roster = JSONObject().put("t", "sent").put("conv", "g1").put("inner", JSONObject(INNER).put("type", DidCommTypes.GROUP_MEMBERS))

        pairWith(otherIsMain = false)
        applier.apply(PEER_LINK, OUR_LINK, body(roster))
        assertTrue(store.sentStored.isEmpty())

        pairWith(otherIsMain = true)
        applier.apply(PEER_LINK, OUR_LINK, body(roster))
        assertEquals(listOf("g1"), store.sentStored.map { it.first })
    }

    @Test
    fun `a state whose apply failed is applied by the next run of the frame`() = runTest {
        pairWith(otherIsMain = true)
        var full = true
        val failing = object : SyncStore by store {
            override suspend fun applyConv(item: SyncItem.Conv) = if (full) throw IllegalStateException("full") else store.applyConv(item)

            override suspend fun applySettings(item: SyncItem.Settings) = if (full) throw IllegalStateException("full") else store.applySettings(item)
        }
        val applier = SyncApplier(database.deviceDao(), DeviceDirectory(database.deviceDao()), failing, mainReplaced = guard) { _, _ -> }
        val settings = item("settings").put("rev", 1).put("name", "Ana")

        for (item in listOf(conv(1), settings)) assertTrue(runCatching { applier.apply(PEER_LINK, OUR_LINK, body(item)) }.isFailure)
        full = false
        for (item in listOf(conv(1), settings)) applier.apply(PEER_LINK, OUR_LINK, body(item))

        assertEquals(1, store.appliedConvs.size)
        assertEquals(1, store.settings.size)
    }

    @Test
    fun `while the main device is replaced and unconfirmed every item of the link pair is dropped, unlink and account-delete included`() = runTest {
        pairWith(otherIsMain = true)
        val recv = JSONObject().put("t", "recv").put("conv", "c1").put("from", "did:peer:p").put("received_at", 5).put("inner", JSONObject(INNER))
        guard.markReplaced()

        applier.apply(PEER_LINK, OUR_LINK, body(recv, item("lists"), item("unlink"), item("account-delete"), conv(1)))

        assertTrue(store.received.isEmpty())
        assertTrue(store.appliedConvs.isEmpty())
        assertTrue(others.isEmpty())

        guard.confirm()
        applier.apply(PEER_LINK, OUR_LINK, body(item("unlink"), conv(1)))

        assertEquals(listOf("unlink"), others)
        assertEquals(1, store.appliedConvs.size)
    }

    @Test
    fun `an item its sender may not send is dropped and the rest of the frame applies`() = runTest {
        pairWith(otherIsMain = false)
        val recv = JSONObject().put("t", "recv").put("conv", "c1").put("from", "did:peer:p").put("received_at", 5).put("inner", JSONObject(INNER))

        applier.apply(PEER_LINK, OUR_LINK, body(recv, item("lists"), item("unlink"), conv(1)))

        assertTrue(store.received.isEmpty())
        assertTrue(others.isEmpty())
        assertEquals(1, store.appliedConvs.size)
    }

    @Test
    fun `the main device's items of every main-only kind are taken by a linked device`() = runTest {
        pairWith(otherIsMain = true)
        val recv = JSONObject().put("t", "recv").put("conv", "c1").put("from", "did:peer:p").put("received_at", 5).put("inner", JSONObject(INNER))

        applier.apply(PEER_LINK, OUR_LINK, body(recv, item("lists"), item("unlink")))

        assertEquals(listOf("c1" to "5f0b1c52-6a39-4f5e-9d0b-7c2d4a1e8b11"), store.received.map { it.first to it.third })
        assertEquals(listOf("lists", "unlink"), others)
    }

    @Test
    fun `behind a frame, the chats that got a message late are told of together, and none when none did`() = runTest {
        pairWith(otherIsMain = true)
        fun recv(conv: String, id: String) = JSONObject().put("t", "recv").put("conv", conv).put("from", "did:peer:p").put("received_at", 5)
            .put("inner", JSONObject().put("id", id).put("type", "t").put("body", "b"))

        applier.apply(PEER_LINK, OUR_LINK, body(recv("c1", "fresh")))
        assertTrue(store.toldOfLate.isEmpty())

        store.late += listOf("late-1", "late-2")
        applier.apply(PEER_LINK, OUR_LINK, body(recv("c1", "late-1"), recv("c2", "late-2"), recv("c1", "late-1")))

        assertEquals(listOf(setOf("c1", "c2")), store.toldOfLate)

        // At Maximum the frame arrives on the chat's own mailboxes
        store.toldOfLate.clear()
        val mailboxes = object : SyncRoutes by SyncRoutes.LinkPair {
            override suspend fun conversationOf(from: String, to: String) = "c1"
        }
        SyncApplier(database.deviceDao(), DeviceDirectory(database.deviceDao()), store, mailboxes, guard, clock = { CLOCK }) { _, _ -> }
            .apply("did:mb:theirs", "did:mb:ours", body(recv("c1", "late-1")))

        assertEquals(listOf(setOf("c1")), store.toldOfLate)
    }

    @Test
    fun `only a linked device whose read names ids or whose sent says when it left is heard to run 1-0-3, and a failure there costs the frame nothing`() = runTest {
        val heard = mutableListOf<String>()
        var fails = false
        val applier = SyncApplier(database.deviceDao(), DeviceDirectory(database.deviceDao()), store, mainReplaced = guard, clock = { CLOCK }, heard103 = {
            heard += it
            check(!fails) { "closed" }
        }) { _, _ -> }

        fun read() = JSONObject().put("t", "read").put("conv", "c1").put("until", 9)
        fun readByName() = read().put("ids", JSONArray())
        fun sent() = JSONObject().put("t", "sent").put("conv", "c1").put("inner", JSONObject(INNER))
        suspend fun heardOf(vararg items: JSONObject): List<String> {
            heard.clear()
            applier.apply(PEER_LINK, OUR_LINK, body(*items))
            return heard.toList()
        }

        pairWith(otherIsMain = false)
        assertEquals("as 1.0.2 writes them", emptyList<String>(), heardOf(read(), sent()))
        assertEquals(listOf("d1"), heardOf(readByName()))
        assertEquals(listOf("d1"), heardOf(sent().put("sent_at", 5)))
        assertEquals("once a frame", listOf("d1"), heardOf(readByName(), sent().put("sent_at", 5)))
        fails = true
        store.appliedConvs.clear()
        assertEquals(listOf("d1"), heardOf(readByName(), conv(1)))
        assertEquals(1, store.appliedConvs.size)
        pairWith(otherIsMain = true)
        assertEquals("from the main device", emptyList<String>(), heardOf(readByName()))
    }

    @Test
    fun `a linked device's ask and device keys reach the main device only`() = runTest {
        pairWith(otherIsMain = false)
        applier.apply(PEER_LINK, OUR_LINK, body(item("ask"), item("device-keys")))
        assertEquals(listOf("ask", "device-keys"), others)

        others.clear()
        database.deviceDao().putOwnDevice(OwnDeviceEntity("d1", "Laptop", "desktop", main = true, linkOurDid = OUR_LINK, linkPeerDid = PEER_LINK))
        applier.apply(PEER_LINK, OUR_LINK, body(item("ask"), item("device-keys")))

        assertTrue(others.isEmpty())
    }

    @Test
    fun `the highest rev of a chat wins and an older or equal one changes nothing`() = runTest {
        pairWith(otherIsMain = false)

        applier.apply(PEER_LINK, OUR_LINK, body(conv(5, pinned = true)))
        applier.apply(PEER_LINK, OUR_LINK, body(conv(5, pinned = false)))
        applier.apply(PEER_LINK, OUR_LINK, body(conv(4, pinned = false)))
        applier.apply(PEER_LINK, OUR_LINK, body(conv(6, pinned = false)))

        assertEquals(listOf(true, false), store.appliedConvs.map { it.pinned })
    }

    @Test
    fun `a rev more than a year past our clock is dropped, and one stored up there gives way`() = runTest {
        pairWith(otherIsMain = false)
        val ceiling = CLOCK + Revisions.MAX_AHEAD_MS
        data class Case(val stored: Long, val incoming: Long, val applies: Boolean)
        val cases = listOf(
            Case(stored = 5, incoming = 6, applies = true),
            Case(stored = 0, incoming = ceiling, applies = true),
            Case(stored = 0, incoming = ceiling + 1, applies = false),
            Case(stored = 0, incoming = Long.MAX_VALUE, applies = false),
            Case(stored = Long.MAX_VALUE, incoming = CLOCK, applies = true),
            Case(stored = ceiling, incoming = CLOCK, applies = false),
        )

        for ((index, case) in cases.withIndex()) {
            val scope = "${SyncOutbox.CONV_SCOPE}c$index"
            database.deviceDao().putRev(SyncRevEntity(scope, case.stored))
            store.appliedConvs.clear()

            applier.apply(PEER_LINK, OUR_LINK, body(conv(case.incoming).put("conv", "c$index")))

            assertEquals("$case", case.applies, store.appliedConvs.isNotEmpty())
            assertEquals("$case", if (case.applies) case.incoming else case.stored, database.deviceDao().revOf(scope))
        }
    }

    @Test
    fun `a settings item takes effect only above the rev held`() = runTest {
        pairWith(otherIsMain = false)
        val settings = { rev: Long -> JSONObject().put("t", "settings").put("rev", rev).put("name", "Ana").put("level", "tor") }

        applier.apply(PEER_LINK, OUR_LINK, body(settings(2)))
        applier.apply(PEER_LINK, OUR_LINK, body(settings(2)))
        applier.apply(PEER_LINK, OUR_LINK, body(settings(1)))

        assertEquals(1, store.settings.size)
    }

    @Test
    fun `that the main device keeps reports is noted from its settings, an old rev included, and from no other device's`() = runTest {
        suspend fun noted() = database.deviceDao().revOf(MAIN_HOLDS_SCOPE) != null
        val settings = { rev: Long, holds: Boolean -> JSONObject().put("t", "settings").put("rev", rev).apply { if (holds) put("holds_unmoved", true) } }
        pairWith(otherIsMain = false)
        applier.apply(PEER_LINK, OUR_LINK, body(settings(1, true)))
        assertFalse("a linked device's", noted())

        pairWith(otherIsMain = true)
        applier.apply(PEER_LINK, OUR_LINK, body(settings(5, false)))
        assertFalse("without the member", noted())

        // Told again under the rev already held
        applier.apply(PEER_LINK, OUR_LINK, body(settings(5, true)))
        assertTrue(noted())
    }

    @Test
    fun `read, delete for me and sent items reach the store`() = runTest {
        pairWith(otherIsMain = false)
        val read = JSONObject().put("t", "read").put("conv", "c1").put("until", 99)
        val delete = JSONObject().put("t", "local-delete").put("conv", "c1").put("ids", JSONArray().put("w1"))
        val sent = JSONObject().put("t", "sent").put("conv", "c1").put("inner", JSONObject(INNER))

        applier.apply(PEER_LINK, OUR_LINK, body(read, delete, sent))

        assertEquals(listOf("c1" to 99L), store.reads)
        assertEquals(listOf("c1" to listOf("w1")), store.deletes)
        assertEquals(listOf("c1" to "5f0b1c52-6a39-4f5e-9d0b-7c2d4a1e8b11"), store.sentStored)
    }

    @Test
    fun `a body that is not a sync body applies nothing`() = runTest {
        pairWith(otherIsMain = true)

        applier.apply(PEER_LINK, OUR_LINK, "text")

        assertTrue(store.appliedConvs.isEmpty() && others.isEmpty())
    }
}
