package com.nyx.nyxchat.data.repository

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.nyx.nyxchat.data.attachments.transfer.NoOutgoingAttachments
import com.nyx.nyxchat.data.local.database.TestAppDatabase
import com.nyx.nyxchat.data.local.database.entity.CallEntity
import com.nyx.nyxchat.data.local.database.entity.ConversationEntity
import com.nyx.nyxchat.data.local.database.entity.MessageEntity
import com.nyx.nyxchat.data.local.database.entity.MessageReactionEntity
import com.nyx.nyxchat.data.local.database.transaction.DatabaseTransactionRunner
import com.nyx.nyxchat.domain.call.model.CallDirection
import com.nyx.nyxchat.domain.call.model.CallMedia
import com.nyx.nyxchat.domain.call.model.CallOutcome
import com.nyx.nyxchat.domain.chats.usecase.FilterConversationsUseCase
import com.nyx.nyxchat.domain.model.ChatFilter
import com.nyx.nyxchat.domain.model.Conversation
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.mock
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The chat list's last call, over a real Room database and the real repository. */
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class ChatRowCallPreviewTest {

    private lateinit var database: TestAppDatabase
    private lateinit var repository: MessageRepositoryImpl

    private val transaction = object : DatabaseTransactionRunner {
        override suspend fun <R> invoke(block: suspend () -> R): R = block()
    }

    @Before
    fun setUp() {
        database = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext(),
            TestAppDatabase::class.java,
        ).allowMainThreadQueries().build()
        repository = MessageRepositoryImpl(
            messageDao = database.messageDao(),
            conversationDao = database.conversationDao(),
            groupMemberDao = database.groupMemberDao(),
            groupInviteDao = database.groupInviteDao(),
            groupRosterOutboxDao = database.groupRosterOutboxDao(),
            contactDao = database.contactDao(),
            naviaManager = mock(),
            webSocketRepository = mock(),
            groupRepository = mock(),
            transaction = transaction,
            mediatorAuthAdvertiser = mock(),
            chatDeleteOutboxDao = mock(),
            outgoingAttachments = NoOutgoingAttachments,
            whistleWire = com.nyx.nyxchat.data.whistle.NoWhistleWire,
        )
    }

    @After
    fun tearDown() {
        database.close()
    }

    private suspend fun chat(id: String, timestamp: Long, type: String = "DIRECT", hidden: Boolean = false) {
        database.conversationDao().insertConversation(
            ConversationEntity(
                id = id,
                displayName = id,
                participants = """[{"userId":"me","displayName":"Me","role":"OWNER","isCurrentUser":true,"joinedAt":1},{"userId":"peer-$id","displayName":"Peer","role":"MEMBER","isCurrentUser":false,"joinedAt":1}]""",
                timestamp = timestamp,
                type = type,
                isHidden = hidden,
            ),
        )
    }

    private suspend fun message(chat: String, timestamp: Long) {
        database.messageDao().insertNewMessage(
            MessageEntity(id = "m-$chat-$timestamp", wireId = "w-$chat-$timestamp", conversationId = chat, senderId = "peer-$chat", content = "hello", timestamp = timestamp, status = "DELIVERED", type = "TEXT"),
        )
    }

    private suspend fun call(
        id: String,
        chat: String,
        at: Long,
        direction: CallDirection = CallDirection.INCOMING,
        media: CallMedia = CallMedia.AUDIO,
        outcome: CallOutcome = CallOutcome.ANSWERED,
    ) {
        database.callDao().put(CallEntity(id, chat, direction.name, media.name, outcome.name, at))
    }

    private suspend fun rows() = repository.getConversations().first().associateBy { it.id }

    @Test
    fun `the newest call shows over an older message`() = runTest {
        chat("a", 1_000L)
        message("a", 1_000L)
        call("c1", "a", 2_000L, media = CallMedia.VIDEO, outcome = CallOutcome.MISSED)

        val call = rows().getValue("a").lastCall

        assertNotNull(call)
        assertEquals(2_000L, call?.at)
        assertEquals(CallMedia.VIDEO, call?.media)
        assertTrue(call?.isMissed == true)
    }

    @Test
    fun `a newer message shows over an older call, and an answered or outgoing call is not missed`() = runTest {
        chat("a", 3_000L)
        message("a", 3_000L)
        call("c1", "a", 2_000L)
        chat("b", 1_000L)
        call("c2", "b", 2_000L, direction = CallDirection.OUTGOING, outcome = CallOutcome.CANCELLED)

        val rows = rows()

        assertNull(rows.getValue("a").lastCall)
        assertFalse(rows.getValue("b").lastCall?.isMissed == true)
    }

    @Test
    fun `a call moves its chat up the list`() = runTest {
        chat("old", 1_000L)
        message("old", 1_000L)
        chat("new", 3_000L)
        message("new", 3_000L)
        call("c1", "old", 4_000L)

        val listed = FilterConversationsUseCase()(repository.getConversations().first(), ChatFilter.ALL)

        assertEquals(listOf("old", "new"), listed.map { it.id })
    }

    @Test
    fun `a call newer than the message but older than a reaction does not show`() = runTest {
        chat("a", 1_000L)
        message("a", 1_000L)
        database.messageDao().upsertReaction(MessageReactionEntity(messageId = "m-a-1000", reactorDid = "peer-a", emoji = "x", at = 3_000L))
        call("c1", "a", 2_000L)

        assertNull(rows().getValue("a").lastCall)
    }

    @Test
    fun `deleting the call brings the message back`() = runTest {
        chat("a", 1_000L)
        message("a", 1_000L)
        call("c1", "a", 2_000L)

        val emissions = Channel<Conversation>(Channel.UNLIMITED)
        val collecting = launch(Dispatchers.Default) { repository.getConversations().collect { list -> list.firstOrNull { it.id == "a" }?.let { emissions.send(it) } } }
        assertNotNull(emissions.awaitMatching { it.lastCall != null }.lastCall)

        database.callDao().delete("c1")

        val back = emissions.awaitMatching { it.lastCall == null }
        assertNotNull(back.lastMessage)
        collecting.cancel()
    }

    private suspend fun Channel<Conversation>.awaitMatching(matches: (Conversation) -> Boolean): Conversation = withContext(Dispatchers.Default) {
        withTimeout(5_000L) {
            var row = receive()
            while (!matches(row)) row = receive()
            row
        }
    }

    @Test
    fun `a hidden chat and a group carry no call`() = runTest {
        chat("hidden", 1_000L, hidden = true)
        call("c1", "hidden", 2_000L)
        chat("group", 1_000L, type = "GROUP")
        call("c2", "group", 2_000L)

        assertNull(repository.getHiddenConversations().first().single().lastCall)
        assertNull(rows().getValue("group").lastCall)
    }
}
