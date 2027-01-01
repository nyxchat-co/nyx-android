package com.nyx.nyxchat.data.sync

import androidx.room.Room
import com.nyx.nyxchat.data.devices.DeviceDirectory
import com.nyx.nyxchat.data.local.database.TestAppDatabase
import com.nyx.nyxchat.data.local.database.entity.ConversationEntity
import com.nyx.nyxchat.data.local.database.entity.MessageEntity
import com.nyx.nyxchat.data.local.database.entity.OwnDeviceEntity
import com.nyx.nyxchat.data.local.database.entity.SyncOutboxEntity
import com.nyx.nyxchat.data.local.database.mapper.ConversationMapper
import com.nyx.nyxchat.data.repository.MessageControlOps
import com.nyx.nyxchat.domain.control.ChatDeleteCodec
import com.nyx.nyxchat.domain.control.MessageDeleteCodec
import com.nyx.nyxchat.domain.control.MessageEditFrame
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.model.DidCommTypes
import com.nyx.nyxchat.domain.model.MessageStatus
import com.nyx.nyxchat.domain.model.MessageType
import com.nyx.nyxchat.domain.model.Participant
import com.nyx.nyxchat.domain.model.ParticipantRole
import com.nyx.nyxchat.domain.sync.SyncItem
import com.nyx.nyxchat.domain.sync.SyncWire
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

/** What waits for our other devices does not outlive the message or the chat it is a copy of. */
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class SyncCopyPurgeTest {

    private companion object {
        const val DAY = 24 * 60 * 60 * 1000L
        const val NOW = 1_800_000_000_000L
        const val TEXT = "https://didcomm.org/basicmessage/2.0/message"
        const val REACTION = "https://didcomm.org/navia/1.0/reaction"
        const val EDIT = "https://didcomm.org/navia/1.0/message-edit"
    }

    private lateinit var database: TestAppDatabase

    @Before
    fun setUp() = runTest {
        val direct = Executor { it.run() }
        database = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), TestAppDatabase::class.java)
            .allowMainThreadQueries()
            .setQueryExecutor(direct)
            .setTransactionExecutor(direct)
            .build()
        database.deviceDao().putOwnDevice(OwnDeviceEntity("d1", "Laptop", "desktop", main = false, linkOurDid = "did:peer:ours", linkPeerDid = "did:peer:theirs"))
    }

    @After
    fun tearDown() {
        database.close()
    }

    /** A relayed document carries its body as text. */
    private fun inner(id: String, type: String, body: String = "{}") = JSONObject().put("id", id).put("type", type).put("body", body).toString()

    private suspend fun queue(name: String, item: SyncItem, queuedAt: Long = NOW) {
        names[database.deviceDao().enqueueSync(SyncOutboxEntity(ownDeviceId = "d1", item = SyncWire.encode(item).toString(), queuedAt = queuedAt))] = name
    }

    private val names = mutableMapOf<Long, String>()

    private suspend fun owed() = database.deviceDao().syncItemsOf("d1").map { names.getValue(it.id) }

    private suspend fun queueChat() {
        queue("m1", SyncItem.Sent("c1", inner("w1", TEXT)))
        queue("m1 relayed", SyncItem.Recv("c1", "did:peer:me", NOW, inner("w1", TEXT)))
        queue("reaction to m1", SyncItem.Sent("c1", inner("r1", REACTION, JSONObject().put("id", "w1").toString())))
        queue("edit of m1", SyncItem.Sent("c1", inner("e1", EDIT, JSONObject().put("id", "w1").put("text", "changed").toString())))
        queue("m2", SyncItem.Sent("c1", inner("w2", TEXT, "not a document")))
        queue("delete relay", SyncItem.Sent("c1", inner("x1", MessageDeleteCodec.TYPE_MESSAGE_DELETE, "{\"ids\":[\"w1\"]}")))
        queue("chat delete", SyncItem.Sent("c1", inner("x2", ChatDeleteCodec.TYPE_CHAT_DELETE)))
        queue("group leave", SyncItem.Sent("c1", inner("x3", DidCommTypes.GROUP_LEAVE)))
        queue("local delete", SyncItem.LocalDelete("c1", listOf("w1")))
        queue("other chat", SyncItem.Sent("c2", inner("w3", TEXT)))
    }

    @Test
    fun `a message that goes from this device takes its queued copies and leaves what asks for a delete`() = runTest {
        database.conversationDao().insertConversation(ConversationEntity(id = "c1", displayName = null, participants = "[]", timestamp = 0, type = ConversationType.DIRECT.name, status = ConversationStatus.ACTIVE.name))
        val row = MessageEntity(id = "w1", wireId = "w1", conversationId = "c1", senderId = "did:peer:me", content = "hello", timestamp = NOW, status = MessageStatus.SENT.name, type = MessageType.TEXT.name, wireSenderId = "did:peer:me")
        database.messageDao().insertNewMessage(row)
        queueChat()

        MessageControlOps.removeRow(database.messageDao(), row, NOW)

        assertEquals(listOf("m2", "delete relay", "chat delete", "group leave", "local delete", "other chat"), owed())
    }

    @Test
    fun `messages removed together take their copies together`() = runTest {
        database.conversationDao().insertConversation(ConversationEntity(id = "c1", displayName = null, participants = "[]", timestamp = 0, type = ConversationType.DIRECT.name, status = ConversationStatus.ACTIVE.name))
        val rows = listOf("w1", "w2").map { MessageEntity(id = it, wireId = it, conversationId = "c1", senderId = "did:peer:me", content = "hello", timestamp = NOW, status = MessageStatus.SENT.name, type = MessageType.TEXT.name, wireSenderId = "did:peer:me") }
        rows.forEach { database.messageDao().insertNewMessage(it) }
        queueChat()

        MessageControlOps.removeRows(database.messageDao(), rows, NOW)

        assertEquals(listOf("delete relay", "chat delete", "group leave", "local delete", "other chat"), owed())
    }

    @Test
    fun `a deleted chat takes its queued copies and leaves what asks for a delete`() = runTest {
        queueChat()

        database.messageDao().deleteSyncCopiesIn("c1")

        assertEquals(listOf("delete relay", "chat delete", "group leave", "local delete", "other chat"), owed())
    }

    @Test
    fun `a deleted chat takes what was passed on about it, and not what is ours`() = runTest {
        suspend fun passedOn(name: String, item: SyncItem) {
            names[database.deviceDao().enqueueSync(SyncOutboxEntity(ownDeviceId = "d1", item = SyncWire.encode(item).put("relayed", 1).toString(), queuedAt = NOW))] = name
        }
        passedOn("conv", SyncItem.Conv("c1", 1, 0, false, false, false, "Ana"))
        passedOn("read", SyncItem.Read("c1", 5))
        passedOn("local delete", SyncItem.LocalDelete("c1", listOf("w1")))
        passedOn("chat delete", SyncItem.Sent("c1", inner("x2", ChatDeleteCodec.TYPE_CHAT_DELETE)))
        passedOn("other chat", SyncItem.Read("c2", 5))
        queue("our read", SyncItem.Read("c1", 6))
        queue("our picture for it", SyncItem.Picture("c1", 1, null))
        queue("our own picture", SyncItem.Picture(null, 1, null))

        database.messageDao().deleteRelayedStateIn("c1")

        assertEquals(listOf("chat delete", "other chat", "our read", "our own picture"), owed())
    }

    @Test
    fun `an edit leaves the old text in no queued copy of its message`() = runTest {
        database.conversationDao().insertConversation(ConversationEntity(id = "c1", displayName = null, participants = "[]", timestamp = 0, type = ConversationType.DIRECT.name, status = ConversationStatus.ACTIVE.name))
        val row = MessageEntity(id = "w1", wireId = "w1", conversationId = "c1", senderId = "did:peer:me", content = "before", timestamp = NOW, status = MessageStatus.SENT.name, type = MessageType.TEXT.name, wireSenderId = "did:peer:me")
        database.messageDao().insertNewMessage(row)
        queue("plain", SyncItem.Sent("c1", inner("w1", TEXT, "before")))
        queue("reply", SyncItem.Sent("c1", inner("w1", TEXT, JSONObject().put("text", "before").put("reply_to", JSONObject().put("id", "w0")).toString())))
        queue("earlier edit", SyncItem.Sent("c1", inner("e1", EDIT, JSONObject().put("id", "w1").put("text", "before").toString())))
        queue("reaction", SyncItem.Sent("c1", inner("r1", REACTION, JSONObject().put("id", "w1").toString())))

        assertTrue(MessageControlOps.applyEdit(database.messageDao(), row, "did:peer:me", MessageEditFrame(id = "w1", at = NOW + 1, text = "after", linkPreview = null)))

        val items = database.deviceDao().syncItemsOf("d1").map { it.item }
        assertEquals(4, items.size)
        assertTrue(items.none { "before" in it })
        assertEquals(3, items.count { "after" in it })
    }

    @Test
    fun `an edit rewrites no queued copy of another author's message under the same id`() = runTest {
        val me = Participant("did:peer:me", "Me", null, ParticipantRole.MEMBER, 0L, isCurrentUser = true)
        val chat = Conversation(id = "c1", name = "c1", participants = listOf(me), lastMessage = null, unreadCount = 0, isPinned = false, createdAt = 0L, updatedAt = 0L, type = ConversationType.GROUP, status = ConversationStatus.ACTIVE, avatarUrl = null)
        database.conversationDao().insertConversation(ConversationMapper.toEntity(chat))
        val theirs = MessageEntity(id = "local-1", wireId = "w1", conversationId = "c1", senderId = "did:peer:peer", content = "before", timestamp = NOW, status = MessageStatus.DELIVERED.name, type = MessageType.TEXT.name, wireSenderId = "did:peer:peer")
        // One another device of ours wrote: filed under our DID, with a local id of its own
        val ours = MessageEntity(id = "local-2", wireId = "w2", conversationId = "c1", senderId = "did:peer:me", content = "before", timestamp = NOW, status = MessageStatus.SENT.name, type = MessageType.TEXT.name, wireSenderId = "did:peer:me")
        listOf(theirs, ours).forEach { database.messageDao().insertNewMessage(it) }
        for (id in listOf("w1", "w2")) {
            queue("$id from the peer", SyncItem.Recv("c1", "did:peer:peer", NOW, inner(id, TEXT, "before")))
            queue("$id from another", SyncItem.Recv("c1", "did:peer:other", NOW, inner(id, TEXT, "before")))
            queue("$id from us", SyncItem.Sent("c1", inner(id, TEXT, "before")))
        }

        assertTrue(MessageControlOps.applyEdit(database.messageDao(), theirs, "did:peer:peer", MessageEditFrame(id = "w1", at = NOW + 1, text = "after", linkPreview = null)))
        assertTrue(MessageControlOps.applyEdit(database.messageDao(), ours, "did:peer:me", MessageEditFrame(id = "w2", at = NOW + 1, text = "after", linkPreview = null)))

        val rewritten = database.deviceDao().syncItemsOf("d1").filter { "after" in it.item }.map { names.getValue(it.id) }
        assertEquals(listOf("w1 from the peer", "w2 from us"), rewritten)
    }

    /** A group where we, a peer and another each sent a message under the id `w1`, with what was done to two of them. */
    private suspend fun queueSameIds(): MessageEntity {
        val me = Participant("did:peer:me", "Me", null, ParticipantRole.MEMBER, 0L, isCurrentUser = true)
        val chat = Conversation(id = "c1", name = "c1", participants = listOf(me), lastMessage = null, unreadCount = 0, isPinned = false, createdAt = 0L, updatedAt = 0L, type = ConversationType.GROUP, status = ConversationStatus.ACTIVE, avatarUrl = null)
        database.conversationDao().insertConversation(ConversationMapper.toEntity(chat))
        val theirs = MessageEntity(id = "local-1", wireId = "w1", conversationId = "c1", senderId = "did:peer:peer", content = "x", timestamp = NOW, status = MessageStatus.DELIVERED.name, type = MessageType.TEXT.name, wireSenderId = "did:peer:peer")
        database.messageDao().insertNewMessage(theirs)
        queue("theirs", SyncItem.Recv("c1", "did:peer:peer", NOW, inner("w1", TEXT)))
        queue("another's", SyncItem.Recv("c1", "did:peer:other", NOW, inner("w1", TEXT)))
        queue("ours", SyncItem.Sent("c1", inner("w1", TEXT)))
        queue("our reaction to theirs", SyncItem.Sent("c1", inner("r1", REACTION, JSONObject().put("id", "w1").put("from", "did:peer:peer").toString())))
        queue("our reaction to ours", SyncItem.Sent("c1", inner("r2", REACTION, JSONObject().put("id", "w1").put("from", "did:peer:me").toString())))
        queue("their edit of theirs", SyncItem.Recv("c1", "did:peer:peer", NOW, inner("e1", EDIT, JSONObject().put("id", "w1").toString())))
        queue("another's edit", SyncItem.Recv("c1", "did:peer:other", NOW, inner("e2", EDIT, JSONObject().put("id", "w1").toString())))
        return theirs
    }

    @Test
    fun `a removed message takes no queued copy of another author's message under the same id`() = runTest {
        val theirs = queueSameIds()

        MessageControlOps.removeRow(database.messageDao(), theirs, NOW)

        assertEquals(listOf("another's", "ours", "our reaction to ours", "another's edit"), owed())
    }

    @Test
    fun `a view once that is used up drops the copy of that message alone`() = runTest {
        val theirs = queueSameIds()

        MessageControlOps.removeSyncCopyOfMessage(database.messageDao(), theirs)

        assertEquals(listOf("another's", "ours", "our reaction to theirs", "our reaction to ours", "their edit of theirs", "another's edit"), owed())
    }

    @Test
    fun `the state of a chat that is gone waits thirty days and no longer`() = runTest {
        database.conversationDao().insertConversation(ConversationEntity(id = "c1", displayName = null, participants = "[]", timestamp = 0, type = ConversationType.DIRECT.name, status = ConversationStatus.ACTIVE.name))
        val old = NOW - 30 * DAY - 1
        queue("read of a chat", SyncItem.Read("c1", 5L), old)
        queue("read of a gone chat", SyncItem.Read("c9", 5L), old)
        queue("mute of a gone chat", SyncItem.Conv("c9", 2L, 0L, false, false, false, null), old)
        queue("delete in a gone chat", SyncItem.LocalDelete("c9", listOf("w9")), old)
        queue("young read of a gone chat", SyncItem.Read("c8", 5L), NOW - 30 * DAY)
        val wire = RecordingWire().apply { held += "did:peer:theirs" }

        SyncOutbox(database.deviceDao(), DeviceDirectory(database.deviceDao()), RecordingStore(), wire) { NOW }.flush()

        assertEquals(listOf("read of a chat", "young read of a gone chat"), owed())
    }

    @Test
    fun `a copy queued thirty days ago is dropped by the next pass, and a delete still owed is not`() = runTest {
        val old = NOW - 30 * DAY - 1
        database.conversationDao().insertConversation(ConversationEntity(id = "c1", displayName = null, participants = "[]", timestamp = 0, type = ConversationType.DIRECT.name, status = ConversationStatus.ACTIVE.name))
        queue("old message", SyncItem.Sent("c1", inner("w1", TEXT)), old)
        queue("old delete", SyncItem.LocalDelete("c1", listOf("w9")), old)
        queue("young message", SyncItem.Sent("c1", inner("w2", TEXT)), NOW - 30 * DAY)
        val wire = RecordingWire().apply { held += "did:peer:theirs" }

        SyncOutbox(database.deviceDao(), DeviceDirectory(database.deviceDao()), RecordingStore(), wire) { NOW }.flush()

        assertEquals(listOf("old delete", "young message"), owed())
    }
}
