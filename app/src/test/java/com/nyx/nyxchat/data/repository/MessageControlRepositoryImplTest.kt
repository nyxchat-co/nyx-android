package com.nyx.nyxchat.data.repository

import androidx.room.Room
import com.nyx.nyxchat.data.attachments.transfer.InlineTransactionRunner
import com.nyx.nyxchat.data.local.database.TestAppDatabase
import com.nyx.nyxchat.data.local.database.entity.ConversationEntity
import com.nyx.nyxchat.data.local.database.entity.GroupMemberEntity
import com.nyx.nyxchat.data.local.database.entity.MessageControlOutboxEntity
import com.nyx.nyxchat.data.local.database.entity.MessageEntity
import com.nyx.nyxchat.data.local.database.entity.MessageTombstoneEntity
import com.nyx.nyxchat.domain.control.ChatTimer
import com.nyx.nyxchat.domain.control.MessageEditFrame
import com.nyx.nyxchat.domain.control.ProfileCodec
import com.nyx.nyxchat.domain.control.ProfileName
import com.nyx.nyxchat.domain.control.ReactionFrame
import com.nyx.nyxchat.domain.control.SystemLine
import com.nyx.nyxchat.domain.control.SystemLineCodec
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.model.MessageStatus
import com.nyx.nyxchat.domain.model.MessageType
import com.nyx.nyxchat.domain.model.ReplyKind
import com.nyx.nyxchat.domain.model.ReplyTo
import com.nyx.nyxchat.domain.model.ReplyToCodec
import com.nyx.nyxchat.domain.repository.ControlOutcome
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
 * The receive side of the control frames over a real in-memory database
 * ([MessageControlRepositoryImpl], [MessageControlOps]): every handler path, its replay, the
 * ordering counter, parked ops and their expiry, the tombstone and deleted-target gates.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class MessageControlRepositoryImplTest {

    private companion object {
        const val DIRECT = "direct-1"
        const val OTHER = "direct-2"
        const val PEER = "did:key:zPeer"
        const val OTHER_PEER = "did:key:zOtherPeer"
        const val OUR = "did:key:zOur"
        const val MSG = "msg-1"
        const val NOW = 1_800_000_000_000L
        const val DAY = 86_400_000L
    }

    private lateinit var database: TestAppDatabase
    private var now = NOW

    @Before
    fun setUp() = runTest {
        val direct = Executor { it.run() }
        database = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), TestAppDatabase::class.java)
            .allowMainThreadQueries()
            .setQueryExecutor(direct)
            .setTransactionExecutor(direct)
            .build()
        database.conversationDao().insertConversation(conversation(DIRECT))
        database.conversationDao().insertConversation(conversation(OTHER))
    }

    @After
    fun tearDown() {
        database.close()
    }

    private fun conversation(id: String, type: ConversationType = ConversationType.DIRECT) = ConversationEntity(
        id = id,
        displayName = null,
        participants = "[]",
        timestamp = 0,
        type = type.name,
        status = ConversationStatus.ACTIVE.name,
    )

    private fun repository() = MessageControlRepositoryImpl(database.messageDao(), database.conversationDao(), database.contactDao(), database.groupMemberDao(), database.avatarDao(), InlineTransactionRunner) { now }

    private suspend fun store(
        wireId: String = MSG,
        sender: String = PEER,
        conversation: String = DIRECT,
        content: String = "original",
        type: MessageType = MessageType.TEXT,
        viewOnce: Boolean = false,
        replyQuote: String? = null,
        replyTo: String? = null,
        timestamp: Long = NOW,
    ): MessageEntity {
        val row = MessageEntity(
            id = "local-$wireId",
            wireId = wireId,
            conversationId = conversation,
            senderId = sender,
            content = content,
            timestamp = timestamp,
            status = MessageStatus.DELIVERED.name,
            type = type.name,
            viewOnce = viewOnce,
            replyQuote = replyQuote,
            replyToMessageId = replyTo,
        )
        database.messageDao().insertNewMessage(row)
        return row
    }

    private fun reaction(emoji: String?, at: Long, id: String = MSG, from: String = PEER) = ReactionFrame(id, from, emoji, at)

    private fun payloadOf(frame: ReactionFrame) = org.json.JSONObject().put("id", frame.targetId).put("from", frame.targetSender).apply {
        frame.emoji?.let { put("emoji", it) }
    }.put("at", frame.at).toString()

    private suspend fun react(frame: ReactionFrame, conversation: String = DIRECT, reactor: String = PEER) = repository().applyReaction(conversation, reactor, frame, payloadOf(frame))

    private fun editPayload(id: String, at: Long, text: String) = org.json.JSONObject().put("id", id).put("at", at).put("text", text).toString()

    private suspend fun edit(text: String, at: Long, id: String = MSG, author: String = PEER, conversation: String = DIRECT) = repository().applyEdit(conversation, author, MessageEditFrame(id, at, text, null), editPayload(id, at, text))

    private suspend fun reactions() = database.messageDao().getReactions("local-$MSG")

    private suspend fun systemLines() = database.messageDao().getMessagesForConversation(DIRECT).first().filter { it.type == MessageType.SYSTEM.name }

    // reactions

    @Test
    fun `should set a reaction and replace it with a newer one`() = runTest {
        store()

        assertEquals(ControlOutcome.APPLIED, react(reaction("👍", 5)))
        assertEquals(ControlOutcome.APPLIED, react(reaction("❤️", 6)))

        assertEquals(listOf("❤️"), reactions().map { it.emoji })
    }

    @Test
    fun `should leave an older or equal reaction alone`() = runTest {
        store()
        react(reaction("👍", 5))

        assertEquals(ControlOutcome.IGNORED, react(reaction("❤️", 5)))
        assertEquals(ControlOutcome.IGNORED, react(reaction("❤️", 4)))

        assertEquals(listOf("👍"), reactions().map { it.emoji })
    }

    @Test
    fun `should keep a removal so an older add cannot bring the reaction back`() = runTest {
        store()
        react(reaction("👍", 5))
        react(reaction(null, 6))

        assertEquals(ControlOutcome.IGNORED, react(reaction("👍", 5)))

        assertEquals(listOf<String?>(null), reactions().map { it.emoji })
    }

    @Test
    fun `should apply a reaction twice as once`() = runTest {
        store()
        val frame = reaction("👍", 5)

        react(frame)
        val second = react(frame)

        assertEquals(ControlOutcome.IGNORED, second)
        assertEquals(1, reactions().size)
    }

    @Test
    fun `should keep one reaction per reactor`() = runTest {
        store()

        react(reaction("👍", 5), reactor = PEER)
        react(reaction("❤️", 5), reactor = OTHER_PEER)

        assertEquals(setOf(PEER, OTHER_PEER), reactions().map { it.reactorDid }.toSet())
    }

    @Test
    fun `should ignore a reaction whose target is in another conversation`() = runTest {
        store(conversation = OTHER)

        assertEquals(ControlOutcome.IGNORED, react(reaction("👍", 5), conversation = DIRECT))

        assertTrue(reactions().isEmpty())
        assertEquals(0, database.messageDao().countPendingOps(DIRECT, PEER))
    }

    @Test
    fun `should ignore a reaction to a system line`() = runTest {
        store(type = MessageType.SYSTEM)

        assertEquals(ControlOutcome.IGNORED, react(reaction("👍", 5)))

        assertTrue(reactions().isEmpty())
    }

    @Test
    fun `should ignore a reaction to a deleted message`() = runTest {
        store()
        database.messageDao().deleteMessageById("local-$MSG")
        MessageControlOps.writeTombstone(database.messageDao(), DIRECT, PEER, MSG, NOW)

        assertEquals(ControlOutcome.IGNORED, react(reaction("👍", 5)))

        assertTrue(reactions().isEmpty())
    }

    // edits

    @Test
    fun `should edit the text and mark the row edited without touching anything else`() = runTest {
        store()

        val outcome = edit("changed", at = 9)

        val row = checkNotNull(database.messageDao().findBySenderAndWireId(PEER, MSG))
        assertEquals(ControlOutcome.APPLIED, outcome)
        assertEquals("changed", row.content)
        assertEquals(9L, row.editedAt)
        assertEquals(MessageStatus.DELIVERED.name, row.status)
        assertEquals(NOW, row.timestamp)
        assertEquals(0, database.conversationDao().getConversationById(DIRECT)?.unreadCount)
    }

    @Test
    fun `should ignore an older or equal edit and a replayed one`() = runTest {
        store()
        edit("second", at = 9)

        assertEquals(ControlOutcome.IGNORED, edit("first", at = 8))
        assertEquals(ControlOutcome.IGNORED, edit("second", at = 9))

        assertEquals("second", database.messageDao().findBySenderAndWireId(PEER, MSG)?.content)
    }

    @Test
    fun `should refuse an edit of a view-once message and of a deleted one`() = runTest {
        store(wireId = "once", viewOnce = true)
        store(wireId = "gone")
        database.messageDao().deleteMessageById("local-gone")
        MessageControlOps.writeTombstone(database.messageDao(), DIRECT, PEER, "gone", NOW)

        assertEquals(ControlOutcome.IGNORED, edit("x", at = 2, id = "once"))
        assertEquals(ControlOutcome.IGNORED, edit("x", at = 2, id = "gone"))

        assertEquals("original", database.messageDao().findBySenderAndWireId(PEER, "once")?.content)
        assertNull(database.messageDao().findBySenderAndWireId(PEER, "gone"))
    }

    @Test
    fun `should not let another member edit a message they did not send`() = runTest {
        store()

        val outcome = edit("hijack", at = 2, author = OTHER_PEER)

        assertEquals("the lookup is by the proven sender, so it finds nothing and waits", ControlOutcome.PARKED, outcome)
        assertEquals("original", database.messageDao().findBySenderAndWireId(PEER, MSG)?.content)
    }

    @Test
    fun `should refuse an edit over the caption limit`() = runTest {
        store(type = MessageType.IMAGE, content = "caption")

        assertEquals(ControlOutcome.IGNORED, edit("x".repeat(2_000), at = 2))

        assertEquals("caption", database.messageDao().findBySenderAndWireId(PEER, MSG)?.content)
    }

    @Test
    fun `should rewrite the quotes of an edited message`() = runTest {
        store()
        val quote = ReplyToCodec.encode(ReplyTo(MSG, PEER, ReplyKind.TEXT, "original"))
        store(wireId = "reply", sender = OUR, replyQuote = quote, replyTo = MSG, timestamp = NOW + 1)
        store(wireId = "unrelated", sender = OUR, replyQuote = ReplyToCodec.encode(ReplyTo("elsewhere", PEER, ReplyKind.TEXT, "keep")), replyTo = "elsewhere", timestamp = NOW + 2)

        edit("changed", at = 9)

        val reply = ReplyToCodec.decode(database.messageDao().findBySenderAndWireId(OUR, "reply")?.replyQuote)
        val unrelated = ReplyToCodec.decode(database.messageDao().findBySenderAndWireId(OUR, "unrelated")?.replyQuote)
        assertEquals("changed", reply?.text)
        assertEquals("keep", unrelated?.text)
    }

    // parked ops

    @Test
    fun `should park an op for a message that is not stored`() = runTest {
        val outcome = react(reaction("👍", 5))

        assertEquals(ControlOutcome.PARKED, outcome)
        assertEquals(1, database.messageDao().countPendingOps(DIRECT, PEER))
    }

    @Test
    fun `should keep only the newest parked op per target, kind and actor`() = runTest {
        react(reaction("👍", 5))
        react(reaction("❤️", 7))
        react(reaction("😀", 6))

        assertEquals(1, database.messageDao().countPendingOps(DIRECT, PEER))
        assertEquals(7L, database.messageDao().pendingOpAt(PEER, MSG, "REACTION", PEER))
    }

    @Test
    fun `should apply a parked reaction and a parked edit when the message arrives`() = runTest {
        react(reaction("👍", 5))
        edit("edited early", at = 3)

        val stored = MessageEntity(id = "local-$MSG", wireId = MSG, conversationId = DIRECT, senderId = PEER, content = "original", timestamp = NOW, status = MessageStatus.DELIVERED.name, type = MessageType.TEXT.name)
        database.messageDao().insertNewMessage(stored)
        MessageControlOps.applyParked(database.messageDao(), stored, now)

        assertEquals(listOf("👍"), reactions().map { it.emoji })
        assertEquals("edited early", database.messageDao().findBySenderAndWireId(PEER, MSG)?.content)
        assertTrue("nothing waits any more", database.messageDao().getPendingOpsFor(PEER, MSG).isEmpty())
    }

    @Test
    fun `should apply what is parked for messages that were filed and not received`() = runTest {
        react(reaction("👍", 5))
        store()
        assertTrue(reactions().isEmpty())

        repository().applyParked()

        assertEquals(listOf("👍"), reactions().map { it.emoji })
        assertTrue(database.messageDao().getMessagesWithPendingOps().isEmpty())
    }

    @Test
    fun `should not apply a parked op to a message in another conversation`() = runTest {
        react(reaction("👍", 5), conversation = DIRECT)

        val stored = MessageEntity(id = "local-$MSG", wireId = MSG, conversationId = OTHER, senderId = PEER, content = "original", timestamp = NOW, status = MessageStatus.DELIVERED.name, type = MessageType.TEXT.name)
        database.messageDao().insertNewMessage(stored)
        MessageControlOps.applyParked(database.messageDao(), stored, now)

        assertTrue(reactions().isEmpty())
        assertTrue("the op is removed, not kept for another try", database.messageDao().getPendingOpsFor(PEER, MSG).isEmpty())
    }

    @Test
    fun `should drop a parked op older than its retention instead of applying it`() = runTest {
        react(reaction("👍", 5))
        now += 32 * DAY

        val stored = MessageEntity(id = "local-$MSG", wireId = MSG, conversationId = DIRECT, senderId = PEER, content = "original", timestamp = now, status = MessageStatus.DELIVERED.name, type = MessageType.TEXT.name)
        database.messageDao().insertNewMessage(stored)
        MessageControlOps.applyParked(database.messageDao(), stored, now)

        assertTrue(reactions().isEmpty())
    }

    @Test
    fun `should prune parked ops past their retention`() = runTest {
        react(reaction("👍", 5), reactor = PEER)
        now += 10 * DAY
        react(reaction("👍", 5, id = "later"), reactor = PEER)
        now += 22 * DAY

        val removed = repository().pruneExpired()

        assertEquals(1, removed)
        assertEquals(1, database.messageDao().countPendingOps(DIRECT, PEER))
    }

    @Test
    fun `should hold at most 200 parked ops per actor and drop the oldest`() = runTest {
        for (i in 0 until 205) {
            now += 1
            react(reaction("👍", 5, id = "m$i"))
        }

        assertEquals(200, database.messageDao().countPendingOps(DIRECT, PEER))
        assertNull("the oldest went", database.messageDao().pendingOpAt(PEER, "m0", "REACTION", PEER))
        assertNotNull(database.messageDao().pendingOpAt(PEER, "m204", "REACTION", PEER))
    }

    @Test
    fun `should drop a parked op over the payload cap`() = runTest {
        val outcome = repository().applyEdit(DIRECT, PEER, MessageEditFrame(MSG, 2, "x", null), "x".repeat(MessageControlOps.PARKED_MAX_PAYLOAD_BYTES + 1))

        assertEquals(ControlOutcome.IGNORED, outcome)
        assertEquals(0, database.messageDao().countPendingOps(DIRECT, PEER))
    }

    // tombstones

    @Test
    fun `should drop an op for a tombstoned message instead of parking it`() = runTest {
        database.messageDao().insertTombstone(MessageTombstoneEntity(PEER, MSG, DIRECT, NOW))

        assertEquals(ControlOutcome.IGNORED, react(reaction("👍", 5)))
        assertEquals(ControlOutcome.IGNORED, edit("x", at = 2))

        assertEquals(0, database.messageDao().countPendingOps(DIRECT, PEER))
    }

    @Test
    fun `should stop gating once a tombstone is past its purge time`() = runTest {
        database.messageDao().insertTombstone(MessageTombstoneEntity(PEER, MSG, DIRECT, NOW, purgeAt = NOW + DAY))

        assertTrue(database.messageDao().isTombstoned(PEER, MSG, NOW))
        assertFalse(database.messageDao().isTombstoned(PEER, MSG, NOW + DAY))
        assertEquals(ControlOutcome.IGNORED, repository().also { now = NOW }.let { react(reaction("👍", 5)) })
        now = NOW + 2 * DAY
        assertEquals(ControlOutcome.PARKED, react(reaction("👍", 5)))
    }

    @Test
    fun `should prune tombstones past their purge time and keep the others`() = runTest {
        database.messageDao().insertTombstone(MessageTombstoneEntity(PEER, "old", DIRECT, NOW, purgeAt = NOW + DAY))
        database.messageDao().insertTombstone(MessageTombstoneEntity(PEER, "forever", DIRECT, NOW))
        now = NOW + 2 * DAY

        assertEquals(1, repository().pruneExpired())

        assertTrue(database.messageDao().isTombstoned(PEER, "forever", now))
        assertFalse(database.messageDao().isTombstoned(PEER, "old", now))
    }

    // the chat timer

    @Test
    fun `should adopt a timer and write one system line`() = runTest {
        val changed = repository().applyChatTimer(DIRECT, PEER, ChatTimer(86_400, 1))

        val conversation = checkNotNull(database.conversationDao().getConversationById(DIRECT))
        assertTrue(changed)
        assertEquals(86_400, conversation.disappearSecs)
        assertEquals(1L, conversation.disappearRev)
        val line = SystemLineCodec.decode(systemLines().single().content)
        assertEquals(SystemLine.TimerChanged(86_400, PEER), line)
        assertEquals("a system line is read", MessageStatus.READ.name, systemLines().single().status)
        assertEquals(0, conversation.unreadCount)
    }

    @Test
    fun `should apply a timer twice as once`() = runTest {
        val timer = ChatTimer(3_600, 2)

        repository().applyChatTimer(DIRECT, PEER, timer)
        val second = repository().applyChatTimer(DIRECT, PEER, timer)

        assertFalse(second)
        assertEquals(1, systemLines().size)
    }

    @Test
    fun `should ignore an older revision and a timer too far ahead`() = runTest {
        repository().applyChatTimer(DIRECT, PEER, ChatTimer(3_600, 5))

        assertFalse(repository().applyChatTimer(DIRECT, PEER, ChatTimer(60, 4)))
        assertFalse(repository().applyChatTimer(DIRECT, PEER, ChatTimer(60, 5 + 1_025)))

        assertEquals(3_600, database.conversationDao().getConversationById(DIRECT)?.disappearSecs)
    }

    @Test
    fun `should break a tie to the shorter timer`() = runTest {
        repository().applyChatTimer(DIRECT, PEER, ChatTimer(86_400, 3))

        assertTrue(repository().applyChatTimer(DIRECT, OTHER_PEER, ChatTimer(3_600, 3)))
        assertFalse(repository().applyChatTimer(DIRECT, OTHER_PEER, ChatTimer(86_400, 3)))

        assertEquals(3_600, database.conversationDao().getConversationById(DIRECT)?.disappearSecs)
    }

    @Test
    fun `should write no line when only the revision moves`() = runTest {
        repository().applyChatTimer(DIRECT, PEER, ChatTimer(3_600, 1))

        repository().applyChatTimer(DIRECT, PEER, ChatTimer(3_600, 2))

        assertEquals(1, systemLines().size)
        assertEquals(2L, database.conversationDao().getConversationById(DIRECT)?.disappearRev)
    }

    @Test
    fun `should keep a whistle's timer out of reach of the wire`() = runTest {
        database.conversationDao().insertConversation(conversation("whistle-1", ConversationType.WHISTLE))

        assertFalse(repository().applyChatTimer("whistle-1", PEER, ChatTimer(3_600, 1)))

        assertEquals(0, database.conversationDao().getConversationById("whistle-1")?.disappearSecs)
    }

    // the control outbox

    @Test
    fun `should not remove an outbox row that was queued again since it was read`() = runTest {
        val dao = database.messageControlOutboxDao()
        val first = MessageControlOutboxEntity("EDIT", DIRECT, OUR, MSG, PEER, queuedAt = 10, payload = "a")
        dao.enqueue(first)

        dao.enqueue(first.copy(queuedAt = 20, payload = "b"))
        val staleRemoved = dao.removeIfUnchanged("EDIT", DIRECT, OUR, MSG, PEER, queuedAt = 10)

        assertEquals(0, staleRemoved)
        assertEquals("b", dao.getAll().single().payload)
        assertEquals(1, dao.removeIfUnchanged("EDIT", DIRECT, OUR, MSG, PEER, queuedAt = 20))
        assertTrue(dao.getAll().isEmpty())
    }

    @Test
    fun `a member's name under a revision past our clock is dropped, and one stored up there gives way`() = runTest {
        database.groupMemberDao().insertMember(GroupMemberEntity("group-1", PEER, "Old", isSelf = false, addedAt = 0, adminDid = null))
        assertFalse(repository().applyMemberName("group-1", PEER, ProfileName(ProfileCodec.MAX_REV, "Eve")))

        database.groupMemberDao().setMemberName("group-1", PEER, "Eve", ProfileCodec.MAX_REV)
        assertTrue(repository().applyMemberName("group-1", PEER, ProfileName(NOW, "Ana")))
    }
}
