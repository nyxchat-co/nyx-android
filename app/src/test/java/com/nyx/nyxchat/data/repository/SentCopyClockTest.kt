package com.nyx.nyxchat.data.repository

import androidx.room.Room
import com.nyx.nyxchat.data.attachments.AttachmentDescriptorCodec
import com.nyx.nyxchat.data.attachments.transfer.NoOutgoingAttachments
import com.nyx.nyxchat.data.attachments.transfer.testConversation
import com.nyx.nyxchat.data.attachments.transfer.transactionRunner
import com.nyx.nyxchat.data.local.database.TestAppDatabase
import com.nyx.nyxchat.data.navia.NaviaManager
import com.nyx.nyxchat.domain.attachment.model.DescriptorStoreResult
import com.nyx.nyxchat.domain.control.ChatTimer
import com.nyx.nyxchat.domain.control.ReactionCodec
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.model.Message
import com.nyx.nyxchat.domain.model.MessageStatus
import com.nyx.nyxchat.domain.model.MessageType
import com.nyx.nyxchat.domain.repository.GroupRepository
import com.nyx.nyxchat.domain.repository.IncomingStore
import com.nyx.nyxchat.domain.repository.WebSocketRepository
import kotlinx.coroutines.test.runTest
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.mock
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** A copy of our own message, from another device of ours, is filed with its disappearing timer running since the send. */
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class SentCopyClockTest {

    private companion object {
        const val CHAT = "direct-1"
        const val OUR = "did:peer:2.Ez6LSown"
        const val WIRE = "828bf428-6dd5-4a16-9028-812b700303b2"
        const val HOUR = 3_600_000L
    }

    private lateinit var database: TestAppDatabase

    @Before
    fun setUp() = runTest {
        database = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), TestAppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        database.conversationDao().insertConversation(testConversation(id = CHAT))
    }

    @After
    fun tearDown() {
        database.close()
    }

    private fun texts() = MessageRepositoryImpl(
        messageDao = database.messageDao(),
        conversationDao = database.conversationDao(),
        groupMemberDao = database.groupMemberDao(),
        groupInviteDao = mock(),
        groupRosterOutboxDao = mock(),
        contactDao = database.contactDao(),
        naviaManager = mock<NaviaManager>(),
        webSocketRepository = mock<WebSocketRepository>(),
        groupRepository = mock<GroupRepository>(),
        transaction = database.transactionRunner(),
        mediatorAuthAdvertiser = mock(),
        chatDeleteOutboxDao = mock(),
        outgoingAttachments = NoOutgoingAttachments,
        whistleWire = com.nyx.nyxchat.data.whistle.NoWhistleWire,
    )

    private fun attachments() = IncomingAttachmentRepositoryImpl(
        messageDao = database.messageDao(),
        conversationDao = database.conversationDao(),
        attachmentDao = database.attachmentDao(),
        transaction = database.transactionRunner(),
        codec = AttachmentDescriptorCodec(),
        onFetched = {},
    )

    private fun copy(id: String, sentAt: Long) = Message(
        id = id,
        wireId = "wire-$id",
        conversationId = CHAT,
        senderId = OUR,
        content = "soon gone",
        timestamp = sentAt,
        status = MessageStatus.SENT,
        type = MessageType.TEXT,
        ttlSecs = 3_600,
    )

    private suspend fun attachment(writtenAt: Long, sentAt: Long? = writtenAt): DescriptorStoreResult {
        fun b64(size: Int) = java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(size))
        val item = JSONObject()
            .put("kind", "file").put("media_type", "application/pdf").put("filename", "a.pdf")
            .put("blob", "0m2JeFP9JgrI1NtrYYWwSg").put("alg", "nyx-blob-1").put("key", b64(32)).put("digest", b64(32))
            .put("size", 30_000).put("padded_size", 30_720)
        val body = JSONObject().put("v", 1).put("items", JSONArray().put(item)).put("timer", JSONObject().put("secs", 3_600).put("rev", 2))
        val chat = Conversation(
            id = CHAT, name = null, participants = emptyList(), lastMessage = null, unreadCount = 0, isPinned = false,
            createdAt = 0L, updatedAt = 0L, type = ConversationType.DIRECT, status = ConversationStatus.ACTIVE, avatarUrl = null,
        )
        return attachments().storeSentDescriptor(chat, "local-file", WIRE, OUR, body, body.toString().length, writtenAt, sentAt)
    }

    private suspend fun stored(wire: String) = database.messageDao().findBySenderAndWireId(OUR, wire)

    /** A copy written at [writtenAt] that says it left at [sentAt]. */
    private suspend fun file(id: String, writtenAt: Long, sentAt: Long? = writtenAt, timer: ChatTimer? = null) = texts().saveSentCopy(copy(id, writtenAt), timer, sentAt)

    @Test
    fun `a message written offline and sent late has its time left from the send`() = runTest {
        val now = System.currentTimeMillis()

        assertEquals(IncomingStore.STORED, file("a", writtenAt = now - 2 * HOUR, sentAt = now - 10_000))
        assertEquals(DescriptorStoreResult.STORED, attachment(writtenAt = now - 2 * HOUR, sentAt = now - 10_000))

        assertEquals(listOf(now - 10_000 + HOUR, now - 10_000 + HOUR), listOf(stored("wire-a")!!.expiresAt, stored(WIRE)!!.expiresAt))
    }

    @Test
    fun `a copy that does not say when it left is timed from now, and is not lost`() = runTest {
        val before = System.currentTimeMillis()

        assertEquals(IncomingStore.STORED, file("a", writtenAt = before - 2 * HOUR, sentAt = null))
        assertEquals(DescriptorStoreResult.STORED, attachment(writtenAt = before - 2 * HOUR, sentAt = null))

        for (wire in listOf("wire-a", WIRE)) assertTrue(wire, stored(wire)!!.expiresAt!! in (before + HOUR)..(System.currentTimeMillis() + HOUR))
    }

    @Test
    fun `a copy goes its lifetime after the send, never after a send still to come`() = runTest {
        val now = System.currentTimeMillis()

        assertEquals(IncomingStore.STORED, file("a", now - 10_000))
        file("ahead", now + 2 * HOUR)
        assertEquals(DescriptorStoreResult.STORED, attachment(now - 10_000))

        assertEquals(listOf(now - 10_000 + HOUR, now - 10_000 + HOUR), listOf(stored("wire-a")!!.expiresAt, stored(WIRE)!!.expiresAt))
        assertTrue(stored("wire-ahead")!!.expiresAt!! in (now + HOUR)..(System.currentTimeMillis() + HOUR))
    }

    @Test
    fun `a copy whose time already ran out is not filed, and leaves what the sweep would`() = runTest {
        val sentAt = System.currentTimeMillis() - 2 * HOUR
        val reaction = JSONObject().put("id", "wire-a").put("from", OUR).put("emoji", "\uD83D\uDC4D").put("at", 4).toString()
        MessageControlRepositoryImpl(database.messageDao(), database.conversationDao(), database.contactDao(), database.groupMemberDao(), database.avatarDao(), database.transactionRunner()) { System.currentTimeMillis() }
            .applyReaction(CHAT, OUR, ReactionCodec.parse(JSONObject(reaction))!!, reaction)

        assertEquals(IncomingStore.REPLAY, file("a", sentAt, timer = ChatTimer(3_600, 2)))
        assertEquals(DescriptorStoreResult.TOMBSTONED, attachment(sentAt))

        for (wire in listOf("wire-a", WIRE)) {
            assertNull(stored(wire))
            assertTrue(database.messageDao().isTombstoned(OUR, wire, System.currentTimeMillis()))
        }
        assertTrue(database.attachmentDao().getAttachmentsForMessage("local-file").isEmpty())
        assertTrue(database.messageDao().getPendingOpsFor(OUR, "wire-a").isEmpty())
        assertEquals("the chat still learns the timer", 3_600, database.conversationDao().getConversationById(CHAT)!!.disappearSecs)
    }
}
