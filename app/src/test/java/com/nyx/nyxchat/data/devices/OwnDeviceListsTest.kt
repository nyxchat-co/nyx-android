package com.nyx.nyxchat.data.devices

import android.database.sqlite.SQLiteFullException
import androidx.room.Room
import com.nyx.nyxchat.data.attachments.transfer.transactionRunner
import com.nyx.nyxchat.data.local.database.TestAppDatabase
import com.nyx.nyxchat.data.local.database.entity.ControlOutboxKind
import com.nyx.nyxchat.data.local.database.entity.DeviceClosingEntity
import com.nyx.nyxchat.data.local.database.entity.DeviceEntity
import com.nyx.nyxchat.data.local.database.entity.OwnDeviceEntity
import com.nyx.nyxchat.data.local.database.entity.RemovalTelling
import com.nyx.nyxchat.data.local.database.entity.SyncRevEntity
import com.nyx.nyxchat.data.local.database.mapper.ConversationMapper
import com.nyx.nyxchat.data.local.database.transaction.DatabaseTransactionRunner
import com.nyx.nyxchat.data.sync.RecordingStore
import com.nyx.nyxchat.data.sync.RecordingWire
import com.nyx.nyxchat.data.sync.SyncOutbox
import com.nyx.nyxchat.data.sync.deviceListBlob
import com.nyx.nyxchat.domain.devices.DeviceFrames
import com.nyx.nyxchat.domain.devices.DeviceKeyBundle
import com.nyx.nyxchat.domain.devices.DeviceKeys
import com.nyx.nyxchat.domain.devices.FakeCloser
import com.nyx.nyxchat.domain.devices.LinkItems
import com.nyx.nyxchat.domain.devices.ListSigner
import com.nyx.nyxchat.domain.devices.ListVersions
import com.nyx.nyxchat.domain.devices.SignedList
import com.nyx.nyxchat.domain.devices.SpareHandOver
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.model.Participant
import com.nyx.nyxchat.domain.model.ParticipantRole
import com.nyx.nyxchat.domain.sync.SyncItem
import com.nyx.nyxchat.domain.sync.SyncWire
import com.nyx.nyxchat.domain.tor.model.PrivacyLevel
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.mock
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.concurrent.Executor

/** The main device's side of linking: what it does with the DID a linked device minted (protocol 7.7, `device-keys`). */
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class OwnDeviceListsTest {

    private companion object {
        const val MOVED = "did:peer:our-moved-root"
        const val MOVED_AGAIN = "did:peer:our-moved-again-root"
        const val ROOT = "did:peer:our-root"
        const val PEER = "did:peer:peer-root"
        const val DEVICE = "did:peer:linked-device-did"
        const val OTHER_DEVICE = "did:peer:other-device-did"
    }

    private lateinit var database: TestAppDatabase
    private lateinit var lists: OwnDeviceLists
    private val wire = RecordingWire()
    private var inUseHere = false
    private var hasSpare = true
    private val peerDevices = mutableListOf<String>()
    private var ringTokensFail = false
    private var ringTokensLost = false
    private var atMaximum = false
    private var mailboxDids = emptySet<String>()

    /** What was queued for the device when ring tokens were last asked for it. */
    private var queuedBeforeRings = emptyList<String>()
    private val store = RecordingStore()
    private val ringsGiven = mutableListOf<Triple<String, String, List<String>>>()
    private var signFails = false
    private var keylessRoots = emptySet<String>()
    private val forgotten = mutableListOf<Pair<String, Boolean>>()
    private val signedVersions = mutableListOf<Long>()

    /** Of each DID forgotten inside a write, whether that write had retired its row when it ended. */
    private val retiredWithTheForgetting = mutableListOf<Pair<String, Boolean>>()

    private fun watched(real: DatabaseTransactionRunner) = object : DatabaseTransactionRunner {
        override suspend fun <R> invoke(block: suspend () -> R): R = real {
            val before = forgotten.size
            block().also { forgotten.drop(before).forEach { (did, _) -> retiredWithTheForgetting += did to (database.deviceDao().getDevice(did)?.retiredAt != null) } }
        }
    }
    private val linkedRow = OwnDeviceEntity("d1", "Tablet", "android", main = false, linkOurDid = "did:peer:l1", linkPeerDid = "did:peer:l2")

    private val signer = object : ListSigner {
        override suspend fun sign(root: String, version: Long, devices: List<Pair<String, ByteArray>>): SignedList {
            signedVersions += version
            if (signFails || root in keylessRoots) throw IllegalStateException("not signed")
            return SignedList(deviceListBlob(root, devices.map { it.first }, version.toInt()), "tag-$version")
        }

        override suspend fun tag(blob: ByteArray): String = "tag"
    }

    private val spare = SpareHandOver(ROOT, PEER, ByteArray(32) { 1 }, ByteArray(32) { 2 }, ByteArray(1184) { 3 }, 0)

    @Before
    fun setUp() = runTest {
        val direct = Executor { it.run() }
        database = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), TestAppDatabase::class.java)
            .allowMainThreadQueries()
            .setQueryExecutor(direct)
            .setTransactionExecutor(direct)
            .build()
        val chat = Conversation(
            "c1", null,
            listOf(Participant(ROOT, "me", null, ParticipantRole.MEMBER, 0L, true), Participant(PEER, "them", null, ParticipantRole.MEMBER, 0L, false)),
            null, 0, false, 0L, 0L, ConversationType.DIRECT, ConversationStatus.ACTIVE, null,
        )
        database.conversationDao().insertConversation(ConversationMapper.toEntity(chat))
        database.deviceDao().putOwnDevice(linkedRow)
        lists = lists()
    }

    private fun lists(): OwnDeviceLists {
        val outbox = SyncOutbox(database.deviceDao(), DeviceDirectory(database.deviceDao()), store, wire) { 1L }
        return OwnDeviceLists(
            database.deviceDao(),
            OwnRoots(database.conversationDao(), database.groupMemberDao()),
            signer,
            database.messageControlOutboxDao(),
            outbox,
            object : OwnDeviceLists.SpareSource {
                override suspend fun take(ourDid: String, peerDid: String) = spare.takeIf { peerDid == PEER && hasSpare }
            },
            { inUseHere },
            { 5L },
            ringTokens = { device, root, peers ->
                if (ringTokensFail) throw SQLiteFullException("database or disk is full (code 13 SQLITE_FULL)")
                queuedBeforeRings = database.deviceDao().syncItemsOf(device).map { it.item }
                ringsGiven += Triple(device, root, peers)
                !ringTokensLost
            },
            devicesOf = { peer -> listOf(peer) + peerDevices },
            transaction = watched(database.transactionRunner()),
            // With whether the row was still live when its sessions went
            forgetDevice = { did -> forgotten += did to (database.deviceDao().getDevice(did)?.retiredAt == null) },
            closings = DeviceClosings(database.deviceDao(), FakeCloser(), { outbox }, mock(), mock()),
            isMailbox = { it in mailboxDids },
            isMaximum = { atMaximum },
        )
    }

    @After
    fun tearDown() {
        database.close()
    }

    private fun keys(did: String = DEVICE, root: String = ROOT, close: ByteArray? = null, mailbox: Boolean = false) = DeviceKeys(root, did, ByteArray(32) { 9 }, listOf(DeviceKeyBundle(did, PEER, ByteArray(32) { 4 }, ByteArray(1184) { 5 }, 0)), close, mailbox)

    private suspend fun owedToPeer() = database.messageControlOutboxDao().getAll().filter { it.kind == ControlOutboxKind.DEVICES.name }

    @Test
    fun `a device that gave a closing is listed only with a closing for each DID it reports`() = runTest {
        class Case(val name: String, val did: String, val closing: ByteArray?, val listed: List<String>)
        // In order: what was filed stays filed
        val cases = listOf(
            Case("a closing for another DID", DEVICE, FakeCloser.of(OTHER_DEVICE), emptyList()),
            Case("its own closing", DEVICE, FakeCloser.of(DEVICE), listOf(DEVICE)),
            Case("none from a device that gave one", OTHER_DEVICE, null, listOf(DEVICE)),
        )
        for (case in cases) {
            lists.takeKeys(linkedRow, keys(case.did, close = case.closing))

            assertEquals(case.name, case.listed, database.deviceDao().linkedDevicesOf(ROOT).map { it.deviceDid })
            assertEquals(case.name, case.listed, database.deviceDao().closingsOf("d1").map { it.did })
        }
        assertEquals(1, signedVersions.size)
    }

    @Test
    fun `a reported DID is filed under the root and the list is signed with it`() = runTest {
        lists.takeKeys(linkedRow, keys())

        val row = database.deviceDao().getDevice(DEVICE)!!
        assertEquals(ROOT, row.rootDid)
        assertEquals("d1", row.ownerDeviceId)
        assertEquals(listOf(DEVICE), database.deviceDao().linkedDevicesOf(ROOT).map { it.deviceDid })
        val stored = database.deviceDao().getList(ROOT)!!
        assertTrue(stored.own)
        assertEquals(signedVersions.single(), ListVersions.of(stored.blob))
    }

    @Test
    fun `a DID filed while the list could not be signed is signed when it is reported again`() = runTest {
        database.deviceDao().putDevice(DeviceEntity(DEVICE, ROOT, ByteArray(32) { 9 }, ownerDeviceId = "d1"))

        lists.takeKeys(linkedRow, keys())

        assertEquals(listOf(DEVICE), DeviceListBlob.devicesOf(database.deviceDao().getList(ROOT)!!.blob))
        assertEquals(1, wire.sent.size)

        // Named now: the next report signs and sends nothing more
        lists.takeKeys(linkedRow, keys())

        assertEquals(1, signedVersions.size)
        assertEquals(1, wire.sent.size)
    }

    @Test
    fun `at Maximum a report under a root on a mailbox is filed only from a device whose pair is one too`() = runTest {
        class Case(val name: String, val maximum: Boolean, val mailboxes: Set<String>, val isFiled: Boolean)
        val cases = listOf(
            Case("pair is none", true, setOf(ROOT), false),
            Case("pair is a mailbox", true, setOf(ROOT, linkedRow.linkOurDid), true),
            Case("below Maximum", false, setOf(ROOT), true),
        )
        for (case in cases) {
            atMaximum = case.maximum
            mailboxDids = case.mailboxes

            wire.sent.clear()

            lists.takeKeys(linkedRow, keys())

            assertEquals(case.name, case.isFiled, database.deviceDao().getDevice(DEVICE) != null)
            // The device is told of the root only with its DID filed
            assertEquals(case.name, case.isFiled, wire.sent.isNotEmpty())
            database.deviceDao().deleteDevice(DEVICE)
            database.deviceDao().deleteList(ROOT)
        }
    }

    @Test
    fun `at Maximum no ring token of a root on a mailbox is queued for a device whose pair is none, given again or at a move`() = runTest {
        lists.takeKeys(linkedRow, keys())
        lists.giveRingTokensAgain("d1")
        ringsGiven.clear()
        atMaximum = true
        mailboxDids = setOf(ROOT)

        database.deviceDao().dropRev("rings-again:d1")
        lists.giveRingTokensAgain("d1")
        lists.giveRingTokensOfMove(ROOT, listOf(PEER))
        assertEquals(emptyList<Any>(), ringsGiven)

        // A pair that is a mailbox hears of both
        mailboxDids = setOf(ROOT, linkedRow.linkOurDid)
        database.deviceDao().dropRev("rings-again:d1")
        lists.giveRingTokensAgain("d1")
        lists.giveRingTokensOfMove(ROOT, listOf(PEER))
        assertEquals(List(2) { Triple("d1", ROOT, listOf(PEER)) }, ringsGiven)
    }

    @Test
    fun `a report held until its chat moved is not filed under the new mailbox for a device whose pair is none`() = runTest {
        atMaximum = true
        lists.takeKeys(linkedRow, keys(mailbox = true))
        mailboxDids = setOf(MOVED)
        move(ROOT, MOVED)

        assertNull(database.deviceDao().getDevice(DEVICE))
        assertEquals(emptyList<Any>(), database.deviceDao().syncItemsOf("d1"))
        assertEquals(emptyList<Any>(), ringsGiven)
    }

    @Test
    fun `a report held until its chat moved is filed with the closing it came with`() = runTest {
        atMaximum = true
        lists.takeKeys(linkedRow, keys(close = FakeCloser.of(DEVICE), mailbox = true))
        mailboxDids = setOf(MOVED, linkedRow.linkOurDid)
        move(ROOT, MOVED)

        assertEquals(listOf(DEVICE), database.deviceDao().closingsOf("d1").map { it.did })
    }

    @Test
    fun `at Maximum a removal queues the lists of the other devices and sends nothing`() = runTest {
        database.deviceDao().putOwnDevice(linkedRow.copy(id = "d2", linkOurDid = "did:peer:l3", linkPeerDid = "did:peer:l4"))
        database.deviceDao().putDevice(DeviceEntity(OTHER_DEVICE, ROOT, ByteArray(32) { 9 }, ownerDeviceId = "d2"))
        atMaximum = true

        lists.withdraw("d2")

        assertEquals(emptyList<Any>(), wire.sent)
        assertEquals(1, database.deviceDao().syncItemsOf("d1").size)
    }

    @Test
    fun `removing a device forgets the sessions of each of its DIDs in the write that retires the row`() = runTest {
        lists.takeKeys(linkedRow, keys())
        database.deviceDao().putDevice(DeviceEntity(OTHER_DEVICE, ROOT, ByteArray(32) { 9 }, ownerDeviceId = "d2"))

        lists.withdraw("d1")

        assertEquals(listOf(DEVICE to true), forgotten)
        assertEquals(listOf(DEVICE to true), retiredWithTheForgetting)
    }

    @Test
    fun `a removal run again signs the device off the list that an unfinished run left naming it`() = runTest {
        lists.takeKeys(linkedRow, keys())
        // Where the earlier run ended: the row retired, the list not signed anew
        database.deviceDao().retireDevice(DEVICE, 1)

        lists.withdraw("d1")

        assertEquals(emptyList<String>(), DeviceListBlob.devicesOf(database.deviceDao().getList(ROOT)!!.blob))
    }

    @Test
    fun `a removal passes over a root that no chat has and whose keys are gone`() = runTest {
        lists.takeKeys(linkedRow, keys())
        database.deviceDao().putDevice(DeviceEntity(OTHER_DEVICE, "did:peer:gone-root", ByteArray(32) { 9 }, ownerDeviceId = "d1"))
        keylessRoots = setOf("did:peer:gone-root")

        assertEquals(listOf(ROOT), lists.withdraw("d1"))

        assertEquals(emptyList<String>(), DeviceListBlob.devicesOf(database.deviceDao().getList(ROOT)!!.blob))
    }

    @Test
    fun `a report that could not be stored whole leaves nothing, so its next run gives the device its list and tokens`() = runTest {
        ringTokensFail = true
        assertTrue(runCatching { lists.takeKeys(linkedRow, keys()) }.isFailure)
        assertNull(database.deviceDao().getDevice(DEVICE))
        assertNull(database.deviceDao().getList(ROOT))
        assertEquals(emptyList<Any>(), database.deviceDao().syncItemsOf("d1"))

        ringTokensFail = false
        lists.takeKeys(linkedRow, keys())
        assertNotNull(database.deviceDao().getDevice(DEVICE))
        assertEquals(1, wire.sent.size)
    }

    @Test
    fun `a device that runs 1-0-3 is given the ring tokens of the chats it has a DID in once more, and not again after a restart`() = runTest {
        val unreported = Conversation(
            "c2", null,
            listOf(Participant("did:peer:our-other-root", "me", null, ParticipantRole.MEMBER, 0L, true), Participant("did:peer:other-peer", "them", null, ParticipantRole.MEMBER, 0L, false)),
            null, 0, false, 0L, 0L, ConversationType.DIRECT, ConversationStatus.ACTIVE, null,
        )
        database.conversationDao().insertConversation(ConversationMapper.toEntity(unreported))
        lists.takeKeys(linkedRow, keys())
        ringsGiven.clear()

        lists.giveRingTokensAgain("d1")
        lists.giveRingTokensAgain("d1")
        lists().giveRingTokensAgain("d1")

        assertEquals(listOf(Triple("d1", ROOT, listOf(PEER))), ringsGiven)
    }

    @Test
    fun `ring tokens that could not be queued again are given at the next try`() = runTest {
        lists.takeKeys(linkedRow, keys())
        ringsGiven.clear()
        ringTokensFail = true
        assertTrue(runCatching { lists.giveRingTokensAgain("d1") }.isFailure)
        ringTokensFail = false

        lists.giveRingTokensAgain("d1")

        assertEquals(listOf(Triple("d1", ROOT, listOf(PEER))), ringsGiven)
    }

    private suspend fun chatMovedTo(root: String) {
        val participants = listOf(Participant(root, "me", null, ParticipantRole.MEMBER, 0L, true), Participant(PEER, "them", null, ParticipantRole.MEMBER, 0L, false))
        database.conversationDao().updateParticipants("c1", ConversationMapper.serializeParticipants(participants))
    }

    @Test
    fun `a move of our root queues the tokens of the new pair, behind the list, for a linked device heard to run 1-0-3 alone`() = runTest {
        lists.takeKeys(linkedRow, keys())
        ringsGiven.clear()
        chatMovedTo(MOVED)
        lists.moved(ROOT, MOVED)
        assertEquals(emptyList<Any>(), ringsGiven)

        lists.giveRingTokensAgain("d1")
        ringsGiven.clear()
        val sent = wire.sent.size
        chatMovedTo(MOVED_AGAIN)
        lists.moved(MOVED, MOVED_AGAIN)

        assertEquals(listOf(Triple("d1", MOVED_AGAIN, listOf(PEER))), ringsGiven)
        assertEquals(LinkItems.LISTS, queuedBeforeRings.map { SyncWire.parseItem(it)?.t }.last())
        assertEquals(sent, wire.sent.size)
        lists.afterMoved()
        assertEquals(sent + 1, wire.sent.size)

        // The move stands when the tokens cannot be queued, and the device is then given all of them again
        ringTokensFail = true
        chatMovedTo(ROOT)
        lists.moved(MOVED_AGAIN, ROOT)
        assertEquals(ROOT, database.deviceDao().getDevice(DEVICE)!!.rootDid)
        ringTokensFail = false
        ringsGiven.clear()
        lists.giveRingTokensAgain("d1")
        assertEquals(listOf(Triple("d1", ROOT, listOf(PEER))), ringsGiven)

        // One that storage failed under without a word is the same
        ringTokensLost = true
        chatMovedTo(MOVED)
        lists.moved(ROOT, MOVED)
        ringTokensLost = false
        ringsGiven.clear()
        lists.giveRingTokensAgain("d1")
        assertEquals(listOf(Triple("d1", MOVED, listOf(PEER))), ringsGiven)
    }

    @Test
    fun `a ring token that storage failed under is asked for again at the next try`() = runTest {
        lists.takeKeys(linkedRow, keys())
        ringTokensLost = true
        lists.giveRingTokensAgain("d1")
        ringTokensLost = false
        ringsGiven.clear()

        lists.giveRingTokensAgain("d1")
        lists.giveRingTokensAgain("d1")

        assertEquals(listOf(Triple("d1", ROOT, listOf(PEER))), ringsGiven)
    }

    @Test
    fun `a device heard to run 1-0-3 is queued the name and level as they are, once, under the rev already held`() = runTest {
        store.name = "Ana"
        store.nameRev = 4
        store.level = "tor"
        database.deviceDao().putRev(SyncRevEntity(SyncOutbox.TOLD_LEVEL_SCOPE, PrivacyLevel.TOR.ordinal.toLong()))
        database.deviceDao().putOwnDevice(linkedRow.copy(id = "d2", linkOurDid = "did:peer:l3", linkPeerDid = "did:peer:l4"))
        // With no rev held nothing was ever told
        lists.giveRingTokensAgain("d2")
        database.deviceDao().putRev(SyncRevEntity("settings", 7))

        lists.giveRingTokensAgain("d1")
        lists.giveRingTokensAgain("d1")

        val untold = database.deviceDao().syncItemsOf("d2").map { SyncWire.parseItem(it.item) as SyncItem.Settings }
        assertEquals(listOf(listOf(0L, null, null, null, true)), untold.map { listOf(it.rev, it.name, it.level, it.nameRev, it.holdsUnmoved) })
        val queued = database.deviceDao().syncItemsOf("d1").map { SyncWire.parseItem(it.item) as SyncItem.Settings }
        assertEquals(listOf(listOf(7L, "Ana", "tor", 4L, true)), queued.map { listOf(it.rev, it.name, it.level, it.nameRev, it.holdsUnmoved) })
        assertEquals(emptyList<Any>(), wire.sent)
        assertEquals(7L, database.deviceDao().revOf("settings"))
    }

    @Test
    fun `a level goes again only as it was told, and a name only with the time it was chosen`() = runTest {
        var guessed = false
        val outbox = SyncOutbox(database.deviceDao(), DeviceDirectory(database.deviceDao()), store, wire, levelGuessed = { guessed }) { 1L }
        database.deviceDao().putRev(SyncRevEntity("settings", 7))
        store.name = "Ana"

        /** What a device is queued: the name and the level, beside what every item of the main device says. */
        suspend fun queued(nameRev: Long?, told: PrivacyLevel?, inForce: String, guess: Boolean = false): Pair<String?, String?> {
            val id = "d${database.deviceDao().ownDevices().size + 2}"
            database.deviceDao().putOwnDevice(linkedRow.copy(id = id, linkOurDid = "did:peer:our-$id", linkPeerDid = "did:peer:its-$id"))
            database.deviceDao().dropRev(SyncOutbox.TOLD_LEVEL_SCOPE)
            told?.let { database.deviceDao().putRev(SyncRevEntity(SyncOutbox.TOLD_LEVEL_SCOPE, it.ordinal.toLong())) }
            store.nameRev = nameRev
            store.level = inForce
            guessed = guess
            outbox.queueSettingsAgain(id)
            val item = database.deviceDao().syncItemsOf(id).map { SyncWire.parseItem(it.item) as SyncItem.Settings }.single()
            assertTrue(item.holdsUnmoved)
            return item.name to item.level
        }

        assertEquals(null to "tor", queued(null, PrivacyLevel.TOR, "tor"))
        assertEquals("Ana" to null, queued(4, null, "tor"))
        // Lowered while there was no device to tell
        assertEquals("Ana" to null, queued(4, PrivacyLevel.MAXIMUM, "standard"))
        assertEquals("Ana" to null, queued(4, PrivacyLevel.MAXIMUM, "maximum", guess = true))
        assertEquals("the member alone", null to null, queued(null, PrivacyLevel.STANDARD, "maximum", guess = true))
    }

    @Test
    fun `the new device gets its copy of the list and the spares of the peers`() = runTest {
        lists.takeKeys(linkedRow, keys())

        val item = wire.sent.single().items.single() as SyncItem.Other
        val handed = LinkItems.parseLists(item)!!
        assertEquals(ROOT, handed.lists.single().root)
        assertArrayEquals(database.deviceDao().getList(ROOT)!!.blob, handed.lists.single().blob)
        assertEquals(PEER, handed.spares.single().peer)
    }

    @Test
    fun `the peer of the root is owed the list and the bundle of the new device, quietly`() = runTest {
        lists.takeKeys(linkedRow, keys())

        val owed = owedToPeer().single()
        assertEquals(PEER, owed.recipientDid)
        assertEquals("c1", owed.conversationId)
        val frame = DeviceFrames.parseDevices(JSONObject(owed.payload!!))!!
        assertArrayEquals(database.deviceDao().getList(ROOT)!!.blob, frame.list)
        assertEquals(DEVICE, frame.bundles.single().owner)
    }

    @Test
    fun `a peer is owed one row of the list, with a spare to hand over or without`() = runTest {
        lists.takeKeys(linkedRow, keys())
        hasSpare = false
        lists.takeKeys(linkedRow, keys("did:peer:d2"))

        assertEquals(PEER, owedToPeer().single().recipientDid)
    }

    @Test
    fun `a removal marks the rows it owes, at once for a lost device, and a later list keeps the mark`() = runTest {
        suspend fun marked() = owedToPeer().single().removal
        lists.takeKeys(linkedRow, keys())
        assertEquals(RemovalTelling.NONE, marked())

        lists.withdraw("d1")
        assertEquals(RemovalTelling.QUIET, marked())
        lists.withdraw("d1", atOnce = true)
        assertEquals(RemovalTelling.AT_ONCE, marked())

        lists.takeKeys(linkedRow, keys("did:peer:d2"))
        assertEquals(RemovalTelling.AT_ONCE, marked())
    }

    @Test
    fun `the list and the bundle are owed to each device of the peer, not to its root alone`() = runTest {
        peerDevices += "did:peer:peer-device"

        lists.takeKeys(linkedRow, keys())

        assertEquals(setOf(PEER, "did:peer:peer-device"), owedToPeer().map { it.recipientDid }.toSet())
    }

    @Test
    fun `the same DID reported again owes its bundle again and signs no new version`() = runTest {
        lists.takeKeys(linkedRow, keys())
        lists.takeKeys(linkedRow, keys())

        assertEquals(1, signedVersions.size)
        assertEquals(1, database.deviceDao().linkedDevicesOf(ROOT).size)
        assertNotNull(owedToPeer().single())
    }

    @Test
    fun `a bundle for a peer that is not in the chat is not owed to anyone`() = runTest {
        val stray = DeviceKeys(ROOT, DEVICE, ByteArray(32) { 9 }, listOf(DeviceKeyBundle(DEVICE, "did:peer:stranger", ByteArray(32) { 4 }, ByteArray(1184) { 5 }, 0)))

        lists.takeKeys(linkedRow, stray)

        assertTrue(owedToPeer().isEmpty())
    }

    /** The direct chat moves to [to], as a confirmed rebind records it. */
    private suspend fun move(from: String, to: String) {
        val participants = listOf(Participant(to, "me", null, ParticipantRole.MEMBER, 0L, true), Participant(PEER, "them", null, ParticipantRole.MEMBER, 0L, false))
        database.conversationDao().updateParticipants("c1", ConversationMapper.serializeParticipants(participants))
        lists.moved(from, to)
        lists.afterMoved()
    }

    @Test
    fun `a closing goes where its root moves, also when no device is left on the account`() = runTest {
        database.deviceDao().putClosing(DeviceClosingEntity(DEVICE, "d1", ROOT, ByteArray(64), account = false))

        move(ROOT, "did:peer:second-root")

        assertEquals(listOf("did:peer:second-root"), database.deviceDao().closingsOf("d1").map { it.via })
    }

    @Test
    fun `a report for a root that moved since is filed under where the chat is now`() = runTest {
        move(ROOT, "did:peer:second-root")
        move("did:peer:second-root", "did:peer:third-root")

        lists.takeKeys(linkedRow, keys(root = ROOT))

        assertEquals("did:peer:third-root", database.deviceDao().getDevice(DEVICE)!!.rootDid)
        val handed = LinkItems.parseLists(wire.sent.single().items.single() as SyncItem.Other)!!
        assertEquals("did:peer:third-root", handed.lists.single().root)
        assertEquals(PEER, owedToPeer().single().recipientDid)
    }

    @Test
    fun `keys for a DID in use here, for a root with no chat, for a DID of another device and past four devices change nothing`() = runTest {
        inUseHere = true
        lists.takeKeys(linkedRow, keys())
        inUseHere = false
        lists.takeKeys(linkedRow, keys(root = "did:peer:no-such-root"))
        database.deviceDao().putDevice(DeviceEntity(OTHER_DEVICE, ROOT, ByteArray(32), ownerDeviceId = "d2"))
        lists.takeKeys(linkedRow, keys(did = OTHER_DEVICE))
        repeat(3) { database.deviceDao().putDevice(DeviceEntity("did:peer:filler-$it", ROOT, ByteArray(32), ownerDeviceId = "d2")) }
        lists.takeKeys(linkedRow, keys())

        assertTrue(signedVersions.isEmpty())
        assertTrue(wire.sent.isEmpty())
        assertTrue(owedToPeer().isEmpty())
    }
}
