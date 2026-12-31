package com.nyx.nyxchat.data.repository

import androidx.room.Room
import com.nyx.nyxchat.data.attachments.transfer.InlineTransactionRunner
import com.nyx.nyxchat.data.local.database.TestAppDatabase
import com.nyx.nyxchat.data.local.database.entity.ChatDeleteOutboxEntity
import com.nyx.nyxchat.data.local.database.entity.ControlOutboxKind
import com.nyx.nyxchat.data.local.database.entity.GroupMemberEntity
import com.nyx.nyxchat.data.local.database.mapper.ConversationMapper
import com.nyx.nyxchat.domain.control.ChatTimer
import com.nyx.nyxchat.domain.control.ChatTimerCodec
import com.nyx.nyxchat.domain.control.ControlWire
import com.nyx.nyxchat.domain.control.SystemLine
import com.nyx.nyxchat.domain.control.SystemLineCodec
import com.nyx.nyxchat.domain.control.WireResult
import com.nyx.nyxchat.domain.gcall.GroupCallMedia
import com.nyx.nyxchat.domain.gcall.GroupCallStart
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.model.DidCommTypes
import com.nyx.nyxchat.domain.model.MessageType
import com.nyx.nyxchat.domain.model.Participant
import com.nyx.nyxchat.domain.model.ParticipantRole
import com.nyx.nyxchat.domain.repository.TimerChange
import com.nyx.nyxchat.utils.Base64Url
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.concurrent.Executor

/**
 * The send side of the chat timer: setting it, the outbox row each recipient is owed, and the
 * flush that sends it ([ControlOutboxRepositoryImpl]) over a real in-memory database and a fake
 * wire. Covers idempotency (a replay sends the current state under a new id, and an ACK removes the
 * row only when nothing was queued meanwhile), a kill between the commit and the flush, bounded
 * retries, and the chats that carry no timer.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class ControlOutboxRepositoryImplTest {

    private companion object {
        const val DIRECT = "direct-1"
        const val GROUP = "group-1"
        const val WHISTLE = "whistle-1"
        const val NOTE = "note-1"
        const val OUR = "did:key:zOur"
        const val PEER = "did:key:zPeer"
        const val OUR_GROUP_DID = "did:key:zOurGroup"
        const val MEMBER_A = "did:key:zMemberA"
        const val MEMBER_B = "did:key:zMemberB"
        const val NOW = 1_800_000_000_000L
        const val DAY = 86_400_000L
    }

    private lateinit var database: TestAppDatabase
    private var now = NOW
    private val wire = FakeWire()

    @Before
    fun setUp() = runTest {
        val direct = Executor { it.run() }
        database = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), TestAppDatabase::class.java)
            .allowMainThreadQueries()
            .setQueryExecutor(direct)
            .setTransactionExecutor(direct)
            .build()
        database.conversationDao().insertConversation(entity(DIRECT, ConversationType.DIRECT, participants = listOf(participant(PEER, false), participant(OUR, true))))
        database.conversationDao().insertConversation(entity(GROUP, ConversationType.GROUP))
        database.conversationDao().insertConversation(entity(WHISTLE, ConversationType.WHISTLE, participants = listOf(participant("did:org", false), participant(OUR, true))))
        database.conversationDao().insertConversation(entity(NOTE, ConversationType.NOTE_TO_SELF, participants = listOf(participant("note-to-self-me", true))))
        for ((did, self) in listOf(OUR_GROUP_DID to true, MEMBER_A to false, MEMBER_B to false)) {
            database.groupMemberDao().insertMember(GroupMemberEntity(GROUP, did, "n", isSelf = self, addedAt = 0))
        }
    }

    @After
    fun tearDown() {
        database.close()
    }

    private fun participant(id: String, self: Boolean) = Participant(id, "n", null, ParticipantRole.MEMBER, 0L, self)

    private fun entity(
        id: String,
        type: ConversationType,
        status: ConversationStatus = ConversationStatus.ACTIVE,
        participants: List<Participant> = emptyList(),
    ) = ConversationMapper.toEntity(
        Conversation(
            id = id,
            name = null,
            participants = participants,
            lastMessage = null,
            unreadCount = 0,
            isPinned = false,
            createdAt = 0,
            updatedAt = 0,
            type = type,
            status = status,
            avatarUrl = null,
        ),
    )

    /** A fresh repository over the same database: a new process, with no attempt counts. */
    private fun repository() = ControlOutboxRepositoryImpl(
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
        removePacked = {},
    ) { now }

    private val repo by lazy { repository() }

    private suspend fun owed() = database.messageControlOutboxDao().getAll().filter { it.kind == ControlOutboxKind.TIMER.name }

    private suspend fun conversation(id: String) = database.conversationDao().getConversationById(id)!!

    private class FakeWire : ControlWire {
        class Sent(val envelope: String, val from: String, val to: String) {
            val body: JSONObject get() = JSONObject(envelope).getJSONObject("body")
            val id: String get() = JSONObject(envelope).getString("id")
            val type: String get() = JSONObject(envelope).getString("type")
        }

        val sent = mutableListOf<Sent>()
        var result: (Sent) -> WireResult = { WireResult.ACKED }
        var beforeAnswer: suspend (Sent) -> Unit = {}

        override suspend fun send(envelope: String, from: String, to: String, dial: Boolean): WireResult {
            val frame = Sent(envelope, from, to)
            sent += frame
            beforeAnswer(frame)
            return result(frame)
        }
    }

    // setChatTimer

    @Test
    fun `should store the next revision, a system line and one row for the peer of a direct chat`() = runTest {
        val change = repo.setChatTimer(DIRECT, 3_600)

        assertEquals(TimerChange.CHANGED, change)
        val stored = conversation(DIRECT)
        assertEquals(3_600, stored.disappearSecs)
        assertEquals(1L, stored.disappearRev)
        assertEquals(listOf(PEER), owed().map { it.recipientDid })
        val line = database.messageDao().getMessagesForConversation(DIRECT).first().single { it.type == MessageType.SYSTEM.name }
        assertEquals(SystemLine.TimerChanged(3_600, OUR), SystemLineCodec.decode(line.content))
        assertEquals(NOW, line.timestamp)
    }

    @Test
    fun `should owe every other member of a group under the group DID`() = runTest {
        repo.setChatTimer(GROUP, 86_400)

        assertEquals(setOf(MEMBER_A, MEMBER_B), owed().map { it.recipientDid }.toSet())
        val line = database.messageDao().getMessagesForConversation(GROUP).first().single { it.type == MessageType.SYSTEM.name }
        assertEquals(SystemLine.TimerChanged(86_400, OUR_GROUP_DID), SystemLineCodec.decode(line.content))
    }

    @Test
    fun `should leave a chat that already has the lifetime alone`() = runTest {
        repo.setChatTimer(DIRECT, 300)

        assertEquals(TimerChange.UNCHANGED, repo.setChatTimer(DIRECT, 300))
        assertEquals(1L, conversation(DIRECT).disappearRev)
        assertEquals(1, owed().size)
    }

    @Test
    fun `should count turning it off as a change once a lifetime was set`() = runTest {
        repo.setChatTimer(DIRECT, 300)

        assertEquals(TimerChange.CHANGED, repo.setChatTimer(DIRECT, 0))

        assertEquals(2L, conversation(DIRECT).disappearRev)
        assertEquals(0, conversation(DIRECT).disappearSecs)
    }

    @Test
    fun `should not start a chat on off`() = runTest {
        assertEquals(TimerChange.UNCHANGED, repo.setChatTimer(DIRECT, 0))
        assertEquals(0L, conversation(DIRECT).disappearRev)
        assertTrue(owed().isEmpty())
    }

    @Test
    fun `should refuse a whistle, a note and a lifetime out of range`() = runTest {
        assertEquals(TimerChange.REFUSED, repo.setChatTimer(WHISTLE, 3_600))
        assertEquals(TimerChange.REFUSED, repo.setChatTimer(NOTE, 3_600))
        assertEquals(TimerChange.REFUSED, repo.setChatTimer(DIRECT, 29))
        assertEquals(TimerChange.REFUSED, repo.setChatTimer(DIRECT, ChatTimerCodec.MAX_SECS + 1))
        assertEquals(TimerChange.REFUSED, repo.setChatTimer("missing", 3_600))

        assertEquals(0, conversation(WHISTLE).disappearSecs)
        assertTrue(owed().isEmpty())
        assertTrue(database.messageDao().getMessagesForConversation(WHISTLE).first().isEmpty())
    }

    @Test
    fun `should refuse a chat that is pending or closed`() = runTest {
        database.conversationDao().updateStatus(DIRECT, ConversationStatus.PENDING.name)
        assertEquals(TimerChange.REFUSED, repo.setChatTimer(DIRECT, 3_600))

        database.conversationDao().updateStatus(DIRECT, ConversationStatus.CLOSED.name)
        assertEquals(TimerChange.REFUSED, repo.setChatTimer(DIRECT, 3_600))
    }

    // flush

    @Test
    fun `should send the timer from our DID to each recipient and clear the rows on ACK`() = runTest {
        repo.setChatTimer(GROUP, 3_600)

        val summary = repo.flush()

        assertEquals(2, summary.sent)
        assertEquals(0, summary.owed)
        assertEquals(setOf(MEMBER_A, MEMBER_B), wire.sent.map { it.to }.toSet())
        wire.sent.forEach {
            assertEquals(OUR_GROUP_DID, it.from)
            assertEquals(ChatTimerCodec.TYPE_CHAT_TIMER, it.type)
            assertEquals(3_600, it.body.getInt("secs"))
            assertEquals(1L, it.body.getLong("rev"))
        }
        assertTrue(owed().isEmpty())
    }

    @Test
    fun `should send for a mailbox only what is owed from it`() = runTest {
        repo.setChatTimer(GROUP, 3_600)
        repo.setChatTimer(DIRECT, 3_600)
        database.chatDeleteOutboxDao().enqueue(ChatDeleteOutboxEntity(ourDid = "did:key:zOther", peerDid = "did:key:zOtherPeer", queuedAt = NOW))

        repo.flushFrom(OUR, queuedBy = Long.MAX_VALUE)

        assertEquals(listOf(OUR to PEER), wire.sent.map { it.from to it.to })
        assertEquals(setOf(MEMBER_A, MEMBER_B), owed().map { it.recipientDid }.toSet())
    }

    @Test
    fun `should send a frame the receiver reads back as the same timer`() = runTest {
        repo.setChatTimer(DIRECT, 604_800)
        repo.flush()

        val frame = wire.sent.single()
        val parsed = ChatTimerCodec.ofFrame(frame.body)

        assertEquals(ChatTimer(604_800, 1L), parsed)
        assertNotEquals("the frame is a message of its own, never the id of anything it is about", "", frame.id)
    }

    @Test
    fun `should keep the row when the send is not confirmed and send it again with a new id`() = runTest {
        repo.setChatTimer(DIRECT, 300)
        wire.result = { WireResult.UNCONFIRMED }

        repo.flush()
        assertEquals(1, owed().size)

        wire.result = { WireResult.ACKED }
        repo.flush()

        assertEquals(2, wire.sent.size)
        assertNotEquals(wire.sent[0].id, wire.sent[1].id)
        assertEquals(wire.sent[0].body.toString(), wire.sent[1].body.toString())
        assertTrue(owed().isEmpty())
    }

    @Test
    fun `should send the latest value when it changed twice while the peer was away`() = runTest {
        repo.setChatTimer(DIRECT, 300)
        repo.setChatTimer(DIRECT, 3_600)

        repo.flush()

        val frame = wire.sent.single()
        assertEquals(3_600, frame.body.getInt("secs"))
        assertEquals(2L, frame.body.getLong("rev"))
    }

    @Test
    fun `should keep a row queued while its frame was in flight`() = runTest {
        repo.setChatTimer(DIRECT, 300)
        // The user changes it again after the frame is written and before the ACK is handled
        wire.beforeAnswer = { frame ->
            if (frame.body.getInt("secs") == 300) repo.setChatTimer(DIRECT, 3_600)
        }

        repo.flush()

        assertEquals("the ACK of the old state must not clear the new one", 1, owed().size)
        wire.beforeAnswer = {}
        repo.flush()
        assertEquals(3_600, wire.sent.last().body.getInt("secs"))
        assertTrue(owed().isEmpty())
    }

    @Test
    fun `should send a change queued while a pass runs without another trigger`() = runTest {
        repo.setChatTimer(GROUP, 3_600)
        // Alice picks "off" while the first pass is on its first member; that choice's own flush finds the pass running
        wire.beforeAnswer = { frame ->
            if (frame.body.getInt("secs") == 3_600 && frame.to == MEMBER_A) {
                repo.setChatTimer(GROUP, 0)
                repo.flush()
            }
        }

        repo.flush()

        assertTrue("the request that found the pass running is not lost", owed().isEmpty())
        assertEquals(0, wire.sent.last().body.getInt("secs"))
        assertEquals(setOf(MEMBER_A, MEMBER_B), wire.sent.filter { it.body.getInt("secs") == 0 }.map { it.to }.toSet())
    }

    @Test
    fun `should survive a kill between the commit and the flush`() = runTest {
        repo.setChatTimer(GROUP, 3_600)

        // A new process: nothing in memory, the rows are in the database
        val afterRestart = repository()
        val summary = afterRestart.flush()

        assertEquals(2, summary.sent)
        assertTrue(owed().isEmpty())
    }

    @Test
    fun `should send on and on to the others when one recipient has no session yet`() = runTest {
        repo.setChatTimer(GROUP, 3_600)
        wire.result = { if (it.to == MEMBER_A) WireResult.NO_SESSION else WireResult.ACKED }

        val summary = repo.flush()

        assertEquals(1, summary.sent)
        assertEquals(listOf(MEMBER_A), owed().map { it.recipientDid })
        // The session arrives
        wire.result = { WireResult.ACKED }
        repo.flush()
        assertTrue(owed().isEmpty())
    }

    @Test
    fun `should not spend the budget on a recipient that has no session`() = runTest {
        repo.setChatTimer(DIRECT, 3_600)
        wire.result = { WireResult.NO_SESSION }

        repeat(ControlOutboxRepositoryImpl.MAX_ATTEMPTS + 3) { repo.flush() }
        wire.result = { WireResult.ACKED }
        repo.flush()

        assertTrue(owed().isEmpty())
    }

    @Test
    fun `should stop trying a row after its attempts in one process and start over in the next`() = runTest {
        repo.setChatTimer(DIRECT, 3_600)
        wire.result = { WireResult.UNCONFIRMED }

        repeat(ControlOutboxRepositoryImpl.MAX_ATTEMPTS + 4) { repo.flush() }

        assertEquals(ControlOutboxRepositoryImpl.MAX_ATTEMPTS, wire.sent.size)
        assertEquals(1, owed().size)
        // The next process tries again
        wire.result = { WireResult.ACKED }
        repository().flush()
        assertTrue(owed().isEmpty())
    }

    @Test
    fun `should drop a row the mediator refused for good and go on with the others`() = runTest {
        repo.setChatTimer(GROUP, 3_600)
        wire.result = { if (it.to == MEMBER_A) WireResult.REFUSED else WireResult.ACKED }

        val summary = repo.flush()

        assertEquals(1, summary.sent)
        assertEquals(1, summary.dropped)
        assertTrue(owed().isEmpty())
    }

    @Test
    fun `should end the pass on a held connection and keep every row`() = runTest {
        repo.setChatTimer(GROUP, 3_600)
        wire.result = { WireResult.HELD }

        repo.flush()

        assertEquals(1, wire.sent.size)
        assertEquals(2, owed().size)
        // The connection is back: no attempt was spent
        wire.result = { WireResult.ACKED }
        repeat(2) { repo.flush() }
        assertTrue(owed().isEmpty())
    }

    @Test
    fun `should drop the row of a member who left and send to the others`() = runTest {
        repo.setChatTimer(GROUP, 3_600)
        database.groupMemberDao().markLeft(GROUP, MEMBER_A, NOW, "LEFT")

        repo.flush()

        assertEquals(listOf(MEMBER_B), wire.sent.map { it.to })
        assertTrue(owed().isEmpty())
    }

    @Test
    fun `should drop the rows of a chat that was closed`() = runTest {
        repo.setChatTimer(DIRECT, 3_600)
        database.conversationDao().updateStatus(DIRECT, ConversationStatus.CLOSED.name)

        val summary = repo.flush()

        assertEquals(0, wire.sent.size)
        assertEquals(1, summary.dropped)
        assertTrue(owed().isEmpty())
    }

    @Test
    fun `should drop a row older than 31 days`() = runTest {
        repo.setChatTimer(DIRECT, 3_600)
        now += 32 * DAY

        repo.flush()

        assertEquals(0, wire.sent.size)
        assertTrue(owed().isEmpty())
    }

    @Test
    fun `should run one pass at a time`() = runTest {
        repo.setChatTimer(DIRECT, 3_600)
        val release = CompletableDeferred<Unit>()
        wire.beforeAnswer = { release.await() }

        val first = async { repo.flush() }
        runCurrent()
        val second = repo.flush()
        release.complete(Unit)
        first.await()

        assertEquals("a pass that finds another running does nothing", 0, second.sent)
        assertEquals(1, wire.sent.size)
    }

    @Test
    fun `should owe the peer the chat's timer as it stands, without a system line`() = runTest {
        repo.setChatTimer(DIRECT, 3_600)
        repo.flush()
        repo.setChatTimer(DIRECT, 300)
        repo.flush()
        wire.sent.clear()
        val lines = database.messageDao().getMessagesForConversation(DIRECT).first().size

        repo.owePeerTimer(OUR, PEER)
        repo.flush()

        val frame = wire.sent.single()
        assertEquals(ChatTimerCodec.TYPE_CHAT_TIMER, frame.type)
        assertEquals(300, frame.body.getInt("secs"))
        assertEquals(2L, frame.body.getLong("rev"))
        assertEquals(lines, database.messageDao().getMessagesForConversation(DIRECT).first().size)
        assertEquals(2L, conversation(DIRECT).disappearRev)
    }

    @Test
    fun `should owe nothing for a chat whose timer was never set, another pair or another peer`() = runTest {
        repo.owePeerTimer(OUR, PEER)
        assertTrue(owed().isEmpty())

        repo.setChatTimer(DIRECT, 3_600)
        repo.flush()
        repo.owePeerTimer("did:key:zOther", PEER)
        repo.owePeerTimer(OUR, MEMBER_A)

        assertTrue(owed().isEmpty())
    }

    @Test
    fun `should leave a whistle thread without a frame even when a row names it`() = runTest {
        database.messageControlOutboxDao().enqueue(
            com.nyx.nyxchat.data.local.database.entity.MessageControlOutboxEntity(ControlOutboxKind.TIMER.name, WHISTLE, "", "", "did:org", NOW),
        )

        repo.flush()

        assertEquals(0, wire.sent.size)
        assertTrue(owed().isEmpty())
    }

    @Test
    fun `should drop a reaction row whose message is gone instead of sending it`() = runTest {
        database.messageControlOutboxDao().enqueue(
            com.nyx.nyxchat.data.local.database.entity.MessageControlOutboxEntity(ControlOutboxKind.REACTION.name, DIRECT, PEER, "m", PEER, NOW),
        )

        repo.flush()

        assertEquals(0, wire.sent.size)
        assertEquals(0, database.messageControlOutboxDao().getAll().size)
    }

    // delete rows

    private suspend fun deletes() = database.messageControlOutboxDao().getAll().filter { it.kind == ControlOutboxKind.DELETE.name }

    private suspend fun owe(conversation: String, recipient: String, id: String, sender: String = OUR, at: Long = NOW) {
        database.messageControlOutboxDao().enqueue(
            com.nyx.nyxchat.data.local.database.entity.MessageControlOutboxEntity(ControlOutboxKind.DELETE.name, conversation, sender, id, recipient, at),
        )
    }

    private fun idsOf(frame: FakeWire.Sent): List<String> = frame.body.getJSONArray("ids").let { ids -> (0 until ids.length()).map { ids.getString(it) } }

    @Test
    fun `should send the ids a recipient is owed in one frame and remove the rows once ACKed`() = runTest {
        owe(DIRECT, PEER, "m1", at = NOW)
        owe(DIRECT, PEER, "m2", at = NOW + 1)

        val summary = repo.flush()

        val frame = wire.sent.single()
        assertEquals("https://didcomm.org/navia/1.0/message-delete", frame.type)
        assertEquals(OUR, frame.from)
        assertEquals(PEER, frame.to)
        assertEquals(listOf("m1", "m2"), idsOf(frame))
        assertNotEquals("the frame has an id of its own", "m1", frame.id)
        assertTrue(deletes().isEmpty())
        assertEquals(1, summary.sent)
        assertEquals(0, summary.owed)
    }

    @Test
    fun `should send at most 100 ids to a frame, oldest first`() = runTest {
        for (i in 1..101) owe(DIRECT, PEER, "m%03d".format(i), at = NOW + i)

        repo.flush()

        assertEquals(2, wire.sent.size)
        assertEquals(100, idsOf(wire.sent[0]).size)
        assertEquals("m001", idsOf(wire.sent[0]).first())
        assertEquals(listOf("m101"), idsOf(wire.sent[1]))
        assertTrue(deletes().isEmpty())
    }

    @Test
    fun `should send each group member the ids it is owed under the group DID`() = runTest {
        owe(GROUP, MEMBER_A, "g1", sender = OUR_GROUP_DID)
        owe(GROUP, MEMBER_A, "g2", sender = OUR_GROUP_DID)
        owe(GROUP, MEMBER_B, "g1", sender = OUR_GROUP_DID)

        repo.flush()

        assertEquals(2, wire.sent.size)
        assertEquals(setOf(OUR_GROUP_DID), wire.sent.map { it.from }.toSet())
        assertEquals(listOf("g1", "g2"), idsOf(wire.sent.single { it.to == MEMBER_A }))
        assertEquals(listOf("g1"), idsOf(wire.sent.single { it.to == MEMBER_B }))
    }

    @Test
    fun `should keep the rows when the ACK is missing and send them again under a new frame id`() = runTest {
        owe(DIRECT, PEER, "m1")
        wire.result = { WireResult.UNCONFIRMED }

        repo.flush()
        wire.result = { WireResult.ACKED }
        repo.flush()

        assertEquals(2, wire.sent.size)
        assertEquals(listOf("m1"), idsOf(wire.sent[1]))
        assertNotEquals(wire.sent[0].id, wire.sent[1].id)
        assertTrue(deletes().isEmpty())
    }

    @Test
    fun `should keep a row queued again while its frame was in flight`() = runTest {
        owe(DIRECT, PEER, "m1", at = NOW)
        wire.beforeAnswer = { owe(DIRECT, PEER, "m1", at = NOW + 5) }

        repo.flush()
        wire.beforeAnswer = {}

        assertEquals(listOf(NOW + 5), deletes().map { it.queuedAt })
    }

    @Test
    fun `should wait for a session without spending attempts`() = runTest {
        owe(DIRECT, PEER, "m1")
        wire.result = { WireResult.NO_SESSION }

        repeat(ControlOutboxRepositoryImpl.MAX_ATTEMPTS + 3) { repo.flush() }
        wire.result = { WireResult.ACKED }
        repo.flush()

        assertTrue(deletes().isEmpty())
    }

    @Test
    fun `should give a recipient five sends per process and leave the rest to the next one`() = runTest {
        owe(DIRECT, PEER, "m1")
        wire.result = { WireResult.UNCONFIRMED }

        repeat(ControlOutboxRepositoryImpl.MAX_ATTEMPTS + 4) { repo.flush() }

        assertEquals(ControlOutboxRepositoryImpl.MAX_ATTEMPTS, wire.sent.size)
        assertEquals(1, deletes().size)
        wire.sent.clear()
        wire.result = { WireResult.ACKED }
        repository().flush()
        assertEquals(1, wire.sent.size)
        assertTrue(deletes().isEmpty())
    }

    @Test
    fun `should drop the rows the mediator refuses`() = runTest {
        owe(DIRECT, PEER, "m1")
        wire.result = { WireResult.REFUSED }

        val summary = repo.flush()

        assertTrue(deletes().isEmpty())
        assertEquals(1, summary.dropped)
        assertEquals(0, summary.owed)
    }

    @Test
    fun `should end the pass when the mediator holds sends back and keep every row`() = runTest {
        owe(DIRECT, PEER, "m1")
        owe(GROUP, MEMBER_A, "g1", sender = OUR_GROUP_DID)
        repo.setChatTimer(DIRECT, 3_600)
        wire.result = { WireResult.HELD }

        repo.flush()

        assertEquals(1, wire.sent.size)
        assertEquals(2, deletes().size)
        assertEquals(1, owed().size)
    }

    @Test
    fun `should send a delete before a lifetime change`() = runTest {
        repo.setChatTimer(DIRECT, 3_600)
        owe(DIRECT, PEER, "m1")

        repo.flush()

        assertEquals(listOf("https://didcomm.org/navia/1.0/message-delete", "https://didcomm.org/navia/1.0/chat-timer"), wire.sent.map { it.type })
    }

    @Test
    fun `should drop a delete older than 31 days`() = runTest {
        owe(DIRECT, PEER, "m1", at = NOW - 32 * DAY)

        repo.flush()

        assertEquals(0, wire.sent.size)
        assertTrue(deletes().isEmpty())
    }

    @Test
    fun `should drop a delete for a member who is gone, a chat that closed, a whistle and a note`() = runTest {
        owe(GROUP, "did:key:zLeft", "g1", sender = OUR_GROUP_DID)
        owe(WHISTLE, "did:org", "w1")
        owe(NOTE, "note-to-self-me", "n1")
        database.conversationDao().insertConversation(entity("closed", ConversationType.DIRECT, status = ConversationStatus.CLOSED, participants = listOf(participant(PEER, false), participant(OUR, true))))
        owe("closed", PEER, "c1")

        repo.flush()

        assertEquals(0, wire.sent.size)
        assertTrue(deletes().isEmpty())
    }

    @Test
    fun `should drop a row that names a message sent under a DID we no longer use`() = runTest {
        owe(GROUP, MEMBER_A, "old", sender = "did:key:zOldGroupDid")
        owe(GROUP, MEMBER_A, "new", sender = OUR_GROUP_DID)

        repo.flush()

        assertEquals(listOf("new"), idsOf(wire.sent.single()))
        assertTrue(deletes().isEmpty())
    }

    // contact-confirm

    private val proof = ByteArray(com.nyx.nyxchat.domain.control.ContactFingerprint.PROOF_BYTES) { (it + 1).toByte() }

    private suspend fun queueConfirm(conversationId: String = DIRECT, recipient: String = PEER, payload: String? = Base64Url.encode(proof)) {
        database.messageControlOutboxDao().enqueue(
            com.nyx.nyxchat.data.local.database.entity.MessageControlOutboxEntity(
                kind = ControlOutboxKind.CONFIRM.name,
                conversationId = conversationId,
                targetSenderDid = "",
                targetWireId = "",
                recipientDid = recipient,
                queuedAt = NOW,
                payload = payload,
            ),
        )
    }

    private suspend fun owedConfirms() = database.messageControlOutboxDao().getAll().filter { it.kind == ControlOutboxKind.CONFIRM.name }

    @Test
    fun `should send a queued contact-confirm from our DID to the peer and clear the row on ACK`() = runTest {
        queueConfirm()

        val summary = repo.flush()

        assertEquals(1, summary.sent)
        val frame = wire.sent.single()
        assertEquals(OUR, frame.from)
        assertEquals(PEER, frame.to)
        assertEquals(com.nyx.nyxchat.domain.control.ContactConfirmCodec.TYPE_CONTACT_CONFIRM, frame.type)
        assertTrue("the receiver reads the proof back", proof.contentEquals(com.nyx.nyxchat.domain.control.ContactConfirmCodec.parse(frame.body)))
        assertTrue(owedConfirms().isEmpty())
    }

    @Test
    fun `should keep a contact-confirm the mediator did not confirm and send it again under a new id`() = runTest {
        queueConfirm()
        wire.result = { WireResult.UNCONFIRMED }
        repo.flush()
        assertEquals(1, owedConfirms().size)

        wire.result = { WireResult.ACKED }
        repository().flush()

        assertEquals(2, wire.sent.size)
        assertNotEquals(wire.sent[0].id, wire.sent[1].id)
        assertTrue(owedConfirms().isEmpty())
    }

    @Test
    fun `should send a contact-confirm and a timer of the same chat and recipient side by side`() = runTest {
        repo.setChatTimer(DIRECT, 3_600)
        queueConfirm()

        repo.flush()

        assertEquals(setOf(ChatTimerCodec.TYPE_CHAT_TIMER, com.nyx.nyxchat.domain.control.ContactConfirmCodec.TYPE_CONTACT_CONFIRM), wire.sent.map { it.type }.toSet())
        assertTrue(database.messageControlOutboxDao().getAll().isEmpty())
    }

    @Test
    fun `should drop a contact-confirm whose proof does not read, whose chat is not direct, or whose recipient left`() = runTest {
        queueConfirm(payload = "not-a-proof")
        queueConfirm(conversationId = GROUP, recipient = MEMBER_A)
        queueConfirm(recipient = "did:key:zSomeoneElse")

        repo.flush()

        assertEquals(0, wire.sent.size)
        assertTrue(owedConfirms().isEmpty())
    }

    @Test
    fun `should not send a contact-confirm while the chat is not active`() = runTest {
        database.conversationDao().insertConversation(entity("pending-direct", ConversationType.DIRECT, ConversationStatus.PENDING, listOf(participant(PEER, false), participant(OUR, true))))
        queueConfirm(conversationId = "pending-direct")

        repo.flush()

        assertEquals(0, wire.sent.size)
    }

    // chat-delete

    private suspend fun queueChatDelete(at: Long = NOW) = database.chatDeleteOutboxDao().enqueue(ChatDeleteOutboxEntity(OUR, PEER, at))

    @Test
    fun `should send a chat-delete first, from the stored DIDs, with no conversation row present`() = runTest {
        // The chat is gone; its timer row would be moot, and the request must not wait behind anything
        queueChatDelete()
        repo.setChatTimer(DIRECT, 3_600)

        repo.flush()

        val frame = wire.sent.first()
        assertEquals("https://didcomm.org/navia/1.0/chat-delete", frame.type)
        assertEquals(OUR, frame.from)
        assertEquals(PEER, frame.to)
        assertEquals(0, frame.body.length())
    }

    @Test
    fun `should send a chat-delete to each device of the peer, once each, and end the row when every device took it`() = runTest {
        val phone = "did:key:zPeerPhone"
        val devices = object : com.nyx.nyxchat.domain.devices.PeerDevices {
            override suspend fun fanOut(roots: List<String>): Map<String, String> = roots.associateWith { it } + (phone to PEER)

            override suspend fun linkedOf(root: String): List<String> = listOf(phone)

            override suspend fun rootOf(did: String): String = if (did == phone) PEER else did
        }
        val repo = ControlOutboxRepositoryImpl(
            database.conversationDao(), database.messageDao(), database.messageControlOutboxDao(), database.groupMemberDao(), database.accountDao(),
            database.avatarDao(), database.chatDeleteOutboxDao(), database.groupRingKeyDao(), InlineTransactionRunner, wire, devices = devices, removePacked = {},
        ) { now }
        queueChatDelete()
        wire.result = { if (it.to == phone) WireResult.NO_SESSION else WireResult.ACKED }

        repo.flush()
        assertEquals(1, database.chatDeleteOutboxDao().getAll().size)

        wire.result = { WireResult.ACKED }
        repo.flush()

        assertTrue(database.chatDeleteOutboxDao().getAll().isEmpty())
        assertEquals(listOf(PEER, phone, phone), wire.sent.map { it.to })
    }

    @Test
    fun `should end the chat-delete row for ACKED and REFUSED and keep it for every other answer`() = runTest {
        val outcomes = mapOf(
            WireResult.ACKED to true,
            WireResult.REFUSED to true,
            WireResult.NO_SESSION to false,
            WireResult.HELD to false,
            WireResult.UNCONFIRMED to false,
            WireResult.UNPAID to false,
        )
        for ((answer, ends) in outcomes) {
            queueChatDelete()
            wire.result = { answer }

            repo.flush()

            assertEquals("$answer", !ends, database.chatDeleteOutboxDao().getAll().isNotEmpty())
            database.chatDeleteOutboxDao().remove(OUR, PEER)
        }
    }

    @Test
    fun `should keep the chat-delete across NO_SESSION passes and deliver it once a session exists`() = runTest {
        queueChatDelete()
        wire.result = { WireResult.NO_SESSION }
        repeat(10) { repo.flush() }
        assertEquals(1, database.chatDeleteOutboxDao().getAll().size)

        wire.result = { WireResult.ACKED }
        repo.flush()

        assertTrue(database.chatDeleteOutboxDao().getAll().isEmpty())
    }

    @Test
    fun `should ask an unpaid recipient once in a pass and send what the others are owed, a call's start too`() = runTest {
        val call = GroupCallStart(GROUP, "3f2b8c1e-5a7d-4c9e-9b1a-0d4e6f8a2c10", ByteArray(32), GroupCallMedia.AUDIO)
        queueChatDelete()
        owe(DIRECT, PEER, "m1")
        repo.setChatTimer(DIRECT, 3_600)
        owe(GROUP, MEMBER_A, "g1", sender = OUR_GROUP_DID)
        repo.startGroupCall(call)
        wire.result = { if (it.to == MEMBER_B) WireResult.ACKED else WireResult.UNPAID }

        val passes = ControlOutboxRepositoryImpl.MAX_ATTEMPTS + 1
        repeat(passes) { repo.flush() }

        assertEquals(List(passes) { listOf(PEER, MEMBER_A) }.flatten(), wire.sent.map { it.to } - MEMBER_B)
        assertEquals(listOf(DidCommTypes.GCALL_START), wire.sent.filter { it.to == MEMBER_B }.map { it.type })
        assertEquals(1, database.chatDeleteOutboxDao().getAll().size)
        assertEquals(2, deletes().size)
        assertEquals(1, owed().size)

        // Somebody pays for them: no attempt was spent
        wire.result = { WireResult.ACKED }
        repo.flush()
        assertTrue(database.chatDeleteOutboxDao().getAll().isEmpty())
        assertTrue(database.messageControlOutboxDao().getAll().isEmpty())
    }

    @Test
    fun `should drop a chat-delete older than 31 days without sending it`() = runTest {
        queueChatDelete(at = NOW)
        now += 32 * DAY

        repo.flush()

        assertEquals(0, wire.sent.size)
        assertTrue(database.chatDeleteOutboxDao().getAll().isEmpty())
    }
}
