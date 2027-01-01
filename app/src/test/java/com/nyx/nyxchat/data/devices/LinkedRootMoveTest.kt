package com.nyx.nyxchat.data.devices

import androidx.room.Room
import com.nyx.nyxchat.data.attachments.transfer.InlineTransactionRunner
import com.nyx.nyxchat.data.local.database.TestAppDatabase
import com.nyx.nyxchat.data.local.database.entity.DeviceEntity
import com.nyx.nyxchat.data.local.database.entity.DeviceListEntity
import com.nyx.nyxchat.data.local.database.entity.GroupMemberEntity
import com.nyx.nyxchat.data.local.database.entity.MessageEntity
import com.nyx.nyxchat.data.local.database.mapper.ConversationMapper
import com.nyx.nyxchat.data.repository.RosterLock
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.model.Participant
import com.nyx.nyxchat.domain.model.ParticipantRole
import com.nyx.nyxchat.domain.repository.GroupRepository
import com.nyx.nyxchat.domain.storage.StorageClock
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.concurrent.Executor

@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class LinkedRootMoveTest {

    private companion object {
        const val OLD = "did:peer:old-root"
        const val NEW = "did:peer:new-root"
        const val PEER = "did:peer:peer"
        const val THIS_DEVICE = "did:peer:this-device"
        const val CHAT = "chat"
        const val GROUP = "group-1"
        const val NOW = 1_800_000_000_000L
    }

    private lateinit var database: TestAppDatabase
    private lateinit var move: LinkedRootMove
    private val groups: GroupRepository = mock()

    @Before
    fun setUp() = runTest {
        val direct = Executor { it.run() }
        database = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), TestAppDatabase::class.java)
            .allowMainThreadQueries()
            .setQueryExecutor(direct)
            .setTransactionExecutor(direct)
            .build()
        move = LinkedRootMove(database.deviceDao(), database.conversationDao(), database.messageDao(), database.groupMemberDao(), database.groupRemoveOutboxDao(), RosterLock(), InlineTransactionRunner, StorageClock { NOW }, dagger.Lazy { groups })
        database.conversationDao().insertConversation(
            ConversationMapper.toEntity(
                Conversation(
                    CHAT,
                    "Peer",
                    listOf(Participant(OLD, "", null, ParticipantRole.MEMBER, 0L, true), Participant(PEER, "Peer", null, ParticipantRole.MEMBER, 0L, false)),
                    null,
                    0,
                    false,
                    0L,
                    0L,
                    ConversationType.DIRECT,
                    ConversationStatus.ACTIVE,
                    null,
                ),
            ),
        )
        database.messageDao().insertMessage(MessageEntity(id = "m1", wireId = "m1", conversationId = CHAT, senderId = OLD, content = "hi", timestamp = 1L, status = "SENT", type = "TEXT"))
        database.deviceDao().putDevice(DeviceEntity(THIS_DEVICE, OLD, null, thisDevice = true))
        database.deviceDao().putList(DeviceListEntity(OLD, own = true, version = 3, tag = "tag", blob = ByteArray(1)))
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun `a linked device follows its root to the new DID in its device row, its lists, its chat and its messages`() = runTest {
        move.move(OLD, NEW)

        assertEquals(NEW, database.deviceDao().thisDeviceRootOf(THIS_DEVICE))
        assertNull(database.deviceDao().getList(OLD))
        val participants = ConversationMapper.toDomainModel(database.conversationDao().getConversationById(CHAT)!!).participants
        assertEquals(NEW, participants.single { it.isCurrentUser }.userId)
        assertEquals(PEER, participants.single { !it.isCurrentUser }.userId)
        assertNotNull(database.messageDao().findBySenderAndWireId(NEW, "m1"))
    }

    @Test
    fun `a group on a linked device follows the root too, its own member row and what it wrote and the participants name the new DID`() = runTest {
        database.conversationDao().insertConversation(
            ConversationMapper.toEntity(
                Conversation(
                    GROUP,
                    "Group",
                    listOf(Participant(OLD, "me", null, ParticipantRole.MEMBER, 0L, true), Participant(PEER, "Peer", null, ParticipantRole.MEMBER, 0L, false)),
                    null,
                    0,
                    false,
                    0L,
                    0L,
                    ConversationType.GROUP,
                    ConversationStatus.ACTIVE,
                    null,
                ),
            ),
        )
        database.groupMemberDao().insertMember(GroupMemberEntity(groupId = GROUP, groupDid = OLD, displayName = "me", isSelf = true, addedAt = 1L))
        database.groupMemberDao().insertMember(GroupMemberEntity(groupId = GROUP, groupDid = PEER, displayName = "Peer", addedAt = 1L))
        // A roster of a member who applied the move first already named the new DID
        database.groupMemberDao().insertMember(GroupMemberEntity(groupId = GROUP, groupDid = NEW, displayName = "me", addedAt = 2L))
        database.messageDao().insertMessage(MessageEntity(id = "g1", wireId = "g1", conversationId = GROUP, senderId = OLD, content = "hi", timestamp = 1L, status = "SENT", type = "TEXT"))

        move.move(OLD, NEW)

        val self = database.groupMemberDao().getMember(GROUP, NEW)!!
        assertEquals(true, self.isSelf)
        assertEquals(NEW, database.groupMemberDao().getOurGroupDid(GROUP))
        assertNotNull(database.messageDao().findBySenderAndWireId(NEW, "g1"))
        val participants = ConversationMapper.toDomainModel(database.conversationDao().getConversationById(GROUP)!!).participants
        assertEquals(NEW, participants.single { it.isCurrentUser }.userId)
        assertEquals(PEER, participants.single { !it.isCurrentUser }.userId)
        // An admin who left may have named the new DID before our row had it
        verify(groups).settleAdmin(GROUP)
        // Nothing was sent and the direct chat was moved as before
        assertEquals(NEW, ConversationMapper.toDomainModel(database.conversationDao().getConversationById(CHAT)!!).participants.single { it.isCurrentUser }.userId)
    }
}
