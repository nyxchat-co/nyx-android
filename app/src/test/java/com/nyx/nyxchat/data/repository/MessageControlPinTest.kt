package com.nyx.nyxchat.data.repository

import androidx.room.Room
import com.nyx.nyxchat.data.attachments.transfer.InlineTransactionRunner
import com.nyx.nyxchat.data.local.database.TestAppDatabase
import com.nyx.nyxchat.data.local.database.entity.ControlOutboxKind
import com.nyx.nyxchat.data.local.database.entity.ConversationEntity
import com.nyx.nyxchat.data.local.database.entity.GroupMemberEntity
import com.nyx.nyxchat.data.local.database.entity.MessageEntity
import com.nyx.nyxchat.domain.chat.PinDuration
import com.nyx.nyxchat.domain.chat.PinRules
import com.nyx.nyxchat.domain.control.ControlWire
import com.nyx.nyxchat.domain.control.PinCodec
import com.nyx.nyxchat.domain.control.PinFrame
import com.nyx.nyxchat.domain.control.SystemLine
import com.nyx.nyxchat.domain.control.SystemLineCodec
import com.nyx.nyxchat.domain.control.WireResult
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.model.MessageStatus
import com.nyx.nyxchat.domain.model.MessageType
import com.nyx.nyxchat.domain.repository.ControlOutcome
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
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
class MessageControlPinTest {

    private companion object {
        const val CHAT = "direct-1"
        const val GROUP = "group-1"
        const val BLOCKED = "group-2"
        const val OUR_GROUP_DID = "did:key:zOurGroup"
        const val MEMBER_A = "did:key:zMemberA"
        const val MEMBER_B = "did:key:zMemberB"
        const val PEER = "did:key:zPeer"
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
        listOf(CHAT to ConversationType.DIRECT, GROUP to ConversationType.GROUP, BLOCKED to ConversationType.GROUP).forEach { (id, type) ->
            database.conversationDao().insertConversation(
                ConversationEntity(id = id, displayName = null, participants = "[]", timestamp = 0, type = type.name, status = ConversationStatus.ACTIVE.name, blocked = id == BLOCKED),
            )
        }
        for (chat in listOf(GROUP, BLOCKED)) {
            for ((did, self) in listOf(OUR_GROUP_DID to true, MEMBER_A to false, MEMBER_B to false)) {
                database.groupMemberDao().insertMember(GroupMemberEntity(chat, did, "n", isSelf = self, addedAt = 0))
            }
        }
    }

    @After
    fun tearDown() {
        database.close()
    }

    private suspend fun store(wireId: String, type: MessageType = MessageType.TEXT, viewOnce: Boolean = false, chat: String = CHAT, sender: String = PEER) = database.messageDao().insertNewMessage(
        MessageEntity(
            id = "local-$wireId",
            wireId = wireId,
            conversationId = chat,
            senderId = sender,
            content = "text",
            timestamp = NOW,
            status = MessageStatus.DELIVERED.name,
            type = type.name,
            viewOnce = viewOnce,
        ),
    )

    private suspend fun pin(wireId: String, at: Long, until: Long = 0, pin: Boolean = true, actor: String = PEER): ControlOutcome {
        val frame = PinFrame(wireId, PEER, pin, until, at)
        val payload = org.json.JSONObject().put("id", wireId).put("from", PEER).put("pin", pin).apply { if (pin) put("until", until) }.put("at", at).toString()
        return MessageControlRepositoryImpl(database.messageDao(), database.conversationDao(), database.contactDao(), database.groupMemberDao(), database.avatarDao(), InlineTransactionRunner) { now }.applyPin(CHAT, actor, frame, payload)
    }

    private suspend fun pinned() = database.messageDao().getActivePins(CHAT, now).map { it.wireId }

    @Test
    fun `should drop a pin counter more than a day ahead and keep the chat pinnable`() = runTest {
        listOf("a", "b", "c", "d").forEach { store(it) }
        for (at in listOf(Long.MAX_VALUE, Long.MAX_VALUE - 1, now + PinRules.MAX_AT_AHEAD_MS + 1)) {
            assertEquals("at=$at", ControlOutcome.IGNORED, pin("a", at = at))
        }
        assertEquals("a dropped pin leaves the row alone", emptyList<String>(), pinned())

        assertEquals("a day ahead is accepted", ControlOutcome.APPLIED, pin("a", at = now + PinRules.MAX_AT_AHEAD_MS))
        now += 1
        assertEquals("a local counter of that + 1 overtakes it", ControlOutcome.APPLIED, pin("a", at = NOW + PinRules.MAX_AT_AHEAD_MS + 1, pin = false))
        assertEquals(emptyList<String>(), pinned())

        pin("b", at = Long.MAX_VALUE)
        for ((id, at) in listOf("b" to 10L, "c" to 11L, "d" to 12L)) assertEquals(ControlOutcome.APPLIED, pin(id, at = at))
        assertEquals("hostile pins do not evict the later ones", setOf("b", "c", "d"), pinned().toSet())
    }

    @Test
    fun `should not park a pin a day ahead, and apply the legitimate parked pin when the message arrives`() = runTest {
        assertEquals(ControlOutcome.IGNORED, pin("p", at = Long.MAX_VALUE))
        assertEquals(ControlOutcome.PARKED, pin("p", at = 8))
        // A hostile row that got in anyway must not win the pick over the legitimate one
        database.messageDao().upsertPendingOp(
            com.nyx.nyxchat.data.local.database.entity.MessagePendingOpEntity(
                targetSenderDid = PEER,
                targetWireId = "p",
                kind = "PIN",
                actorDid = MEMBER_A,
                conversationId = CHAT,
                payload = JSONObject().put("id", "p").put("from", PEER).put("pin", true).put("until", 0).put("at", Long.MAX_VALUE).toString(),
                at = Long.MAX_VALUE,
                receivedAt = now,
            ),
        )
        store("p")
        MessageControlOps.applyParked(database.messageDao(), database.messageDao().findBySenderAndWireId(PEER, "p")!!, now)
        assertEquals(listOf("p"), pinned())
    }

    @Test
    fun `should order pins by the counter, park one that waits and refuse what is not pinnable`() = runTest {
        store("a")
        assertEquals(ControlOutcome.APPLIED, pin("a", at = 5))
        assertEquals("an equal counter changes nothing", ControlOutcome.IGNORED, pin("a", at = 5, pin = false))
        assertEquals("an older counter changes nothing", ControlOutcome.IGNORED, pin("a", at = 4, pin = false))
        assertEquals(listOf("a"), pinned())

        assertEquals(ControlOutcome.APPLIED, pin("a", at = 6, pin = false))
        assertEquals("an unpin keeps its counter, so an older pin cannot return", ControlOutcome.IGNORED, pin("a", at = 5))
        assertEquals(emptyList<String>(), pinned())

        assertEquals("a pin whose end has passed leaves it unpinned", ControlOutcome.APPLIED, pin("a", at = 7, until = NOW - 1))
        assertEquals(emptyList<String>(), pinned())

        store("once", viewOnce = true)
        store("line", type = MessageType.SYSTEM)
        assertEquals(ControlOutcome.IGNORED, pin("once", at = 1))
        assertEquals(ControlOutcome.IGNORED, pin("line", at = 1))

        assertEquals(ControlOutcome.PARKED, pin("late", at = 8))
        store("late")
        MessageControlOps.applyParked(database.messageDao(), database.messageDao().findBySenderAndWireId(PEER, "late")!!, now)
        assertEquals(listOf("late"), pinned())
    }

    @Test
    fun `should break a tie on an equal counter for the greater actor DID and keep the last actor after an unpin`() = runTest {
        store("a")
        assertEquals(ControlOutcome.APPLIED, pin("a", at = 5, actor = "did:key:zB"))
        assertEquals("a smaller DID loses the tie", ControlOutcome.IGNORED, pin("a", at = 5, pin = false, actor = "did:key:zA"))
        assertEquals("the same frame again changes nothing", ControlOutcome.IGNORED, pin("a", at = 5, actor = "did:key:zB"))
        assertEquals(listOf("a"), pinned())

        assertEquals("a greater DID wins the tie", ControlOutcome.APPLIED, pin("a", at = 5, pin = false, actor = "did:key:zC"))
        assertEquals(emptyList<String>(), pinned())
        assertEquals("did:key:zC", database.messageDao().findBySenderAndWireId(PEER, "a")!!.pinnedBy)
        assertEquals(ControlOutcome.IGNORED, pin("a", at = 5, actor = "did:key:zA"))
    }

    @Test
    fun `should owe every member of a group the pin and send an unpin without until`() = runTest {
        store("m", chat = GROUP, sender = MEMBER_A)
        val wire = RecordingWire()
        val outbox = ControlOutboxRepositoryImpl(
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

        assertTrue(outbox.setPin("local-m", PinDuration.WEEK))
        val owed = database.messageControlOutboxDao().getAll()
        assertEquals(setOf(ControlOutboxKind.PIN.name), owed.map { it.kind }.toSet())
        assertEquals(setOf(MEMBER_A, MEMBER_B), owed.map { it.recipientDid }.toSet())
        outbox.flush()
        wire.sent.forEach { assertEquals(OUR_GROUP_DID, it.from) }
        val pinFrame = PinCodec.parse(wire.sent.first().body)!!
        assertEquals(listOf(true, NOW + 7 * DAY), listOf(pinFrame.pin, pinFrame.until))

        now += 1_000
        wire.sent.clear()
        assertTrue(outbox.setPin("local-m", null))
        outbox.flush()
        assertEquals(setOf(MEMBER_A, MEMBER_B), wire.sent.map { it.to }.toSet())
        wire.sent.forEach {
            assertFalse("an unpin carries no until", it.body.has("until"))
            assertFalse(PinCodec.parse(it.body)!!.pin)
        }
    }

    @Test
    fun `should refuse a pin and an unpin in a chat with someone blocked`() = runTest {
        store("m", chat = BLOCKED, sender = MEMBER_A)
        val outbox = ControlOutboxRepositoryImpl(
            database.conversationDao(),
            database.messageDao(),
            database.messageControlOutboxDao(),
            database.groupMemberDao(),
            database.accountDao(),
            database.avatarDao(),
            database.chatDeleteOutboxDao(),
            database.groupRingKeyDao(),
            InlineTransactionRunner,
            RecordingWire(),
            removePacked = {},
        ) { now }
        assertFalse(outbox.setPin("local-m", PinDuration.WEEK))

        database.messageDao().applyPin("local-m", 1, 0, MEMBER_A)
        assertFalse(outbox.setPin("local-m", null))
        assertTrue(database.messageControlOutboxDao().getAll().isEmpty())
    }

    private class RecordingWire : ControlWire {
        class Sent(envelope: String, val from: String, val to: String) {
            val body: JSONObject = JSONObject(envelope).getJSONObject("body")
        }

        val sent = mutableListOf<Sent>()

        override suspend fun send(envelope: String, from: String, to: String, dial: Boolean): WireResult {
            sent += Sent(envelope, from, to)
            return WireResult.ACKED
        }
    }

    @Test
    fun `should keep the newest three pins and drop each pin once its end passes`() = runTest {
        listOf("a", "b", "c", "d").forEach { store(it) }
        pin("a", at = 1, until = NOW + DAY)
        pin("b", at = 2)
        pin("c", at = 3)
        assertEquals(listOf("a", "b", "c"), pinned())

        pin("d", at = 4)
        assertEquals("the fourth takes the oldest one out", listOf("b", "c", "d"), pinned())

        val older = database.messageDao().findBySenderAndWireId(PEER, "a")!!
        assertNull("the one pushed out is not pinned", older.pinnedUntil)
        assertEquals("it keeps its counter", 1L, older.pinnedAt)

        now = NOW + 2 * DAY
        pin("a", at = 5, until = NOW + DAY)
        assertEquals("a pin that came in already ended is not one", listOf("b", "c", "d"), pinned())

        val lines = database.messageDao().getMessagesForConversation(CHAT).first().filter { it.type == MessageType.SYSTEM.name }
        val named = lines.map { (SystemLineCodec.decode(it.content) as SystemLine.Pinned).targetId }
        assertEquals("one line for each pin that took, and none for the one that came in ended", setOf("a", "b", "c", "d"), named.toSet())
        assertEquals(4, named.size)
    }

    @Test
    fun `should write the unpin line only for an explicit unpin that applied`() = runTest {
        listOf("explicit", "stale", "expiry", "a", "b", "c", "d", "ended").forEach { store(it) }
        pin("explicit", at = 2)
        pin("explicit", at = 3, pin = false)
        pin("stale", at = 5)
        pin("stale", at = 4, pin = false)
        pin("expiry", at = 6, until = NOW - 1)
        listOf("a", "b", "c", "d").forEachIndexed { i, id -> pin(id, at = 10L + i) }
        pin("a", at = 14, pin = false)
        pin("ended", at = 15, until = NOW + 5)
        now = NOW + 10
        pin("ended", at = 16, pin = false)
        pin("late", at = 20, pin = false)
        pin("late", at = 21)
        store("late")
        MessageControlOps.applyParked(database.messageDao(), database.messageDao().findBySenderAndWireId(PEER, "late")!!, now)

        val unpinned = database.messageDao().getMessagesForConversation(CHAT).first()
            .filter { it.type == MessageType.SYSTEM.name }
            .mapNotNull { SystemLineCodec.decode(it.content) as? SystemLine.Unpinned }
            .map { it.targetId }
        assertEquals("only the applied unpin of an active pin writes a line; stale, ended, evicted, expired and superseded parked ops write none", listOf("explicit"), unpinned)
    }
}
