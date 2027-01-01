package com.nyx.nyxchat.data.repository

import androidx.room.Room
import com.nyx.nyxchat.data.attachments.transfer.InlineTransactionRunner
import com.nyx.nyxchat.data.gcall.GroupStartRings
import com.nyx.nyxchat.data.local.database.TestAppDatabase
import com.nyx.nyxchat.data.local.database.entity.ContactEntity
import com.nyx.nyxchat.data.local.database.entity.ControlOutboxKind
import com.nyx.nyxchat.data.local.database.entity.DeviceEntity
import com.nyx.nyxchat.data.local.database.entity.GroupMemberEntity
import com.nyx.nyxchat.data.local.database.entity.MessageControlOutboxEntity
import com.nyx.nyxchat.data.local.database.entity.RemovalTelling
import com.nyx.nyxchat.data.local.database.mapper.ConversationMapper
import com.nyx.nyxchat.domain.control.ChatTimerCodec
import com.nyx.nyxchat.domain.control.ControlWire
import com.nyx.nyxchat.domain.control.WireResult
import com.nyx.nyxchat.domain.devices.DeviceFrames
import com.nyx.nyxchat.domain.devices.PeerDevices
import com.nyx.nyxchat.domain.gcall.GroupCallCodec
import com.nyx.nyxchat.domain.gcall.GroupCallMedia
import com.nyx.nyxchat.domain.gcall.GroupCallStart
import com.nyx.nyxchat.domain.message.DeliveredReceiptQueue
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.model.DidCommTypes
import com.nyx.nyxchat.domain.model.Participant
import com.nyx.nyxchat.domain.model.ParticipantRole
import com.nyx.nyxchat.domain.repository.ControlFlushSummary
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.UUID
import java.util.concurrent.Executor

/**
 * Frames that never leave alone ([ControlOutboxRepositoryImpl]): a change of name or picture waits
 * in the outbox until a frame to the same DID has been taken, so it never wakes a locked phone by itself.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class ControlOutboxQuietTest {

    private companion object {
        const val DIRECT = "direct-1"
        const val OTHER = "direct-2"
        const val OWN_GROUP = "group-own"
        const val OUR = "did:key:zOur"
        const val PEER = "did:key:zPeer"
        const val OTHER_PEER = "did:key:zOtherPeer"
        const val OWN_GROUP_DID = "did:key:zOurOwnGroup"
        const val MEMBER_A = "did:key:zMemberA"
        const val NOW = 1_800_000_000_000L
        const val DAY = 86_400_000L
        const val HOUR = 3_600_000L
        val JPEG = byteArrayOf(1, 2, 3)
    }

    private lateinit var database: TestAppDatabase
    private var now = NOW
    private var result = WireResult.ACKED
    private val sent = mutableListOf<Pair<String, String>>()
    private val envelopes = mutableListOf<String>()
    private val scope = TestScope(UnconfinedTestDispatcher())
    private val receiptReleases = mutableListOf<Pair<String, String>>()
    private val receipts = object : DeliveredReceiptQueue {
        override fun enqueue(conversationId: String, senderDid: String, id: String) = Unit

        override fun releaseBehind(conversationId: String, peerDid: String) {
            receiptReleases += conversationId to peerDid
        }

        override suspend fun flushNow() = Unit
    }
    private val noSession = mutableSetOf<String>()
    private var duringSend: suspend (String) -> Unit = {}
    private val rung = mutableListOf<Triple<String, String, String>>()
    private val wire = object : ControlWire {
        override suspend fun send(envelope: String, from: String, to: String, dial: Boolean): WireResult {
            sent += JSONObject(envelope).getString("type") to to
            envelopes += envelope
            duringSend(to)
            return result
        }
    }

    @Before
    fun setUp() = runTest {
        val direct = Executor { it.run() }
        database = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), TestAppDatabase::class.java)
            .allowMainThreadQueries()
            .setQueryExecutor(direct)
            .setTransactionExecutor(direct)
            .build()
        val conversations = database.conversationDao()
        conversations.insertConversation(entity(DIRECT, ConversationType.DIRECT, participants = listOf(participant(PEER, false), participant(OUR, true))))
        conversations.insertConversation(entity(OTHER, ConversationType.DIRECT, participants = listOf(participant(OTHER_PEER, false), participant(OUR, true))))
        conversations.insertConversation(entity(OWN_GROUP, ConversationType.GROUP, name = "Family", participants = listOf(participant(OWN_GROUP_DID, true), participant(MEMBER_A, false))))
        for ((did, self, admin) in listOf(Triple(OWN_GROUP_DID, true, OWN_GROUP_DID), Triple(MEMBER_A, false, null))) {
            database.groupMemberDao().insertMember(GroupMemberEntity(OWN_GROUP, did, "Old", isSelf = self, addedAt = 0, adminDid = admin))
        }
        database.contactDao().insertContact(ContactEntity(DIRECT, "Peer", PEER))
        database.accountDao().setDisplayName("Old")
    }

    @After
    fun tearDown() {
        database.close()
    }

    private fun participant(id: String, self: Boolean) = Participant(id, "Old", null, ParticipantRole.MEMBER, 0L, self)

    private fun entity(id: String, type: ConversationType, name: String? = null, participants: List<Participant>) = ConversationMapper.toEntity(Conversation(id, name, participants, null, 0, false, 0, 0, type, ConversationStatus.ACTIVE, null))

    private val repo by lazy(::newRepo)

    /** Every time drawn is the longest of its range. */
    private val longest: (LongRange) -> Long = { it.last }

    /** The outbox over what the database holds, as a start of the app makes it. */
    private fun newRepo(devices: PeerDevices = PeerDevices.None) = ControlOutboxRepositoryImpl(
        database.conversationDao(),
        database.messageDao(),
        database.messageControlOutboxDao(),
        database.groupMemberDao(),
        database.accountDao(),
        database.avatarDao(),
        database.chatDeleteOutboxDao(),
        database.groupRingKeyDao(),
        InlineTransactionRunner,
        wire,
        scope,
        receipts,
        removePacked = {},
        devices = devices,
        rings = { GroupStartRings { _, callId, ourRoot, recipient, _ -> rung += Triple(callId, ourRoot, recipient) } },
        awaits = { _, to -> to in noSession },
        draw = longest,
    ) { now }

    private suspend fun owed() = database.messageControlOutboxDao().getAll().map { ControlOutboxKind.valueOf(it.kind) to it.recipientDid }

    @Test
    fun `a plain flush leaves a name and a picture queued`() = runTest {
        val changes = mapOf<ControlOutboxKind, suspend () -> Unit>(
            ControlOutboxKind.PROFILE_NAME to { repo.setDisplayName("Ana") },
            ControlOutboxKind.PROFILE_AVATAR to { repo.setAvatar(JPEG) },
        )
        for ((kind, change) in changes) {
            change()
            repo.flush()
            assertTrue("$kind went out alone", sent.isEmpty())
            assertTrue("$kind was dropped", owed().any { it.first == kind })
        }
    }

    @Test
    fun `a rename and a picture the creator sets go to every member in the next flush`() = runTest {
        repo.renameGroup(OWN_GROUP, "Friends")
        repo.setGroupAvatar(OWN_GROUP, JPEG)

        repo.flush()

        assertEquals(listOf(DidCommTypes.GROUP_INFO to MEMBER_A, DidCommTypes.GROUP_INFO to MEMBER_A), sent)
        assertTrue(owed().isEmpty())
    }

    private suspend fun oweQuiet(kind: ControlOutboxKind, body: String) {
        database.messageControlOutboxDao().enqueue(MessageControlOutboxEntity(kind.name, DIRECT, "", "", PEER, now, body))
    }

    @Test
    fun `a devices row and a spare row stay queued on a plain flush, go behind a frame to their recipient, and a newer devices row replaces the older`() = runTest {
        oweQuiet(ControlOutboxKind.DEVICES, JSONObject().put("list", "old").toString())
        oweQuiet(ControlOutboxKind.DEVICES, JSONObject().put("list", "new").toString())
        oweQuiet(ControlOutboxKind.SPARE, JSONObject().put("otk", "x").toString())

        repo.flush()

        assertTrue(sent.isEmpty())
        assertEquals(setOf(ControlOutboxKind.DEVICES to PEER, ControlOutboxKind.SPARE to PEER), owed().toSet())
        assertEquals("new", JSONObject(database.messageControlOutboxDao().getAll().first { it.kind == ControlOutboxKind.DEVICES.name }.payload!!).getString("list"))

        repo.releaseBehind(PEER)

        assertEquals(setOf(DeviceFrames.TYPE_DEVICES to PEER, DeviceFrames.TYPE_SPARE to PEER), sent.toSet())
        assertTrue(owed().isEmpty())
    }

    @Test
    fun `a list the person said goes at once leaves on a plain pass with nothing kept in memory, and a quiet removal's waits`() = runTest {
        val dao = database.messageControlOutboxDao()
        val list = JSONObject().put("list", "removed").toString()
        dao.enqueue(MessageControlOutboxEntity(ControlOutboxKind.DEVICES.name, DIRECT, "", "", PEER, now, list, RemovalTelling.AT_ONCE))
        dao.enqueue(MessageControlOutboxEntity(ControlOutboxKind.DEVICES.name, OTHER, "", "", OTHER_PEER, now, list, RemovalTelling.QUIET))

        repo.flush()

        assertEquals(listOf(DeviceFrames.TYPE_DEVICES to PEER), sent)
        assertEquals(listOf(ControlOutboxKind.DEVICES to OTHER_PEER), owed())
    }

    @Test
    fun `the devices rows of one chat leave when asked, with no row of another kind or chat`() = runTest {
        oweQuiet(ControlOutboxKind.DEVICES, JSONObject().put("list", "mine").toString())
        oweQuiet(ControlOutboxKind.SPARE, JSONObject().put("otk", "x").toString())
        database.messageControlOutboxDao().enqueue(MessageControlOutboxEntity(ControlOutboxKind.DEVICES.name, OTHER, "", "", OTHER_PEER, now, JSONObject().put("list", "other").toString()))
        repo.setDisplayName("Ana")

        assertEquals(emptyList<String>(), repo.releaseDevicesOf(DIRECT))

        assertEquals(listOf(DeviceFrames.TYPE_DEVICES to PEER), sent)
        assertTrue(owed().containsAll(listOf(ControlOutboxKind.SPARE to PEER, ControlOutboxKind.DEVICES to OTHER_PEER, ControlOutboxKind.PROFILE_NAME to PEER)))
    }

    @Test
    fun `asking for the devices rows of a chat leaves the mark of a removal, and no mark of its own when it is cancelled`() = runTest {
        oweQuiet(ControlOutboxKind.DEVICES, JSONObject().put("list", "removed").toString())
        result = WireResult.HELD
        repo.releaseDevices(DIRECT, PEER)
        repo.releaseDevicesOf(DIRECT)

        sent.clear()
        result = WireResult.ACKED
        repo.flush()
        assertEquals("the removal is still owed at once", listOf(DeviceFrames.TYPE_DEVICES to PEER), sent)

        oweQuiet(ControlOutboxKind.DEVICES, JSONObject().put("list", "announced").toString())
        duringSend = { throw CancellationException() }
        assertTrue(runCatching { repo.releaseDevicesOf(DIRECT) }.exceptionOrNull() is CancellationException)

        duringSend = {}
        sent.clear()
        repo.flush()
        assertTrue("nobody waits for it, so it does not leave alone", sent.isEmpty())
        assertEquals(listOf(ControlOutboxKind.DEVICES to PEER), owed())
    }

    @Test
    fun `a recipient that cannot be told is named and holds up no other, and its row stays quiet`() = runTest {
        database.groupMemberDao().insertMember(GroupMemberEntity(OWN_GROUP, PEER, "B", isSelf = false, addedAt = 0, adminDid = null))
        for (member in listOf(MEMBER_A, PEER)) {
            database.messageControlOutboxDao().enqueue(MessageControlOutboxEntity(ControlOutboxKind.DEVICES.name, OWN_GROUP, "", "", member, now, JSONObject().put("list", "l").toString()))
        }
        noSession += MEMBER_A

        // Nothing is packed for the one with no session, however often it is asked for: packing it would ask for a session
        repeat(3) { assertEquals(listOf(MEMBER_A), repo.releaseDevicesOf(OWN_GROUP)) }
        assertEquals(listOf(PEER), sent.map { it.second })

        // A row that could not leave is not left marked: nobody waits for it any more, and a later pass does not send it alone
        noSession.clear()
        result = WireResult.HELD
        assertEquals(listOf(MEMBER_A), repo.releaseDevicesOf(OWN_GROUP))
        sent.clear()
        result = WireResult.ACKED
        repo.flush()
        assertTrue(sent.isEmpty())
        assertEquals(listOf(ControlOutboxKind.DEVICES to MEMBER_A), owed())
    }

    @Test
    fun `releasing behind a DID sends its quiet rows and no other recipient's`() = runTest {
        repo.setDisplayName("Ana")

        repo.releaseBehind(PEER)

        assertEquals(listOf(DidCommTypes.PROFILE to PEER), sent)
        assertEquals(setOf(ControlOutboxKind.PROFILE_NAME to OTHER_PEER, ControlOutboxKind.PROFILE_NAME to MEMBER_A), owed().toSet())
    }

    @Test
    fun `a frame that was taken sends the quiet rows of its recipient in the same flush`() = runTest {
        repo.setDisplayName("Ana")
        repo.setChatTimer(DIRECT, 300)

        repo.flush()

        assertEquals(listOf(ChatTimerCodec.TYPE_CHAT_TIMER to PEER, DidCommTypes.PROFILE to PEER), sent)
    }

    @Test
    fun `a frame that was refused, held or without a session sends nothing behind it`() = runTest {
        for (answer in listOf(WireResult.REFUSED, WireResult.HELD, WireResult.NO_SESSION, WireResult.UNCONFIRMED)) {
            sent.clear()
            result = answer
            repo.setDisplayName("Ana $answer")
            repo.setChatTimer(DIRECT, 300 + answer.ordinal)

            repo.flush()

            assertTrue("$answer released a quiet row", sent.none { it.first == DidCommTypes.PROFILE })
        }
    }

    @Test
    fun `a quiet row older than 31 days stays and a plain row is dropped`() = runTest {
        repo.setDisplayName("Ana")
        repo.setChatTimer(OTHER, 300)
        now += 32 * DAY

        val summary = repo.flush()

        assertEquals(1, summary.dropped)
        assertEquals(setOf(ControlOutboxKind.PROFILE_NAME), owed().map { it.first }.toSet())
    }

    @Test
    fun `a released pass that ends held leaves the rows quiet for the next plain flush`() = runTest {
        repo.setDisplayName("Ana")
        result = WireResult.HELD
        repo.releaseBehind(PEER)
        result = WireResult.ACKED
        sent.clear()

        repo.flush()

        assertTrue(sent.isEmpty())
        assertTrue(owed().contains(ControlOutboxKind.PROFILE_NAME to PEER))
    }

    @Test
    fun `the profile a handshake owes goes out in the next pass and the one an unblock owes does not`() = runTest {
        database.accountDao().setNameRev(5)

        repo.owePeerProfile(DIRECT, handshake = false)
        repo.flush()
        assertTrue(sent.isEmpty())

        repo.owePeerProfile(DIRECT, handshake = true)
        repo.flush()
        assertEquals(listOf(DidCommTypes.PROFILE to PEER), sent)
    }

    @Test
    fun `the group name owed to a new member and the profile owed to a peer whose ratchet was reset go out at once`() = runTest {
        database.accountDao().setNameRev(5)
        database.conversationDao().setNameRev(OWN_GROUP, 3)

        repo.oweGroupInfo(OWN_GROUP, listOf(MEMBER_A))
        repo.sendGroupInfoNow(OWN_GROUP, listOf(MEMBER_A))
        repo.flush()
        assertEquals(listOf(DidCommTypes.GROUP_INFO to MEMBER_A), sent)

        sent.clear()
        repo.owePeerProfile(OUR, PEER)
        repo.flush()
        assertEquals(listOf(DidCommTypes.PROFILE to PEER), sent)
    }

    @Test
    fun `deleting a conversation clears the rows its outbox owed`() = runTest {
        repo.setDisplayName("Ana")
        repo.setChatTimer(DIRECT, 300)

        database.conversationDao().deleteConversationById(DIRECT)

        assertTrue(database.messageControlOutboxDao().getAll().none { it.conversationId == DIRECT })
        assertEquals(2, database.messageControlOutboxDao().getAll().size)
    }

    @Test
    fun `a release sends only the quiet rows of its DID, no other chat's frame and no init`() = runTest {
        repo.setDisplayName("Ana")
        repo.setChatTimer(OTHER, 300)
        result = WireResult.NO_SESSION

        repo.releaseBehind(PEER)

        assertEquals(listOf(DidCommTypes.PROFILE to PEER), sent)
        assertTrue(owed().contains(ControlOutboxKind.TIMER to OTHER_PEER))
    }

    @Test
    fun `a new member who has no session yet is sent the group name once the session is ready`() = runTest {
        database.conversationDao().setNameRev(OWN_GROUP, 3)
        repo.oweGroupInfo(OWN_GROUP, listOf(MEMBER_A))
        repo.sendGroupInfoNow(OWN_GROUP, listOf(MEMBER_A))
        result = WireResult.NO_SESSION
        repo.flush()
        result = WireResult.ACKED
        sent.clear()

        repo.flush()

        assertEquals(listOf(DidCommTypes.GROUP_INFO to MEMBER_A), sent)
        assertTrue(owed().none { it.second == MEMBER_A && it.first == ControlOutboxKind.GROUP_NAME })
    }

    @Test
    fun `a release that comes in during a pass is not lost`() = runTest {
        repo.setDisplayName("Ana")
        repo.setChatTimer(DIRECT, 300)
        duringSend = { to -> if (to == PEER && sent.size == 1) repo.releaseBehind(OTHER_PEER) }

        repo.flush()

        assertEquals(setOf(PEER, OTHER_PEER), sent.filter { it.first == DidCommTypes.PROFILE }.map { it.second }.toSet())
    }

    @Test
    fun `a waking frame of a chat releases the receipts owed behind it, a quiet one does not`() = runTest {
        repo.setDisplayName("Ana")
        repo.flush()
        assertTrue(receiptReleases.isEmpty())

        repo.setChatTimer(DIRECT, 300)
        repo.flush()

        assertEquals(listOf(DIRECT to PEER), receiptReleases)
    }

    @Test
    fun `a quiet row whose recipient has left the group is dropped without a frame`() = runTest {
        repo.renameGroup(OWN_GROUP, "Friends")
        database.groupMemberDao().markLeft(OWN_GROUP, MEMBER_A, now, "LEFT")

        val summary = repo.flush()

        assertTrue(sent.isEmpty())
        assertEquals(1, summary.dropped)
        assertTrue(owed().none { it.first == ControlOutboxKind.GROUP_NAME })
    }

    // a group call's frames

    private val call = GroupCallStart(OWN_GROUP, "3f2b8c1e-5a7d-4c9e-9b1a-0d4e6f8a2c10", ByteArray(32) { it.toByte() }, GroupCallMedia.AUDIO)

    @Test
    fun `a start goes to each member as a waking frame carrying its stored body, and its row goes with the ACK`() = runTest {
        assertTrue(repo.startGroupCall(call))

        repo.flush()

        assertEquals(listOf(DidCommTypes.GCALL_START to MEMBER_A), sent)
        assertEquals(emptyList<Pair<ControlOutboxKind, String>>(), owed())
    }

    @Test
    fun `a start has left once the mediator took it or may have, and not while it waits for a session`() = runTest {
        for ((answer, left) in listOf(WireResult.NO_SESSION to false, WireResult.HELD to false, WireResult.UNCONFIRMED to true, WireResult.ACKED to true)) {
            result = answer
            val start = GroupCallStart(OWN_GROUP, UUID.randomUUID().toString(), ByteArray(32), GroupCallMedia.AUDIO)
            repo.startGroupCall(start)
            repo.flush()
            assertEquals(answer.name, left, repo.groupStartLeft(start.callId))
        }
    }

    @Test
    fun `a member is rung once its start is taken, and not for a start the mediator refused`() = runTest {
        result = WireResult.REFUSED
        repo.startGroupCall(call)
        repo.flush()
        assertEquals(emptyList<Triple<String, String, String>>(), rung)

        result = WireResult.ACKED
        repo.startGroupCall(call)
        repo.flush()
        assertEquals(listOf(Triple(call.callId, OWN_GROUP_DID, MEMBER_A)), rung)
    }

    @Test
    fun `an end never leaves alone and goes behind the next frame to its member`() = runTest {
        repo.endGroupCall(OWN_GROUP, call.callId)

        repo.flush()
        assertEquals(emptyList<Pair<String, String>>(), sent)
        assertEquals(listOf(ControlOutboxKind.GCALL_END to MEMBER_A), owed())

        repo.releaseBehind(MEMBER_A)
        assertEquals(listOf(DidCommTypes.GCALL_END to MEMBER_A), sent)
    }

    @Test
    fun `an end leaves by itself only within a minute of its own start being taken`() = runTest {
        listOf(20_000L to true, 59_999L to true, 60_000L to false, 300_000L to false).forEachIndexed { index, (age, leaves) ->
            val callId = "3f2b8c1e-5a7d-4c9e-9b1a-0d4e6f8a2c2$index"
            repo.startGroupCall(GroupCallStart(OWN_GROUP, callId, ByteArray(32), GroupCallMedia.AUDIO))
            repo.flush()
            sent.clear()

            now += age
            repo.endGroupCall(OWN_GROUP, callId)
            repo.flush()

            assertEquals("$age ms after the start", if (leaves) listOf(DidCommTypes.GCALL_END to MEMBER_A) else emptyList(), sent)
            // What stays owed goes behind the next frame, so it is not in the way of the next case
            repo.releaseBehind(MEMBER_A)
        }
    }

    @Test
    fun `a call that ends before its start left tells nobody anything`() = runTest {
        repo.startGroupCall(call)

        repo.endGroupCall(OWN_GROUP, call.callId)
        repo.flush()

        assertEquals(emptyList<Pair<String, String>>(), sent)
        assertEquals(emptyList<Pair<ControlOutboxKind, String>>(), owed())
    }

    @Test
    fun `a start that a restart finds unsent is dropped`() = runTest {
        repo.startGroupCall(call)

        newRepo().flush()

        assertEquals(emptyList<Pair<String, String>>(), sent)
        assertEquals(emptyList<Pair<ControlOutboxKind, String>>(), owed())
    }

    @Test
    fun `a call that ends while its start is on the wire still tells the member it ended`() = runTest {
        repo.startGroupCall(call)
        duringSend = {
            duringSend = {}
            repo.endGroupCall(OWN_GROUP, call.callId)
        }

        repo.flush()

        assertEquals(listOf(DidCommTypes.GCALL_START to MEMBER_A), sent)
        assertEquals(listOf(ControlOutboxKind.GCALL_END to MEMBER_A), owed())
    }

    @Test
    fun `a start or an end older than the room's 12 hours is dropped, though an end is quiet`() = runTest {
        repo.startGroupCall(call)
        repo.endGroupCall(OWN_GROUP, "3f2b8c1e-5a7d-4c9e-9b1a-0d4e6f8a2c11")
        now += 13 * 60 * 60 * 1000L

        repo.flush()

        assertEquals(emptyList<Pair<ControlOutboxKind, String>>(), owed().filter { it.first == ControlOutboxKind.GCALL_START })
        repo.releaseBehind(MEMBER_A)
        assertEquals(emptyList<Pair<String, String>>(), sent)
    }

    @Test
    fun `our ring key is owed to each member once, goes behind a frame to it as the key is then, and a withdrawn one goes to nobody`() = runTest {
        suspend fun ownKey() = database.groupRingKeyDao().keyOf(OWN_GROUP, OWN_GROUP_DID)!!
        assertTrue("the first pass makes a key", repo.reconcileGroupRingKey(OWN_GROUP))
        assertFalse("the next one changes nothing", repo.reconcileGroupRingKey(OWN_GROUP))
        repo.flush()
        assertEquals(emptyList<Pair<String, String>>(), sent)
        assertEquals(listOf(ControlOutboxKind.GCALL_RING_KEY to MEMBER_A), owed())

        val first = ownKey()
        database.groupRingKeyDao().markSent(OWN_GROUP, "did:peer:2.EzGone", now)
        assertTrue("a DID that holds it is gone", repo.reconcileGroupRingKey(OWN_GROUP))
        repo.releaseBehind(MEMBER_A)

        assertEquals(listOf(DidCommTypes.GCALL_RING_KEY to MEMBER_A), sent)
        val carried = GroupCallCodec.parseRingKey(JSONObject(envelopes.last()).getJSONObject("body"))!!
        assertArrayEquals(ownKey(), carried.key)
        assertFalse(first.contentEquals(carried.key))

        database.groupRingKeyDao().clearSent(MEMBER_A)
        repo.reconcileGroupRingKey(OWN_GROUP)
        database.groupRingKeyDao().withdraw()
        repo.releaseBehind(MEMBER_A)
        assertEquals(1, sent.size)
        assertEquals(emptyList<Pair<ControlOutboxKind, String>>(), owed())
    }

    @Test
    fun `a ring key waits past the life of a call without keeping a pass owed, and one that is refused is owed again`() = runTest {
        repo.reconcileGroupRingKey(OWN_GROUP)
        now += 31 * DAY
        assertEquals(ControlFlushSummary(sent = 0, dropped = 0, owed = 0), repo.flush())
        assertEquals(listOf(ControlOutboxKind.GCALL_RING_KEY to MEMBER_A), owed())

        result = WireResult.REFUSED
        repo.releaseBehind(MEMBER_A)
        assertEquals(emptyList<Pair<ControlOutboxKind, String>>(), owed())

        assertFalse("the key itself stays", repo.reconcileGroupRingKey(OWN_GROUP))
        assertEquals(listOf(ControlOutboxKind.GCALL_RING_KEY to MEMBER_A), owed())
    }

    @Test
    fun `a member that leaves after a ring key to it was refused still has ours made anew`() = runTest {
        repo.reconcileGroupRingKey(OWN_GROUP)
        result = WireResult.REFUSED
        repo.releaseBehind(MEMBER_A)
        database.groupMemberDao().markLeft(OWN_GROUP, MEMBER_A, now, "LEFT")

        assertTrue(repo.reconcileGroupRingKey(OWN_GROUP))
    }

    @Test
    fun `where a linked device was listed the ring key stays and its number goes a day past the hour, at a time drawn for the group`() = runTest {
        val keys = database.groupRingKeyDao()
        suspend fun own() = keys.rows(OWN_GROUP).single { it.did == OWN_GROUP_DID }
        suspend fun passAt(time: Long): Long {
            now = time
            assertFalse("the key stays", repo.reconcileGroupRingKey(OWN_GROUP))
            return own().n!!
        }
        repo.reconcileGroupRingKey(OWN_GROUP)
        val first = own()
        assertEquals("a day past the hour it was made in, and one", NOW - NOW % HOUR + DAY + 1, first.n)
        repo.releaseBehind(MEMBER_A)

        assertEquals("no linked device was listed", first.n, passAt(NOW + 20 * DAY))
        database.deviceDao().putDevice(DeviceEntity(deviceDid = "did:key:zOurTablet", rootDid = OWN_GROUP_DID, ik = null))
        database.deviceDao().retireDevice("did:key:zOurTablet", now)
        val start = now
        assertEquals("the first look draws a time and raises nothing", first.n, passAt(start))
        assertEquals(first.n, passAt(start + 5 * DAY - 1))
        assertEquals(emptyList<Pair<ControlOutboxKind, String>>(), owed())

        val raised = start + 5 * DAY
        assertEquals(raised - raised % HOUR + DAY, passAt(raised))
        assertArrayEquals(first.key, own().key)
        assertEquals(listOf(ControlOutboxKind.GCALL_RING_KEY to MEMBER_A), owed())
        assertEquals("nine days to the next", own().n, passAt(raised + 9 * DAY - 1))
        assertEquals((raised + 9 * DAY).let { it - it % HOUR + DAY }, passAt(raised + 9 * DAY))

        // A clock set back leaves a time no draw gives: it is drawn anew
        val held = own().n
        assertEquals(held, passAt(raised - 30 * DAY))
        assertTrue(passAt(raised - 25 * DAY) > held!!)
    }

    @Test
    fun `the account raises one group's ring key number a day, of those due the one that has waited longest, and a leaver waits for none of it`() = runTest {
        val second = "group-second"
        val secondDid = "did:key:zOurSecondGroup"
        database.conversationDao().insertConversation(entity(second, ConversationType.GROUP, name = "Work", participants = listOf(participant(secondDid, true), participant(MEMBER_A, false))))
        for ((did, self) in listOf(secondDid to true, MEMBER_A to false)) database.groupMemberDao().insertMember(GroupMemberEntity(second, did, "Old", isSelf = self, addedAt = 0))
        val keys = database.groupRingKeyDao()
        val among = listOf(OWN_GROUP, second)
        suspend fun pass(groups: List<String> = among) = groups.forEach { repo.reconcileGroupRingKey(it, among) }
        suspend fun numbers() = listOf(OWN_GROUP to OWN_GROUP_DID, second to secondDid).map { (group, did) -> keys.rows(group).single { it.did == did }.n!! }
        pass()
        for (root in listOf(OWN_GROUP_DID, secondDid)) database.deviceDao().putDevice(DeviceEntity(deviceDid = "did:key:zTabletOf$root", rootDid = root, ik = null))
        val (first, other) = numbers()
        now += 3 * DAY
        var raised = now - now % HOUR + DAY

        // Both due, the second one longer
        keys.setRaiseDue(OWN_GROUP, now - DAY)
        keys.setRaiseDue(second, now - 2 * DAY)
        val since = now - DAY
        pass()
        assertEquals(listOf(first, raised), numbers())
        assertEquals("the one passed over draws a new time", now + 9 * DAY, keys.raiseDue(OWN_GROUP))

        // It is due again, and the second since before that: it keeps its place, whichever the pass comes to first
        now += 9 * DAY
        keys.setRaiseDue(second, now - 3 * DAY)
        assertTrue(since < now - 3 * DAY)
        pass(among.reversed())
        val secondBefore = raised
        raised = now - now % HOUR + DAY
        assertEquals(listOf(raised, secondBefore), numbers())

        // Nothing more for a day, and the one due stays due
        keys.setRaiseDue(second, now)
        val held = now
        now += DAY - 1
        pass()
        assertEquals(listOf(raised, secondBefore), numbers())
        assertEquals(held, keys.raiseDue(second))
        now += 1
        pass()
        assertEquals(listOf(raised, now - now % HOUR + DAY), numbers())

        database.groupMemberDao().markLeft(OWN_GROUP, MEMBER_A, now, "LEFT")
        assertTrue("a leaver makes a new key at once", repo.reconcileGroupRingKey(OWN_GROUP, among))
    }

    @Test
    fun `only a member's first key has ours go to it once more, a new session has it go again, and a member that leaves meanwhile has ours made anew`() = runTest {
        val keys = database.groupRingKeyDao()
        suspend fun sentAfter(n: Long): Int {
            keys.store(OWN_GROUP, MEMBER_A, ByteArray(32), n)
            repeat(2) {
                assertFalse("our key stays", repo.reconcileGroupRingKey(OWN_GROUP))
                repo.releaseBehind(MEMBER_A)
            }
            return sent.size
        }
        repo.reconcileGroupRingKey(OWN_GROUP)
        repo.releaseBehind(MEMBER_A)
        assertEquals(1, sent.size)

        assertEquals(listOf(2, 2, 2, 2, 2), listOf(5L, 5L, 4L, 6L, 7L).map { sentAfter(it) })
        assertEquals(emptyList<String>(), keys.observeOwedAgain().first())

        // It set Nyx up anew under the same DID: its new session is what says that ours is gone there
        keys.clearSent(MEMBER_A)
        assertEquals(listOf(3, 3), listOf(8L, 9L).map { sentAfter(it) })

        keys.delete(OWN_GROUP, listOf(MEMBER_A))
        repo.reconcileGroupRingKey(OWN_GROUP)
        repo.releaseBehind(MEMBER_A)
        assertEquals(4, sent.size)
        keys.store(OWN_GROUP, MEMBER_A, ByteArray(32), 10)
        assertEquals(listOf("$OWN_GROUP $MEMBER_A"), keys.observeOwedAgain().first())
        database.groupMemberDao().markLeft(OWN_GROUP, MEMBER_A, now, "LEFT")
        assertTrue(repo.reconcileGroupRingKey(OWN_GROUP))
        repo.releaseBehind(MEMBER_A)
        assertEquals("nothing for a member that left", 4, sent.size)
    }

    @Test
    fun `a linked device's ring key is of its own DID and goes as a type of its own`() = runTest {
        val tablet = "did:key:zOurTablet"
        database.deviceDao().putDevice(DeviceEntity(deviceDid = tablet, rootDid = OWN_GROUP_DID, ik = null, thisDevice = true))
        val linked = newRepo(
            object : PeerDevices by PeerDevices.None {
                override suspend fun ourDeviceDid(root: String) = if (root == OWN_GROUP_DID) tablet else root
            },
        )

        assertTrue("the first pass makes a key", linked.reconcileGroupRingKey(OWN_GROUP))
        assertFalse("the next one finds it", linked.reconcileGroupRingKey(OWN_GROUP))
        linked.flush()
        assertEquals("it never leaves alone", emptyList<Pair<String, String>>(), sent)
        linked.releaseBehind(MEMBER_A)

        assertEquals(listOf(DidCommTypes.GCALL_RING_KEY_DEVICE to MEMBER_A), sent)
        val keys = database.groupRingKeyDao()
        assertArrayEquals(keys.keyOf(OWN_GROUP, tablet), GroupCallCodec.parseRingKey(JSONObject(envelopes.last()).getJSONObject("body"))!!.key)
        assertEquals("nothing under the root the phone's key would have", null, keys.keyOf(OWN_GROUP, OWN_GROUP_DID))

        val made = keys.rows(OWN_GROUP).single { it.did == tablet }.n
        suspend fun owedAt(time: Long): Boolean {
            now = time
            assertFalse("the key and its number stay", linked.reconcileGroupRingKey(OWN_GROUP))
            assertEquals(made, keys.rows(OWN_GROUP).single { it.did == tablet }.n)
            return owed().isNotEmpty()
        }
        assertFalse("not before the time drawn, from its number where that is ahead of the clock", owedAt(made!! + 9 * DAY - 1))
        assertTrue(owedAt(made + 9 * DAY))
    }

    @Test
    fun `a member that moved to another DID is owed the same ring key there`() = runTest {
        repo.reconcileGroupRingKey(OWN_GROUP)
        database.groupMemberDao().moveDid(OWN_GROUP, from = MEMBER_A, to = "did:key:zMemberAMoved", at = now)

        assertFalse(repo.reconcileGroupRingKey(OWN_GROUP))

        assertTrue(ControlOutboxKind.GCALL_RING_KEY to "did:key:zMemberAMoved" in owed())
    }
}
