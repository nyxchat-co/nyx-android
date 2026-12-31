package com.nyx.nyxchat.data.repository

import androidx.room.Room
import com.nyx.nyxchat.data.attachments.transfer.InlineTransactionRunner
import com.nyx.nyxchat.data.local.database.TestAppDatabase
import com.nyx.nyxchat.data.local.database.dao.MessageDao
import com.nyx.nyxchat.data.local.database.entity.ControlOutboxKind
import com.nyx.nyxchat.data.local.database.entity.GroupMemberEntity
import com.nyx.nyxchat.data.local.database.entity.LinkPreviewThumbEntity
import com.nyx.nyxchat.data.local.database.entity.MessageEntity
import com.nyx.nyxchat.data.local.database.entity.MessageRecipientEntity
import com.nyx.nyxchat.data.local.database.mapper.ConversationMapper
import com.nyx.nyxchat.domain.chat.EditOutcome
import com.nyx.nyxchat.domain.chat.ReactionOutcome
import com.nyx.nyxchat.domain.control.ControlWire
import com.nyx.nyxchat.domain.control.MessageEditCodec
import com.nyx.nyxchat.domain.control.ReactionCodec
import com.nyx.nyxchat.domain.control.WireResult
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.model.LinkPreview
import com.nyx.nyxchat.domain.model.LinkPreviewCodec
import com.nyx.nyxchat.domain.model.MessageStatus
import com.nyx.nyxchat.domain.model.MessageText
import com.nyx.nyxchat.domain.model.MessageType
import com.nyx.nyxchat.domain.model.Participant
import com.nyx.nyxchat.domain.model.ParticipantRole
import com.nyx.nyxchat.domain.model.ReplyKind
import com.nyx.nyxchat.domain.model.ReplyTo
import com.nyx.nyxchat.domain.model.ReplyToCodec
import com.nyx.nyxchat.domain.repository.ControlOutcome
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.concurrent.Executor

/**
 * The send side of reactions and edits: what [ControlOutboxRepositoryImpl.react] and
 * [ControlOutboxRepositoryImpl.editMessage] write and queue, the frames [ControlOutboxRepositoryImpl.flush]
 * builds from the rows as they are then, and, over a second database that plays the other phone,
 * what [MessageControlRepositoryImpl] makes of those frames. A real in-memory database and a fake wire.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class ControlOutboxReactionEditTest {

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
        const val THUMBS_UP = "👍"
        const val HEART = "❤️"
        const val PRAY = "🙏"
    }

    private lateinit var database: TestAppDatabase
    private lateinit var peerDatabase: TestAppDatabase
    private var now = NOW
    private val wire = FakeWire()
    private val packedRemoved = mutableListOf<String>()
    private var removePackedFails = false

    @Before
    fun setUp() = runTest {
        database = newDatabase()
        peerDatabase = newDatabase()
        database.conversationDao().insertConversation(entity(DIRECT, ConversationType.DIRECT, participants = listOf(participant(PEER, false), participant(OUR, true))))
        database.conversationDao().insertConversation(entity(GROUP, ConversationType.GROUP))
        database.conversationDao().insertConversation(entity(WHISTLE, ConversationType.WHISTLE, participants = listOf(participant("did:org", false), participant(OUR, true))))
        database.conversationDao().insertConversation(entity(NOTE, ConversationType.NOTE_TO_SELF, participants = listOf(participant("note-to-self-me", true))))
        for ((did, self) in listOf(OUR_GROUP_DID to true, MEMBER_A to false, MEMBER_B to false)) {
            database.groupMemberDao().insertMember(GroupMemberEntity(GROUP, did, "n", isSelf = self, addedAt = 0))
        }
        // The other phone: the same chat seen from PEER, who knows our messages by the DID they travelled under
        peerDatabase.conversationDao().insertConversation(entity(DIRECT, ConversationType.DIRECT, participants = listOf(participant(OUR, false), participant(PEER, true))))
    }

    @After
    fun tearDown() {
        database.close()
        peerDatabase.close()
    }

    private fun newDatabase(): TestAppDatabase {
        val direct = Executor { it.run() }
        return Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), TestAppDatabase::class.java)
            .allowMainThreadQueries()
            .setQueryExecutor(direct)
            .setTransactionExecutor(direct)
            .build()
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

    private fun repository(messageDao: MessageDao = database.messageDao()) = ControlOutboxRepositoryImpl(
        database.conversationDao(),
        messageDao,
        database.messageControlOutboxDao(),
        database.groupMemberDao(),
        database.accountDao(),
        database.avatarDao(),
        database.chatDeleteOutboxDao(),
        database.groupRingKeyDao(),
        InlineTransactionRunner,
        wire,
        removePacked = { id ->
            packedRemoved += id
            if (removePackedFails) error("Navia is closed")
        },
    ) { now }

    private val repo by lazy { repository() }

    private fun peerRepository() = MessageControlRepositoryImpl(peerDatabase.messageDao(), peerDatabase.conversationDao(), peerDatabase.contactDao(), peerDatabase.groupMemberDao(), peerDatabase.avatarDao(), InlineTransactionRunner) { now }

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

    /** A message row of [conversation] that [sender] sent: ours has its wire id as its local id, a received one has a local id of its own. */
    private suspend fun store(
        wireId: String,
        sender: String,
        conversation: String = DIRECT,
        content: String = "original",
        type: MessageType = MessageType.TEXT,
        status: MessageStatus = MessageStatus.SENT,
        viewOnce: Boolean = false,
        ttlSecs: Int? = null,
        expiresAt: Long? = null,
        replyQuote: String? = null,
        replyTo: String? = null,
        wireSender: String = sender,
        db: TestAppDatabase = database,
        timestamp: Long = NOW - 1_000,
    ): MessageEntity {
        val ours = sender == OUR || sender == OUR_GROUP_DID
        val row = MessageEntity(
            id = if (ours) wireId else "local-$wireId",
            wireId = wireId,
            conversationId = conversation,
            senderId = sender,
            content = content,
            timestamp = timestamp,
            status = status.name,
            type = type.name,
            wireSenderId = wireSender,
            viewOnce = viewOnce,
            ttlSecs = ttlSecs,
            expiresAt = expiresAt,
            replyQuote = replyQuote,
            replyToMessageId = replyTo,
        )
        db.messageDao().insertNewMessage(row)
        return row
    }

    private suspend fun outbox(kind: ControlOutboxKind) = database.messageControlOutboxDao().getAll().filter { it.kind == kind.name }

    private suspend fun message(id: String) = database.messageDao().getMessageById(id)!!

    // react

    @Test
    fun `should store our reaction under our DID and owe the peer of a direct chat one row`() = runTest {
        store("theirs", PEER)

        val outcome = repo.react("local-theirs", THUMBS_UP)

        assertEquals(ReactionOutcome.SET, outcome)
        val reaction = database.messageDao().getReaction("local-theirs", OUR)
        assertEquals(THUMBS_UP, reaction?.emoji)
        assertEquals(NOW, reaction?.at)
        val rows = outbox(ControlOutboxKind.REACTION)
        assertEquals(listOf(PEER), rows.map { it.recipientDid })
        assertEquals("the target is named the way a quote names it: by the DID and id it travelled under", PEER to "theirs", rows.single().targetSenderDid to rows.single().targetWireId)
    }

    @Test
    fun `should send the reaction naming the target and carrying the emoji and the counter`() = runTest {
        store("theirs", PEER)
        repo.react("local-theirs", THUMBS_UP)

        val summary = repo.flush()

        assertEquals(1, summary.sent)
        val frame = wire.sent.single()
        assertEquals(ReactionCodec.TYPE_REACTION, frame.type)
        assertEquals(OUR, frame.from)
        assertEquals(PEER, frame.to)
        val parsed = ReactionCodec.parse(frame.body)
        assertNotNull(parsed)
        assertEquals("theirs", parsed?.targetId)
        assertEquals(PEER, parsed?.targetSender)
        assertEquals(THUMBS_UP, parsed?.emoji)
        assertEquals(NOW, parsed?.at)
        assertNotEquals("the frame is a message of its own, never the id of the message it is about", "theirs", frame.id)
        assertTrue(outbox(ControlOutboxKind.REACTION).isEmpty())
    }

    @Test
    fun `should hold one reaction per person, so a different emoji replaces and the same one removes`() = runTest {
        store("theirs", PEER)

        assertEquals(ReactionOutcome.SET, repo.react("local-theirs", THUMBS_UP))
        now += 1_000
        assertEquals(ReactionOutcome.SET, repo.react("local-theirs", HEART))
        assertEquals(HEART, database.messageDao().getReaction("local-theirs", OUR)?.emoji)
        now += 1_000
        assertEquals(ReactionOutcome.REMOVED, repo.react("local-theirs", HEART))

        val row = database.messageDao().getReaction("local-theirs", OUR)
        assertNull("a removal keeps the row, so an older add cannot come back", row?.emoji)
        assertEquals(NOW + 2_000, row?.at)
        assertEquals(1, database.messageDao().getReactions("local-theirs").size)
        // After a removal the next tap adds again
        now += 1_000
        assertEquals(ReactionOutcome.SET, repo.react("local-theirs", HEART))
    }

    @Test
    fun `should coalesce taps made while the peer was away into one frame with the latest value`() = runTest {
        store("theirs", PEER)
        repo.react("local-theirs", THUMBS_UP)
        repo.react("local-theirs", HEART)
        repo.react("local-theirs", PRAY)

        repo.flush()

        assertEquals("one row, one frame", 1, wire.sent.size)
        assertEquals(PRAY, ReactionCodec.parse(wire.sent.single().body)?.emoji)
    }

    @Test
    fun `should send a removal as a frame with no emoji`() = runTest {
        store("theirs", PEER)
        repo.react("local-theirs", THUMBS_UP)
        repo.react("local-theirs", THUMBS_UP)

        repo.flush()

        val frame = wire.sent.single()
        assertFalse(frame.body.has("emoji"))
        val parsed = ReactionCodec.parse(frame.body)
        assertNotNull(parsed)
        assertNull(parsed?.emoji)
    }

    @Test
    fun `should make the counter strictly greater than our last, even when the clock did not move`() = runTest {
        store("theirs", PEER)

        repo.react("local-theirs", THUMBS_UP)
        repo.react("local-theirs", HEART)
        repo.react("local-theirs", HEART)

        assertEquals(NOW + 2, database.messageDao().getReaction("local-theirs", OUR)?.at)
    }

    @Test
    fun `should round trip an add, a replacement and a removal through the other phone`() = runTest {
        store("mine", OUR)
        // The other phone holds our message under the DID it travelled under, and its own reaction row is what the strip shows
        store("mine", OUR, db = peerDatabase).also { peerDatabase.messageDao() }
        val peer = peerRepository()

        suspend fun deliverAll() {
            for (frame in wire.sent.toList()) {
                val body = frame.body
                val parsed = ReactionCodec.parse(body)!!
                peer.applyReaction(DIRECT, OUR, parsed, body.toString())
            }
            wire.sent.clear()
        }

        // The peer reacts on its side the same way: here we only check what OUR frames do to its copy of our message
        database.messageDao().deleteReactionsFor("mine")
        repo.react("mine", THUMBS_UP)
        repo.flush()
        deliverAll()
        assertEquals(THUMBS_UP, peerDatabase.messageDao().getReaction("mine", OUR)?.emoji)

        now += 1_000
        repo.react("mine", HEART)
        repo.flush()
        deliverAll()
        assertEquals("a replacement", HEART, peerDatabase.messageDao().getReaction("mine", OUR)?.emoji)

        now += 1_000
        repo.react("mine", HEART)
        repo.flush()
        deliverAll()
        assertNull("a removal", peerDatabase.messageDao().getReaction("mine", OUR)?.emoji)
        assertEquals(1, peerDatabase.messageDao().getReactions("mine").size)
    }

    @Test
    fun `should leave a reaction that arrives out of order as the newest one`() = runTest {
        store("mine", OUR)
        store("mine", OUR, db = peerDatabase)
        val peer = peerRepository()
        repo.react("mine", THUMBS_UP)
        repo.flush()
        val older = wire.sent.last()
        now += 1_000
        repo.react("mine", HEART)
        repo.flush()
        val newer = wire.sent.last()

        // The frames cross: the newer one first
        for (frame in listOf(newer, older)) peer.applyReaction(DIRECT, OUR, ReactionCodec.parse(frame.body)!!, frame.body.toString())

        assertEquals(HEART, peerDatabase.messageDao().getReaction("mine", OUR)?.emoji)
    }

    @Test
    fun `should fan a reaction in a group out to every other member under our group DID`() = runTest {
        store("theirs", MEMBER_A, conversation = GROUP)

        repo.react("local-theirs", THUMBS_UP)
        repo.flush()

        assertEquals(setOf(MEMBER_A, MEMBER_B), wire.sent.map { it.to }.toSet())
        wire.sent.forEach {
            assertEquals(OUR_GROUP_DID, it.from)
            assertEquals(MEMBER_A, it.body.getString("from"))
        }
        assertEquals(OUR_GROUP_DID, database.messageDao().getReactions("local-theirs").single().reactorDid)
        assertTrue(outbox(ControlOutboxKind.REACTION).isEmpty())
    }

    @Test
    fun `should owe a member who is offline while the others are served`() = runTest {
        store("theirs", MEMBER_A, conversation = GROUP)
        repo.react("local-theirs", THUMBS_UP)
        wire.result = { if (it.to == MEMBER_B) WireResult.UNCONFIRMED else WireResult.ACKED }

        repo.flush()

        assertEquals(listOf(MEMBER_B), outbox(ControlOutboxKind.REACTION).map { it.recipientDid })
    }

    @Test
    fun `should refuse a reaction in a whistle thread, a note or a chat that is closed or pending`() = runTest {
        store("w", "did:org", conversation = WHISTLE)
        store("n", "note-to-self-me", conversation = NOTE)
        store("theirs", PEER)

        assertEquals(ReactionOutcome.REFUSED, repo.react("local-w", THUMBS_UP))
        assertEquals(ReactionOutcome.REFUSED, repo.react("local-n", THUMBS_UP))
        database.conversationDao().updateStatus(DIRECT, ConversationStatus.CLOSED.name)
        assertEquals(ReactionOutcome.REFUSED, repo.react("local-theirs", THUMBS_UP))
        database.conversationDao().updateStatus(DIRECT, ConversationStatus.PENDING.name)
        assertEquals(ReactionOutcome.REFUSED, repo.react("local-theirs", THUMBS_UP))

        assertTrue(database.messageControlOutboxDao().getAll().isEmpty())
        assertTrue(database.messageDao().getReactions("local-w").isEmpty())
        assertTrue(database.messageDao().getReactions("local-theirs").isEmpty())
    }

    @Test
    fun `should refuse a reaction to a system line, a missing message or text that is not an emoji`() = runTest {
        store("line", PEER, type = MessageType.SYSTEM)
        store("theirs", PEER)

        assertEquals(ReactionOutcome.REFUSED, repo.react("local-gone", THUMBS_UP))
        assertEquals(ReactionOutcome.REFUSED, repo.react("local-line", THUMBS_UP))
        assertEquals(ReactionOutcome.REFUSED, repo.react("missing", THUMBS_UP))
        assertEquals(ReactionOutcome.REFUSED, repo.react("local-theirs", "ok"))
        assertEquals(ReactionOutcome.REFUSED, repo.react("local-theirs", ""))

        assertTrue(database.messageControlOutboxDao().getAll().isEmpty())
    }

    @Test
    fun `should drop the owed reaction when the message is deleted before the flush`() = runTest {
        store("theirs", PEER)
        repo.react("local-theirs", THUMBS_UP)
        database.messageDao().deleteMessageById("local-theirs")

        val summary = repo.flush()

        assertTrue(wire.sent.isEmpty())
        assertEquals(1, summary.dropped)
        assertTrue(outbox(ControlOutboxKind.REACTION).isEmpty())
    }

    @Test
    fun `should keep a reaction queued while the frame of the one before was in flight`() = runTest {
        store("theirs", PEER)
        repo.react("local-theirs", THUMBS_UP)
        wire.beforeAnswer = { frame ->
            if (ReactionCodec.parse(frame.body)?.emoji == THUMBS_UP) repo.react("local-theirs", HEART)
        }

        repo.flush()

        assertEquals("the ACK of the old state must not clear the new one", 1, outbox(ControlOutboxKind.REACTION).size)
        wire.beforeAnswer = {}
        repo.flush()
        assertEquals(HEART, ReactionCodec.parse(wire.sent.last().body)?.emoji)
        assertTrue(outbox(ControlOutboxKind.REACTION).isEmpty())
    }

    @Test
    fun `should survive a kill between the commit and the flush for a reaction`() = runTest {
        store("theirs", PEER)
        repo.react("local-theirs", THUMBS_UP)

        val afterRestart = repository()
        val summary = afterRestart.flush()

        assertEquals(1, summary.sent)
        assertEquals(THUMBS_UP, ReactionCodec.parse(wire.sent.single().body)?.emoji)
    }

    @Test
    fun `should give a re-queued reaction its send budget back`() = runTest {
        store("theirs", PEER)
        repo.react("local-theirs", THUMBS_UP)
        wire.result = { WireResult.UNCONFIRMED }
        repeat(ControlOutboxRepositoryImpl.MAX_ATTEMPTS + 2) { repo.flush() }
        assertEquals("the budget is spent", ControlOutboxRepositoryImpl.MAX_ATTEMPTS, wire.sent.size)

        repo.react("local-theirs", HEART)
        repo.flush()

        assertEquals(ControlOutboxRepositoryImpl.MAX_ATTEMPTS + 1, wire.sent.size)
    }

    @Test
    fun `should move our reactions with our messages when a rejoin files them under the new group DID`() = runTest {
        store("theirs", MEMBER_A, conversation = GROUP)
        repo.react("local-theirs", THUMBS_UP)

        database.messageDao().reassignReactor(GROUP, listOf(OUR_GROUP_DID), "did:key:zNewGroupDid")

        assertNull(database.messageDao().getReaction("local-theirs", OUR_GROUP_DID))
        assertEquals(THUMBS_UP, database.messageDao().getReaction("local-theirs", "did:key:zNewGroupDid")?.emoji)
    }

    // edit

    @Test
    fun `should replace the text, mark the row edited and owe the peer one row`() = runTest {
        store("mine", OUR, content = "helo")

        val outcome = repo.editMessage("mine", "hello", null)

        assertEquals(EditOutcome.EDITED, outcome)
        val row = message("mine")
        assertEquals("hello", row.content)
        assertEquals(NOW, row.editedAt)
        assertEquals("the status, the time and the id stay", MessageStatus.SENT.name, row.status)
        assertEquals(NOW - 1_000, row.timestamp)
        assertEquals(listOf(PEER), outbox(ControlOutboxKind.EDIT).map { it.recipientDid })
        assertEquals(OUR to "mine", outbox(ControlOutboxKind.EDIT).single().let { it.targetSenderDid to it.targetWireId })
        assertEquals(listOf("mine"), packedRemoved)
    }

    @Test
    fun `should send the edit built from the row as it is, under a frame id of its own`() = runTest {
        store("mine", OUR, content = "helo")
        repo.editMessage("mine", "hello", null)

        repo.flush()

        val frame = wire.sent.single()
        assertEquals(MessageEditCodec.TYPE_MESSAGE_EDIT, frame.type)
        assertEquals(OUR, frame.from)
        assertEquals(PEER, frame.to)
        val parsed = MessageEditCodec.parse(frame.body)
        assertEquals("mine", parsed?.id)
        assertEquals("hello", parsed?.text)
        assertEquals(NOW, parsed?.at)
        assertNotEquals("mine", frame.id)
        assertTrue(outbox(ControlOutboxKind.EDIT).isEmpty())
    }

    @Test
    fun `should send only the latest of two edits made while the peer was away`() = runTest {
        store("mine", OUR, content = "one")
        repo.editMessage("mine", "two", null)
        repo.editMessage("mine", "three", null)

        repo.flush()

        assertEquals(1, wire.sent.size)
        assertEquals("three", MessageEditCodec.parse(wire.sent.single().body)?.text)
        assertEquals("the second edit's counter is strictly above the first's", NOW + 1, MessageEditCodec.parse(wire.sent.single().body)?.at)
    }

    @Test
    fun `should leave the latest edit on the other phone when the frames cross`() = runTest {
        store("mine", OUR, content = "one")
        store("mine", OUR, content = "one", db = peerDatabase)
        val peer = peerRepository()
        repo.editMessage("mine", "two", null)
        repo.flush()
        val first = wire.sent.last()
        now += 1_000
        repo.editMessage("mine", "three", null)
        repo.flush()
        val second = wire.sent.last()

        for (frame in listOf(second, first)) {
            val outcome = peer.applyEdit(DIRECT, OUR, MessageEditCodec.parse(frame.body)!!, frame.body.toString())
            if (frame === first) assertEquals("the older edit is a no-op", ControlOutcome.IGNORED, outcome)
        }

        assertEquals("three", peerDatabase.messageDao().getMessageById("mine")?.content)
        assertEquals(NOW + 1_000, peerDatabase.messageDao().getMessageById("mine")?.editedAt)
    }

    @Test
    fun `should round trip an edit with its preview, its quotes and its lifetime`() = runTest {
        val quote = ReplyToCodec.encode(ReplyTo(id = "mine", senderId = OUR, kind = ReplyKind.TEXT, text = "one"))
        store("mine", OUR, content = "one", ttlSecs = 3_600, expiresAt = NOW + 5_000)
        store("mine", OUR, content = "one", ttlSecs = 3_600, expiresAt = NOW + 5_000, db = peerDatabase)
        store("reply", PEER, content = "re", replyQuote = quote, replyTo = "mine", db = peerDatabase)
        val peer = peerRepository()
        val preview = LinkPreview("https://example.org/a", "Example", "About", thumb = null)

        repo.editMessage("mine", "two https://example.org/a", preview)
        repo.flush()
        val frame = wire.sent.single()
        peer.applyEdit(DIRECT, OUR, MessageEditCodec.parse(frame.body)!!, frame.body.toString())

        val edited = peerDatabase.messageDao().getMessageById("mine")!!
        assertEquals("two https://example.org/a", edited.content)
        assertEquals("the lifetime and its clock are not restarted", 3_600 to NOW + 5_000, edited.ttlSecs to edited.expiresAt)
        assertEquals("https://example.org/a", LinkPreviewCodec.decodeStored(edited.linkPreview)?.url)
        val quoting = peerDatabase.messageDao().getMessageById("local-reply")!!
        assertEquals("the quote of the message shows the new text", "two https://example.org/a", ReplyToCodec.decode(quoting.replyQuote)?.text)
    }

    @Test
    fun `should keep the lifetime of our own message when it is edited`() = runTest {
        store("mine", OUR, ttlSecs = 3_600, expiresAt = NOW + 5_000)

        repo.editMessage("mine", "changed", null)

        val row = message("mine")
        assertEquals(3_600, row.ttlSecs)
        assertEquals(NOW + 5_000, row.expiresAt)
    }

    @Test
    fun `should ignore an edit on the other phone once the message was deleted there`() = runTest {
        store("mine", OUR, content = "one")
        store("mine", OUR, content = "one", db = peerDatabase)
        val peer = peerRepository()
        peerDatabase.messageDao().deleteMessageById("mine")
        MessageControlOps.writeTombstone(peerDatabase.messageDao(), DIRECT, OUR, "mine", NOW)
        repo.editMessage("mine", "two", null)
        repo.flush()
        val frame = wire.sent.single()

        val outcome = peer.applyEdit(DIRECT, OUR, MessageEditCodec.parse(frame.body)!!, frame.body.toString())

        assertEquals(ControlOutcome.IGNORED, outcome)
        assertNull(peerDatabase.messageDao().getMessageById("mine"))
    }

    @Test
    fun `should drop an edit for a message the other phone holds a tombstone for, and park none`() = runTest {
        store("mine", OUR, content = "one")
        val peer = peerRepository()
        peerDatabase.messageDao().insertTombstone(
            com.nyx.nyxchat.data.local.database.entity.MessageTombstoneEntity(OUR, "mine", DIRECT, NOW, purgeAt = null),
        )
        repo.editMessage("mine", "two", null)
        repo.flush()
        val frame = wire.sent.single()

        val outcome = peer.applyEdit(DIRECT, OUR, MessageEditCodec.parse(frame.body)!!, frame.body.toString())

        assertEquals(ControlOutcome.IGNORED, outcome)
        assertTrue(peerDatabase.messageDao().getPendingOpsFor(OUR, "mine").isEmpty())
    }

    @Test
    fun `should refuse an edit of a message that is not ours`() = runTest {
        store("theirs", PEER)

        assertEquals(EditOutcome.REFUSED, repo.editMessage("local-theirs", "mine now", null))

        assertEquals("original", message("local-theirs").content)
        assertTrue(database.messageControlOutboxDao().getAll().isEmpty())
    }

    @Test
    fun `should refuse an edit of an attachment, a view-once message or a system line`() = runTest {
        store("img", OUR, type = MessageType.IMAGE, content = "caption")
        store("once", OUR, viewOnce = true, content = "")
        store("line", OUR, type = MessageType.SYSTEM)

        for (id in listOf("img", "once", "line", "missing")) {
            assertEquals(id, EditOutcome.REFUSED, repo.editMessage(id, "new text", null))
        }

        assertEquals("caption", message("img").content)
        assertTrue(database.messageControlOutboxDao().getAll().isEmpty())
        assertTrue(packedRemoved.isEmpty())
    }

    @Test
    fun `should refuse an edit in a whistle thread, a note or a chat that is closed`() = runTest {
        store("w", OUR, conversation = WHISTLE)
        store("n", OUR, conversation = NOTE)
        store("mine", OUR)

        assertEquals(EditOutcome.REFUSED, repo.editMessage("w", "new", null))
        assertEquals(EditOutcome.REFUSED, repo.editMessage("n", "new", null))
        database.conversationDao().updateStatus(DIRECT, ConversationStatus.CLOSED.name)
        assertEquals(EditOutcome.REFUSED, repo.editMessage("mine", "new", null))

        assertTrue(database.messageControlOutboxDao().getAll().isEmpty())
    }

    @Test
    fun `should refuse an edit of a message sent under a DID we no longer have in the chat`() = runTest {
        // After a rejoin our older message sits under the group DID we left from; the peers would refuse an edit from the new one
        store("old", "did:key:zOurGroup", conversation = GROUP, wireSender = "did:key:zOurOldGroupDid")

        assertEquals(EditOutcome.REFUSED, repo.editMessage("old", "new", null))
        assertEquals("original", message("old").content)
    }

    @Test
    fun `should leave an unchanged text alone and refuse text with nothing in it or over the budget`() = runTest {
        store("mine", OUR, content = "same")

        assertEquals(EditOutcome.UNCHANGED, repo.editMessage("mine", "same", null))
        assertEquals(EditOutcome.INVALID, repo.editMessage("mine", "   ", null))
        assertEquals(EditOutcome.INVALID, repo.editMessage("mine", "\u0000\u0000", null))
        assertEquals(EditOutcome.INVALID, repo.editMessage("mine", "x".repeat(MessageText.MAX_CHAT_TEXT_BYTES + 1), null))

        assertNull(message("mine").editedAt)
        assertTrue(database.messageControlOutboxDao().getAll().isEmpty())
    }

    @Test
    fun `should drop a preview whose link is no longer in the text and keep the thumbnail of one that is`() = runTest {
        store("mine", OUR, content = "see https://example.org/a")
        database.messageDao().insertThumb(LinkPreviewThumbEntity("mine", byteArrayOf(1, 2, 3)))
        val held = LinkPreview("https://example.org/a", "Example", null, thumb = null, hasThumb = true)

        repo.editMessage("mine", "no link here", held)

        assertNull("the preview left with its link", message("mine").linkPreview)
        assertNull(database.messageDao().thumbOf("mine"))

        repo.editMessage("mine", "see https://example.org/a again", held)

        assertEquals("https://example.org/a", LinkPreviewCodec.decodeStored(message("mine").linkPreview)?.url)
    }

    @Test
    fun `should send the preview of the row, thumbnail included, with the edit`() = runTest {
        val jpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 1, 2)
        store("mine", OUR, content = "see https://example.org/a")
        val held = LinkPreview("https://example.org/a", "Example", "About", thumb = jpeg)
        repo.editMessage("mine", "look https://example.org/a", held)

        repo.flush()

        val parsed = MessageEditCodec.parse(wire.sent.single().body)
        assertEquals("https://example.org/a", parsed?.linkPreview?.url)
        assertTrue(parsed?.linkPreview?.thumb?.contentEquals(jpeg) == true)
    }

    @Test
    fun `should owe an edit in a group to the members the message was sent to, and to all while it is still sending`() = runTest {
        store("sent", OUR_GROUP_DID, conversation = GROUP, status = MessageStatus.SENT)
        database.messageDao().insertRecipients(listOf(MessageRecipientEntity("sent", MEMBER_A, MessageStatus.SENT.name, 0)))
        store("pending", OUR_GROUP_DID, conversation = GROUP, status = MessageStatus.SENDING)

        repo.editMessage("sent", "edited", null)
        repo.editMessage("pending", "edited too", null)

        val owed = outbox(ControlOutboxKind.EDIT).groupBy { it.targetWireId }.mapValues { (_, rows) -> rows.map { it.recipientDid }.toSet() }
        assertEquals(setOf(MEMBER_A), owed["sent"])
        assertEquals(setOf(MEMBER_A, MEMBER_B), owed["pending"])
        repo.flush()
        wire.sent.forEach { assertEquals(OUR_GROUP_DID, it.from) }
    }

    @Test
    fun `should leave a failed message failed and keep the new text for its retry`() = runTest {
        store("mine", OUR, content = "one", status = MessageStatus.FAILED)

        repo.editMessage("mine", "two", null)

        val row = message("mine")
        assertEquals(MessageStatus.FAILED.name, row.status)
        assertEquals("the retry reads the row and so carries the new text", "two", row.content)
    }

    @Test
    fun `should keep a receipt that lands between the read of the edit and its write`() = runTest {
        store("mine", OUR, content = "one", status = MessageStatus.SENT)
        var landed = false
        val dao = database.messageDao()
        // The peer's receipt moves the row right after the edit has read it
        val racing = object : MessageDao by dao {
            override suspend fun getMessageById(messageId: String): MessageEntity? {
                val row = dao.getMessageById(messageId)
                if (!landed) {
                    landed = true
                    assertEquals(1, dao.transitionStatus(messageId, listOf(MessageStatus.SENT.name), MessageStatus.DELIVERED.name))
                }
                return row
            }
        }

        val outcome = repository(racing).editMessage("mine", "two", null)

        assertEquals(EditOutcome.EDITED, outcome)
        assertTrue(landed)
        assertEquals("two", message("mine").content)
        assertEquals("the edit writes the text alone, so the receipt's move stays", MessageStatus.DELIVERED.name, message("mine").status)
    }

    @Test
    fun `should not fail an edit when the packed copy cannot be removed`() = runTest {
        store("mine", OUR, content = "one")
        removePackedFails = true

        assertEquals(EditOutcome.EDITED, repo.editMessage("mine", "two", null))

        assertEquals("two", message("mine").content)
        assertEquals(1, outbox(ControlOutboxKind.EDIT).size)
    }

    @Test
    fun `should drop an owed edit when the message is deleted before the flush`() = runTest {
        store("mine", OUR, content = "one")
        repo.editMessage("mine", "two", null)
        database.messageDao().deleteMessageById("mine")

        val summary = repo.flush()

        assertTrue(wire.sent.isEmpty())
        assertEquals(1, summary.dropped)
        assertTrue(outbox(ControlOutboxKind.EDIT).isEmpty())
    }

    @Test
    fun `should survive a kill between the commit and the flush for an edit`() = runTest {
        store("mine", OUR, content = "one")
        repo.editMessage("mine", "two", null)

        val summary = repository().flush()

        assertEquals(1, summary.sent)
        assertEquals("two", MessageEditCodec.parse(wire.sent.single().body)?.text)
    }

    @Test
    fun `should send an edit before a reaction and both before a lifetime change`() = runTest {
        store("mine", OUR, content = "one")
        repo.setChatTimer(DIRECT, 3_600)
        repo.react("mine", THUMBS_UP)
        repo.editMessage("mine", "two", null)

        repo.flush()

        assertEquals(
            listOf(MessageEditCodec.TYPE_MESSAGE_EDIT, ReactionCodec.TYPE_REACTION, com.nyx.nyxchat.domain.control.ChatTimerCodec.TYPE_CHAT_TIMER),
            wire.sent.map { it.type },
        )
    }

    @Test
    fun `should count reactions and edits as owed until the mediator ACKed them`() = runTest {
        store("mine", OUR, content = "one")
        repo.react("mine", THUMBS_UP)
        repo.editMessage("mine", "two", null)
        wire.result = { WireResult.UNCONFIRMED }

        assertEquals(2, repo.flush().owed)

        wire.result = { WireResult.ACKED }
        val summary = repo.flush()
        assertEquals(2, summary.sent)
        assertEquals(0, summary.owed)
    }
}
