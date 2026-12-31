package com.nyx.nyxchat.data.repository

import androidx.room.Room
import com.nyx.nyxchat.TEST_PEER_BUNDLE
import com.nyx.nyxchat.data.directory.MediatorOriginConfig
import com.nyx.nyxchat.data.local.database.TestAppDatabase
import com.nyx.nyxchat.data.local.database.dao.ConversationDao
import com.nyx.nyxchat.data.local.database.dao.GroupMemberDao
import com.nyx.nyxchat.data.local.database.mapper.ConversationMapper
import com.nyx.nyxchat.data.local.database.transaction.DatabaseTransactionRunner
import com.nyx.nyxchat.data.navia.NaviaManager
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.model.Participant
import com.nyx.nyxchat.domain.model.ParticipantRole
import com.nyx.nyxchat.domain.model.Result
import com.nyx.nyxchat.domain.repository.NaviaRepository
import com.nyx.nyxchat.domain.repository.WebSocketRepository
import com.nyx.nyxchat.domain.whistle.MailboxHold
import com.nyx.nyxchat.routed
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.concurrent.Executor

/** The invites of a round wait in `group_invites` for their turn, so one the app closed before is sent later. */
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class GroupInviteQueueTest {

    private companion object {
        const val GROUP_ID = "group-1"
        const val OUR_GROUP_DID = "did:peer:2.Ez6LSourGroup"
        const val OUR_PAIRWISE_DID = "did:peer:2.Ez6LSourPairwise"
        const val CONTACT_DID = "did:peer:2.Ez6LScontactPairwise"
    }

    private lateinit var database: TestAppDatabase
    private val groupMemberDao: GroupMemberDao = mock()
    private val conversationDao: ConversationDao = mock()
    private val naviaManager: NaviaManager = mock()
    private val naviaRepository: NaviaRepository = mock()
    private val webSocketRepository: WebSocketRepository = mock()
    private val connected = MutableStateFlow(true)

    private fun repository(mailboxes: MailboxHold = MailboxHold.None) = GroupRepositoryImpl(
        groupInviteDao = database.groupInviteDao(),
        groupMemberDao = groupMemberDao,
        groupRosterOutboxDao = mock(),
        groupLeaveOutboxDao = mock(),
        groupRemoveOutboxDao = mock(),
        groupInviteAnswerOutboxDao = mock(),
        groupPendingRemovalDao = mock(),
        groupPendingFrameDao = mock(),
        endedGroupMembershipDao = mock(),
        conversationDao = conversationDao,
        messageDao = mock(),
        naviaManager = naviaManager,
        naviaRepository = naviaRepository,
        webSocketRepository = webSocketRepository,
        userRepository = mock(),
        transaction = object : DatabaseTransactionRunner {
            override suspend fun <R> invoke(block: suspend () -> R): R = block()
        },
        mediatorAuthAdvertiser = mock(),
        mediatorOrigin = MediatorOriginConfig("https://mediator.example.org"),
        controlOutbox = dagger.Lazy { mock() },
        receiveDids = NaviaReceiveDids(naviaManager),
        mailboxes = mailboxes,
    )

    @Before
    fun setUp() = runBlocking {
        val direct = Executor { it.run() }
        database = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), TestAppDatabase::class.java)
            .allowMainThreadQueries()
            .setQueryExecutor(direct)
            .setTransactionExecutor(direct)
            .build()
        val chat = ConversationMapper.toEntity(
            Conversation(
                id = "direct-1",
                name = "Bob",
                participants = listOf(
                    Participant(OUR_PAIRWISE_DID, "Alice", null, ParticipantRole.MEMBER, 0L, isCurrentUser = true),
                    Participant(CONTACT_DID, "Bob", null, ParticipantRole.MEMBER, 0L, isCurrentUser = false),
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
        )
        database.conversationDao().insertConversation(chat.copy(id = GROUP_ID, type = ConversationType.GROUP.name))
        whenever(naviaRepository.startRatchetSession(any(), any(), any())).thenReturn(Result.Success(Unit))
        whenever(groupMemberDao.getOurGroupDid(GROUP_ID)).thenReturn(OUR_GROUP_DID)
        whenever(groupMemberDao.getAllRowsForGroup(GROUP_ID)).thenReturn(emptyList())
        whenever(groupMemberDao.getOtherMemberDids(any())).thenReturn(emptyList())
        whenever(conversationDao.findDirectConversationCandidates(CONTACT_DID)).thenReturn(listOf(chat))
        whenever(naviaRepository.mintRatchetBundle(any())).thenReturn(Result.Success(TEST_PEER_BUNDLE))
        whenever(naviaRepository.packRouted(any(), any(), any())).thenReturn(Result.Success(routed("packed-invite")))
        whenever(webSocketRepository.isConnected).thenReturn(connected)
        whenever(webSocketRepository.hasMailboxRoute(anyOrNull())).thenReturn(false)
        Unit
    }

    @After
    fun tearDown() {
        database.close()
    }

    private fun statuses(): List<String> = database.openHelper.readableDatabase.query("SELECT status FROM group_invites").use { rows ->
        buildList { while (rows.moveToNext()) add(rows.getString(0)) }
    }

    @Test
    fun `an invite stored for a round is sent after a new start, and waits again when nothing could leave`() = runTest {
        repository().queueGroupInvites(GROUP_ID, listOf(CONTACT_DID to "Bob"))
        assertEquals(listOf("QUEUED"), statuses())

        connected.value = false
        repository().sendQueuedInvites()
        assertEquals(listOf("QUEUED"), statuses())
        verify(webSocketRepository, never()).sendRouted(any())

        connected.value = true
        repository().sendQueuedInvites()
        assertEquals(listOf("PENDING"), statuses())
        verify(webSocketRepository).sendRouted(routed("packed-invite"))
    }

    @Test
    fun `a queued invite from a held mailbox waits for its link, and a cancelled one is never sent`() = runTest {
        val held = MailboxHold { it == OUR_PAIRWISE_DID }
        repository(held).queueGroupInvites(GROUP_ID, listOf(CONTACT_DID to "Bob"))

        repository(held).sendQueuedInvites()
        assertEquals(listOf("QUEUED"), statuses())
        repository(held).sendQueuedInvites(OUR_PAIRWISE_DID)
        assertEquals(listOf("PENDING"), statuses())

        database.openHelper.writableDatabase.execSQL("UPDATE group_invites SET status = 'QUEUED'")
        database.groupInviteDao().cancelPendingInvitesForGroup(GROUP_ID)
        assertEquals(listOf("CANCELLED"), statuses())
    }
}
