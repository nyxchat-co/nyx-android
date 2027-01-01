package com.nyx.nyxchat.data.ratchet

import androidx.room.Room
import com.nyx.nyxchat.data.backup.FakeHistory
import com.nyx.nyxchat.data.devices.DeviceDirectory
import com.nyx.nyxchat.data.local.database.TestAppDatabase
import com.nyx.nyxchat.data.local.database.entity.DeviceEntity
import com.nyx.nyxchat.data.local.database.entity.DeviceListEntity
import com.nyx.nyxchat.data.local.database.entity.GroupMemberEntity
import com.nyx.nyxchat.data.local.database.entity.MessageEntity
import com.nyx.nyxchat.data.local.database.entity.OwnDeviceEntity
import com.nyx.nyxchat.data.local.database.entity.SpareOutEntity
import com.nyx.nyxchat.data.local.database.mapper.ConversationMapper
import com.nyx.nyxchat.data.repository.GroupCatchUp
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.model.MessageStatus
import com.nyx.nyxchat.domain.model.MessageType
import com.nyx.nyxchat.domain.model.Participant
import com.nyx.nyxchat.domain.model.ParticipantRole
import com.nyx.nyxchat.domain.model.PeerBundle
import com.nyx.nyxchat.domain.storage.StorageClock
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.mock
import org.mockito.kotlin.verifyBlocking
import org.mockito.kotlin.verifyNoMoreInteractions
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.concurrent.Executor

/** How old [RoomRatchetPeerDirectory] says a pair is, which paces the restore `init`. */
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class RoomRatchetPeerDirectoryTest {

    private companion object {
        const val OUR = "did:key:zOur"
        const val OUR_GROUP_DID = "did:key:zOurGroup"
        const val MEMBER = "did:key:zMember"
    }

    private lateinit var database: TestAppDatabase
    private lateinit var directory: RoomRatchetPeerDirectory
    private val groupCatchUp: GroupCatchUp = mock()

    @Before
    fun setUp() {
        val direct = Executor { it.run() }
        database = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), TestAppDatabase::class.java)
            .allowMainThreadQueries()
            .setQueryExecutor(direct)
            .setTransactionExecutor(direct)
            .build()
        directory = RoomRatchetPeerDirectory(database.conversationDao(), database.contactDao(), database.groupMemberDao(), database.groupInviteDao(), database.messageDao(), FakeHistory(), DeviceDirectory(database.deviceDao()), database.deviceDao(), database.messageControlOutboxDao(), StorageClock { 1_000L }, groupCatchUp)
    }

    @After
    fun tearDown() {
        database.close()
    }

    private suspend fun direct(id: String, peer: String, lastActivity: Long, oldestMessage: Long?, disappearSecs: Int = 0) {
        val participants = listOf(Participant(OUR, "Me", null, ParticipantRole.MEMBER, 0L, true), Participant(peer, "Peer", null, ParticipantRole.MEMBER, 0L, false))
        val conversation = Conversation(id, "Chat", participants, null, 0, false, 0L, lastActivity, ConversationType.DIRECT, ConversationStatus.ACTIVE, null)
        database.conversationDao().insertConversation(ConversationMapper.toEntity(conversation).copy(timestamp = lastActivity, disappearSecs = disappearSecs))
        if (oldestMessage == null) return
        for ((i, at) in listOf(oldestMessage, lastActivity).withIndex()) {
            database.messageDao().insertMessage(MessageEntity(id = "$id-$i", wireId = "$id-w$i", conversationId = id, senderId = peer, content = "hi", timestamp = at, status = MessageStatus.SENT.name, type = MessageType.TEXT.name))
        }
    }

    @Test
    fun `a direct chat's pair began with its oldest message, not its last activity`() = runTest {
        direct("c1", "did:key:zPeer1", lastActivity = 9_000L, oldestMessage = 1_000L)

        assertEquals(listOf(1_000L), directory.allPeers().map { it.since })
    }

    @Test
    fun `a direct chat with a lifetime counts as old, whatever messages are left`() = runTest {
        direct("c1", "did:key:zPeer1", lastActivity = 9_000L, oldestMessage = 8_000L, disappearSecs = 300)

        assertEquals(listOf(0L), directory.allPeers().map { it.since })
    }

    @Test
    fun `a direct chat with no message has only its last activity`() = runTest {
        direct("c1", "did:key:zPeer1", lastActivity = 9_000L, oldestMessage = null)

        assertEquals(listOf(9_000L), directory.allPeers().map { it.since })
    }

    @Test
    fun `a group member's pair began when the member was added`() = runTest {
        database.conversationDao().insertConversation(
            ConversationMapper.toEntity(Conversation("g1", "Group", emptyList(), null, 0, false, 0L, 0L, ConversationType.GROUP, ConversationStatus.ACTIVE, null)),
        )
        database.groupMemberDao().insertMember(GroupMemberEntity("g1", OUR_GROUP_DID, "Me", isSelf = true, addedAt = 100L, adminDid = OUR_GROUP_DID))
        database.groupMemberDao().insertMember(GroupMemberEntity("g1", MEMBER, "Member", isSelf = false, addedAt = 7_000L))

        assertEquals(listOf(7_000L), directory.allPeers().map { it.since })
    }

    @Test
    fun `a member is marked only where we are their group's admin and they are in it, and only the admin is told by us`() = runTest {
        val members = database.groupMemberDao()
        members.insertMember(GroupMemberEntity("g1", OUR_GROUP_DID, "Me", isSelf = true, addedAt = 1L, adminDid = OUR_GROUP_DID))
        members.insertMember(GroupMemberEntity("g1", MEMBER, "Member", isSelf = false, addedAt = 2L))
        members.insertMember(GroupMemberEntity("g1", "did:key:zGone", "Gone", isSelf = false, addedAt = 3L, leftAt = 4L, leftReason = "LEFT"))
        members.insertMember(GroupMemberEntity("g2", "did:key:zOurSecond", "Me", isSelf = true, addedAt = 1L, adminDid = "did:key:zAdmin"))
        members.insertMember(GroupMemberEntity("g2", "did:key:zAdmin", "Admin", isSelf = false, addedAt = 2L))

        directory.namesUsAdmin(OUR_GROUP_DID, MEMBER)
        directory.namesUsAdmin(OUR_GROUP_DID, "did:key:zGone")
        directory.namesUsAdmin(OUR_GROUP_DID, "did:key:zAdmin")
        directory.namesUsAdmin("did:key:zOurSecond", "did:key:zAdmin")

        assertEquals(OUR_GROUP_DID, members.getMember("g1", MEMBER)?.adminDid)
        assertEquals(null, members.getMember("g1", "did:key:zGone")?.adminDid)
        assertEquals("another group's member, and a group whose admin we are not", null, members.getMember("g2", "did:key:zAdmin")?.adminDid)
        assertEquals(true, directory.recordsAsAdmin("did:key:zOurSecond", "did:key:zAdmin"))
        assertEquals(false, directory.recordsAsAdmin(OUR_GROUP_DID, MEMBER))
        assertEquals(false, directory.recordsAsAdmin(OUR, "did:key:zAdmin"))
    }

    @Test
    fun `the main device is told of a member's first mark, and only of that one`() = runTest {
        val members = database.groupMemberDao()
        members.insertMember(GroupMemberEntity("g1", OUR_GROUP_DID, "Me", isSelf = true, addedAt = 1L, adminDid = OUR_GROUP_DID))
        members.insertMember(GroupMemberEntity("g1", MEMBER, "Member", isSelf = false, addedAt = 2L))

        directory.namesUsAdmin(OUR_GROUP_DID, MEMBER)
        directory.namesUsAdmin(OUR_GROUP_DID, MEMBER)

        verifyBlocking(groupCatchUp) { marked(OUR_GROUP_DID, MEMBER) }
        verifyNoMoreInteractions(groupCatchUp)
    }

    @Test
    fun `a listed device of a known contact is a known peer, a retired or unlisted one is not`() = runTest {
        direct("c1", "did:key:zPeer1", lastActivity = 9_000L, oldestMessage = 1_000L)
        database.deviceDao().putDevice(DeviceEntity("did:key:zLinked", "did:key:zPeer1", ByteArray(32), retiredAt = null))
        database.deviceDao().putDevice(DeviceEntity("did:key:zGone", "did:key:zPeer1", ByteArray(32), retiredAt = 5L))

        assertEquals(true, directory.isKnownPeer(OUR, "did:key:zLinked"))
        assertEquals(false, directory.isKnownPeer(OUR, "did:key:zGone"))
        assertEquals(false, directory.isKnownPeer(OUR, "did:key:zUnlisted"))
        assertEquals(listOf("did:key:zGone"), listOf("did:key:zLinked", "did:key:zGone", "did:key:zUnlisted").filter { directory.isRetired(it) })
    }

    @Test
    fun `a spent spare owes a new one to the root and records it`() = runTest {
        direct("c1", "did:key:zPeer1", lastActivity = 9_000L, oldestMessage = null)
        val bundle = PeerBundle(ByteArray(32), ByteArray(32) { 7 }, ByteArray(PeerBundle.KEM_BYTES), 1)
        database.deviceDao().putDevice(DeviceEntity("did:key:zLinked", "did:key:zPeer1", ByteArray(32)))
        database.deviceDao().putSpareOut(SpareOutEntity(OUR, "did:key:zPeer1", "c1", ByteArray(32), sentAt = 1L))

        directory.spareConsumed(OUR, "did:key:zLinked", ByteArray(32)) { bundle }

        val owed = database.messageControlOutboxDao().getAll().single()
        assertEquals("SPARE", owed.kind)
        assertEquals("did:key:zPeer1", owed.recipientDid)
        assertEquals(7, database.deviceDao().getSpareOut(OUR, "did:key:zPeer1")!!.otk[0].toInt())
    }

    @Test
    fun `a pre-key message on another one-time key leaves the parked spare as it is`() = runTest {
        direct("c1", "did:key:zPeer1", lastActivity = 9_000L, oldestMessage = null)
        database.deviceDao().putSpareOut(SpareOutEntity(OUR, "did:key:zPeer1", "c1", ByteArray(32), sentAt = 1L))

        directory.spareConsumed(OUR, "did:key:zPeer1", ByteArray(32) { 9 }) { error("no bundle is minted") }

        assertEquals(emptyList<Any>(), database.messageControlOutboxDao().getAll())
    }

    @Test
    fun `a member who is back is answered by the main device alone, under its root`() = runTest {
        database.deviceDao().putDevice(DeviceEntity("did:key:zTablet", MEMBER, ByteArray(32)))
        directory.peerIsBack(OUR_GROUP_DID, "did:key:zTablet", 5L)

        database.deviceDao().putOwnDevice(OwnDeviceEntity("d1", "Phone", "android", main = true, linkOurDid = "did:peer:l1", linkPeerDid = "did:peer:l2"))
        directory.peerIsBack(OUR_GROUP_DID, MEMBER, 6L)

        verifyBlocking(groupCatchUp) { heard(OUR_GROUP_DID, MEMBER, 5L) }
        verifyNoMoreInteractions(groupCatchUp)
    }

    @Test
    fun `an own device and our own root are a known pair, a foreign root and our own are not`() = runTest {
        database.deviceDao().putDevice(DeviceEntity("did:key:zMine", "did:key:zRoot", null, thisDevice = true))

        assertEquals(true, directory.isKnownPeer("did:key:zRoot", "did:key:zRoot"))
        assertEquals(false, directory.isKnownPeer("did:key:zRoot", "did:key:zStranger"))
    }

    @Test
    fun `on the main device, which has no device row, our own root pairs with itself once it holds its signed list`() = runTest {
        assertEquals(false, directory.isKnownPeer("did:key:zRoot", "did:key:zRoot"))

        database.deviceDao().putList(DeviceListEntity("did:key:zRoot", own = true, version = 1, tag = "t", blob = ByteArray(1)))

        assertEquals(true, directory.isKnownPeer("did:key:zRoot", "did:key:zRoot"))
        assertEquals(false, directory.isKnownPeer("did:key:zRoot", "did:key:zStranger"))
    }

    @Test
    fun `a pre-key message with no spare parked for its root owes nothing`() = runTest {
        directory.spareConsumed(OUR, "did:key:zPeer1", ByteArray(32)) { error("no bundle is minted") }

        assertEquals(emptyList<Any>(), database.messageControlOutboxDao().getAll())
    }

    @Test
    fun `the first session with a root parks one spare with it, quiet, and a second parks none`() = runTest {
        direct("c1", "did:key:zPeer1", lastActivity = 9_000L, oldestMessage = null)
        val bundle = PeerBundle(ByteArray(32), ByteArray(32) { 7 }, ByteArray(PeerBundle.KEM_BYTES), 1)

        directory.parkSpare(OUR, "did:key:zPeer1") { bundle }
        directory.parkSpare(OUR, "did:key:zPeer1") { error("one spare is parked, not two") }

        val owed = database.messageControlOutboxDao().getAll().single()
        assertEquals("SPARE", owed.kind)
        assertEquals("did:key:zPeer1", owed.recipientDid)
        assertEquals("c1", database.deviceDao().getSpareOut(OUR, "did:key:zPeer1")!!.conversationId)
    }

    @Test
    fun `a spare is parked with a group member's root and never with a device or a stranger`() = runTest {
        database.conversationDao().insertConversation(
            ConversationMapper.toEntity(Conversation("g1", "Group", emptyList(), null, 0, false, 0L, 0L, ConversationType.GROUP, ConversationStatus.ACTIVE, null)),
        )
        database.groupMemberDao().insertMember(GroupMemberEntity("g1", OUR_GROUP_DID, "Me", isSelf = true, addedAt = 100L, adminDid = OUR_GROUP_DID))
        database.groupMemberDao().insertMember(GroupMemberEntity("g1", MEMBER, "Member", isSelf = false, addedAt = 7_000L))
        database.deviceDao().putDevice(DeviceEntity("did:key:zMemberPhone", MEMBER, ByteArray(32)))
        val bundle = PeerBundle(ByteArray(32), ByteArray(32) { 7 }, ByteArray(PeerBundle.KEM_BYTES), 1)

        directory.parkSpare(OUR_GROUP_DID, "did:key:zMemberPhone") { error("a device is parked nothing") }
        directory.parkSpare(OUR_GROUP_DID, "did:key:zStranger") { error("a stranger is parked nothing") }
        directory.parkSpare(OUR_GROUP_DID, MEMBER) { bundle }

        assertEquals(listOf(MEMBER), database.messageControlOutboxDao().getAll().map { it.recipientDid })
    }
}
