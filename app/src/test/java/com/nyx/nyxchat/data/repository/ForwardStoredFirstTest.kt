package com.nyx.nyxchat.data.repository

import com.nyx.nyxchat.data.attachments.transfer.NoOutgoingAttachments
import androidx.room.Room
import com.nyx.nyxchat.data.local.database.TestAppDatabase
import com.nyx.nyxchat.data.local.database.entity.MessageEntity
import com.nyx.nyxchat.data.local.database.mapper.ConversationMapper
import com.nyx.nyxchat.data.local.database.transaction.DatabaseTransactionRunner
import com.nyx.nyxchat.data.navia.NaviaManager
import com.nyx.nyxchat.domain.chat.usecase.ForwardMessagesUseCase
import com.nyx.nyxchat.domain.chat.usecase.ForwardParams
import com.nyx.nyxchat.domain.chat.usecase.SendMessageUseCase
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.model.MessageStatus
import com.nyx.nyxchat.domain.model.MessageType
import com.nyx.nyxchat.domain.model.Participant
import com.nyx.nyxchat.domain.model.ParticipantRole
import com.nyx.nyxchat.domain.repository.WebSocketRepository
import com.nyx.nyxchat.domain.whistle.ChatSpacing
import com.nyx.nyxchat.domain.whistle.MailboxHold
import com.nyx.nyxchat.routed
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.concurrent.Executor
import kotlin.random.Random

/** A forward to several chats at Maximum is stored for all of them before the first gap, so an app that closes loses none. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class ForwardStoredFirstTest {

    private lateinit var database: TestAppDatabase
    private val naviaManager: NaviaManager = mock()
    private val webSocketRepository: WebSocketRepository = mock()

    @Before
    fun setUp() = kotlinx.coroutines.runBlocking {
        val direct = Executor { it.run() }
        database = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), TestAppDatabase::class.java)
            .allowMainThreadQueries()
            .setQueryExecutor(direct)
            .setTransactionExecutor(direct)
            .build()
        whenever(webSocketRepository.isConnected).thenReturn(MutableStateFlow(true))
        whenever(webSocketRepository.updateRequired).thenReturn(MutableStateFlow(null))
        whenever(webSocketRepository.hasMailboxRoute(anyOrNull())).thenReturn(false)
        whenever(webSocketRepository.awaitConnected(any())).thenReturn(true)
        whenever(naviaManager.packRouted(any(), any(), any())).thenReturn(routed("packed"))
        for (name in listOf("source", "one", "two")) {
            database.conversationDao().insertConversation(
                ConversationMapper.toEntity(
                    Conversation(
                        id = name,
                        name = name,
                        participants = listOf(
                            Participant("did:mb:$name", "Me", null, ParticipantRole.MEMBER, 0L, isCurrentUser = true),
                            Participant("did:peer:peer-$name", name, null, ParticipantRole.MEMBER, 0L, isCurrentUser = false),
                        ),
                        lastMessage = null,
                        unreadCount = 0,
                        isPinned = false,
                        createdAt = 0L,
                        updatedAt = 0L,
                        type = ConversationType.DIRECT,
                        status = ConversationStatus.ACTIVE,
                        avatarUrl = null,
                    ),
                ),
            )
        }
        database.messageDao().insertNewMessage(
            MessageEntity(id = "m1", wireId = "m1", conversationId = "source", senderId = "did:mb:source", content = "text", timestamp = 100, status = MessageStatus.DELIVERED.name, type = MessageType.TEXT.name, wireSenderId = "did:mb:source"),
        )
        Unit
    }

    @After
    fun tearDown() {
        database.close()
    }

    private fun repository() = MessageRepositoryImpl(
        messageDao = database.messageDao(),
        conversationDao = database.conversationDao(),
        groupMemberDao = database.groupMemberDao(),
        groupInviteDao = database.groupInviteDao(),
        groupRosterOutboxDao = mock(),
        contactDao = mock(),
        naviaManager = naviaManager,
        webSocketRepository = webSocketRepository,
        groupRepository = mock(),
        transaction = object : DatabaseTransactionRunner {
            override suspend fun <R> invoke(block: suspend () -> R): R = block()
        },
        mediatorAuthAdvertiser = mock(),
        chatDeleteOutboxDao = mock(),
        outgoingAttachments = NoOutgoingAttachments,
        whistleWire = com.nyx.nyxchat.data.whistle.FakeWhistleWire(),
        mailboxes = MailboxHold { it.startsWith("did:mb:") },
    )

    private fun statuses(conversation: String): List<String> = database.openHelper.readableDatabase.query("SELECT status FROM messages WHERE conversation_id = '$conversation'").use { rows ->
        buildList { while (rows.moveToNext()) add(rows.getString(0)) }
    }

    @Test
    fun `a forward the app closed between two chats reaches the second after a new start`() = runTest {
        val process = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler))
        val first = repository()
        val forward = ForwardMessagesUseCase(first, mock(), SendMessageUseCase(first, process), mock(), mock(), mock(), process, ChatSpacing({ true }, Random(1)))

        forward(ForwardParams("source", listOf("m1"), listOf("one", "two"), null))
        runCurrent()
        process.cancel()

        assertEquals(listOf(MessageStatus.SENDING.name), statuses("two"))

        repository().flushMailboxQueue("two", "did:mb:two")

        verify(naviaManager).packRouted(any(), org.mockito.kotlin.eq("did:mb:two"), org.mockito.kotlin.eq("did:peer:peer-two"))
        assertEquals(listOf(MessageStatus.SENT.name), statuses("two"))
    }
}
