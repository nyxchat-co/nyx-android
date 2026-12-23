package com.nyx.nyxchat.data.repository

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.nyx.nyxchat.data.attachments.transfer.NoOutgoingAttachments
import com.nyx.nyxchat.data.local.database.TestAppDatabase
import com.nyx.nyxchat.data.local.database.entity.ConversationEntity
import com.nyx.nyxchat.data.local.database.entity.MessageEntity
import com.nyx.nyxchat.data.local.database.transaction.DatabaseTransactionRunner
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.mock
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The chat list previews a message that waits to go out until its time runs out, and then drops it with no other write. */
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class WaitingMessagePreviewTest {

    private lateinit var database: TestAppDatabase
    private lateinit var repository: MessageRepositoryImpl

    private val transaction = object : DatabaseTransactionRunner {
        override suspend fun <R> invoke(block: suspend () -> R): R = block()
    }

    @Before
    fun setUp() {
        database = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), TestAppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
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

    @Test
    fun `should drop a waiting message from the preview when its time passes`() = runTest {
        database.conversationDao().insertConversation(
            ConversationEntity(
                id = "c1",
                displayName = "c1",
                participants = """[{"userId":"me","displayName":"Me","role":"OWNER","isCurrentUser":true,"joinedAt":1},{"userId":"peer","displayName":"Peer","role":"MEMBER","isCurrentUser":false,"joinedAt":1}]""",
                timestamp = 1_000L,
                type = "DIRECT",
                status = "ACTIVE",
            ),
        )
        // Rounded up to the second: the preview query reads the clock in whole seconds
        val runsOut = (System.currentTimeMillis() / 1_000 + 2) * 1_000
        database.messageDao().insertNewMessage(
            MessageEntity(
                id = "wait",
                wireId = "wait",
                conversationId = "c1",
                senderId = "me",
                content = "hi",
                timestamp = 2_000L,
                status = "SENDING",
                type = "TEXT",
                ttlSecs = 60,
                expiresAt = runsOut,
            ),
        )
        val previews = repository.getConversations()

        assertEquals("wait", previews.first().single().lastMessage?.id)

        assertNull(previews.first { it.single().lastMessage == null }.single().lastMessage)
    }
}
