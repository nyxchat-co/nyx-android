package com.nyx.nyxchat.data.repository

import androidx.room.Room
import com.nyx.nyxchat.data.attachments.transfer.InlineTransactionRunner
import com.nyx.nyxchat.data.local.database.TestAppDatabase
import com.nyx.nyxchat.data.local.database.entity.ContactEntity
import com.nyx.nyxchat.data.local.database.entity.ControlOutboxKind
import com.nyx.nyxchat.data.local.database.entity.GroupMemberEntity
import com.nyx.nyxchat.data.local.database.mapper.ConversationMapper
import com.nyx.nyxchat.domain.control.ControlWire
import com.nyx.nyxchat.domain.control.ProfileCodec
import com.nyx.nyxchat.domain.control.ProfileName
import com.nyx.nyxchat.domain.control.SystemLine
import com.nyx.nyxchat.domain.control.SystemLineCodec
import com.nyx.nyxchat.domain.control.WireResult
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.model.DidCommTypes
import com.nyx.nyxchat.domain.model.MessageType
import com.nyx.nyxchat.domain.model.Participant
import com.nyx.nyxchat.domain.model.ParticipantRole
import com.nyx.nyxchat.domain.sync.SentSync
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.concurrent.Executor

/**
 * The send side of the names ([ControlOutboxRepositoryImpl]): who is owed our new display name,
 * the group's new name from its creator, the triggers that owe them again, and the frames the flush
 * builds, over a real in-memory database and a fake wire.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class ControlOutboxProfileTest {

    private companion object {
        const val DIRECT = "direct-1"
        const val BLOCKED = "direct-blocked"
        const val PENDING = "direct-pending"
        const val OWN_GROUP = "group-own"
        const val OTHER_GROUP = "group-other"
        const val WHISTLE = "whistle-1"
        const val NOTE = "note-1"
        const val OUR = "did:key:zOur"
        const val PEER = "did:key:zPeer"
        const val BLOCKED_PEER = "did:key:zBlocked"
        const val PENDING_PEER = "did:key:zPending"
        const val OWN_GROUP_DID = "did:key:zOurOwnGroup"
        const val OTHER_GROUP_DID = "did:key:zOurOtherGroup"
        const val MEMBER_A = "did:key:zMemberA"
        const val MEMBER_B = "did:key:zMemberB"
        const val OTHER_CREATOR = "did:key:zOtherCreator"
        const val NOW = 1_800_000_000_000L
    }

    private lateinit var database: TestAppDatabase
    private var now = NOW
    private val sync: SentSync = mock()
    private val sent = mutableListOf<Triple<JSONObject, String, String>>()
    private val wire = object : ControlWire {
        override suspend fun send(envelope: String, from: String, to: String, dial: Boolean): WireResult {
            sent += Triple(JSONObject(envelope), from, to)
            return WireResult.ACKED
        }
    }

    @Before
    fun setUp() = runTest {
        val direct = Executor { it.run() }
        database = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), TestAppDatabase::class.java)
            .allowMainThreadQueries()
            .setQueryExecutor(direct)
            .setTransactionExecutor(direct)
            .build()
        val conversations = database.conversationDao()
        conversations.insertConversation(entity(DIRECT, ConversationType.DIRECT, participants = listOf(participant(PEER, false), participant(OUR, true))))
        conversations.insertConversation(entity(BLOCKED, ConversationType.DIRECT, blocked = true, participants = listOf(participant(BLOCKED_PEER, false), participant(OUR, true))))
        conversations.insertConversation(entity(PENDING, ConversationType.DIRECT, ConversationStatus.PENDING, participants = listOf(participant(PENDING_PEER, false), participant(OUR, true))))
        conversations.insertConversation(entity(OWN_GROUP, ConversationType.GROUP, name = "Family", participants = listOf(participant(OWN_GROUP_DID, true), participant(MEMBER_A, false), participant(MEMBER_B, false))))
        conversations.insertConversation(entity(OTHER_GROUP, ConversationType.GROUP, name = "Work", participants = listOf(participant(OTHER_GROUP_DID, true), participant(OTHER_CREATOR, false))))
        conversations.insertConversation(entity(WHISTLE, ConversationType.WHISTLE, participants = listOf(participant("did:org", false), participant(OUR, true))))
        conversations.insertConversation(entity(NOTE, ConversationType.NOTE_TO_SELF, participants = listOf(participant("note-to-self-me", true))))
        for ((group, did, self, admin) in listOf(
            Member(OWN_GROUP, OWN_GROUP_DID, true, OWN_GROUP_DID),
            Member(OWN_GROUP, MEMBER_A, false, null),
            Member(OWN_GROUP, MEMBER_B, false, null),
            Member(OTHER_GROUP, OTHER_GROUP_DID, true, OTHER_CREATOR),
            Member(OTHER_GROUP, OTHER_CREATOR, false, null),
        )) {
            database.groupMemberDao().insertMember(GroupMemberEntity(group, did, "Old", isSelf = self, addedAt = 0, adminDid = admin))
        }
        database.contactDao().insertContact(ContactEntity(DIRECT, "Peer", PEER))
        database.accountDao().setDisplayName("Old")
    }

    @After
    fun tearDown() {
        database.close()
    }

    private data class Member(val group: String, val did: String, val self: Boolean, val admin: String?)

    private fun participant(id: String, self: Boolean) = Participant(id, "Old", null, ParticipantRole.MEMBER, 0L, self)

    private fun entity(
        id: String,
        type: ConversationType,
        status: ConversationStatus = ConversationStatus.ACTIVE,
        blocked: Boolean = false,
        name: String? = null,
        participants: List<Participant> = emptyList(),
    ) = ConversationMapper.toEntity(Conversation(id, name, participants, null, 0, false, 0, 0, type, status, null, blocked = blocked))

    private fun repository() = ControlOutboxRepositoryImpl(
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
        scope,
        sync = dagger.Lazy { sync },
        removePacked = {},
    ) { now }

    private val scope = TestScope(UnconfinedTestDispatcher())

    /** A flush behind a frame to every recipient with something owed: the quiet rows go too. */
    private suspend fun flushOut() {
        repo.flush()
        database.messageControlOutboxDao().getAll().map { it.recipientDid }.distinct().forEach(repo::releaseBehind)
    }

    private val repo by lazy { repository() }

    private suspend fun owed(kind: ControlOutboxKind) = database.messageControlOutboxDao().getAll().filter { it.kind == kind.name }.map { it.conversationId to it.recipientDid }.toSet()

    private suspend fun setNameRev(rev: Long) = database.accountDao().setNameRev(rev)

    private suspend fun setGroupNameRev(groupId: String, rev: Long) = database.conversationDao().setNameRev(groupId, rev)

    private suspend fun lines(conversationId: String) = database.messageDao().getMessagesForConversation(conversationId).first()
        .filter { it.type == MessageType.SYSTEM.name }.map { SystemLineCodec.decode(it.content) }

    @Test
    fun `a rename owes every active unblocked direct peer and every group member, and nobody else`() = runTest {
        assertTrue(repo.setDisplayName("Ana"))

        assertEquals(
            setOf(DIRECT to PEER, OWN_GROUP to MEMBER_A, OWN_GROUP to MEMBER_B, OTHER_GROUP to OTHER_CREATOR),
            owed(ControlOutboxKind.PROFILE_NAME),
        )
        val account = database.accountDao().get()!!
        assertEquals("Ana", account.displayName)
        assertEquals(NOW, account.nameRev)
        assertEquals(listOf("Ana", "Ana"), listOf(OWN_GROUP, OTHER_GROUP).map { database.groupMemberDao().getSelfMember(it)!!.displayName })
        assertEquals("a roster built from the member rows carries the new name", "Ana", database.groupMemberDao().getMembersForGroupSnapshot(OWN_GROUP).single { it.isSelf }.displayName)
        assertEquals("Ana", ConversationMapper.toDomainModel(database.conversationDao().getConversationById(OWN_GROUP)!!).participants.single { it.isCurrentUser }.displayName)
        assertEquals("Old", database.groupMemberDao().getMember(OWN_GROUP, MEMBER_A)!!.displayName)
    }

    @Test
    fun `a rename taken from another device of ours writes what a rename here writes, and owes no peer`() = runTest {
        assertTrue(repo.takeDisplayName("Ana", NOW + 5))

        assertTrue(owed(ControlOutboxKind.PROFILE_NAME).isEmpty())
        assertEquals("Ana" to NOW + 5, database.accountDao().get()!!.let { it.displayName to it.nameRev })
        assertEquals("a roster built from the member rows carries the new name", "Ana", database.groupMemberDao().getMembersForGroupSnapshot(OWN_GROUP).single { it.isSelf }.displayName)
        assertEquals("Ana", ConversationMapper.toDomainModel(database.conversationDao().getConversationById(OWN_GROUP)!!).participants.single { it.isCurrentUser }.displayName)

        assertFalse("one older than ours is left", repo.takeDisplayName("Bea", NOW + 4))
        assertEquals("Ana", database.accountDao().get()!!.displayName)
        assertTrue("one from an app that names no revision is taken, and ours stays", repo.takeDisplayName("Cec", null))
        assertEquals("Cec" to NOW + 5, database.accountDao().get()!!.let { it.displayName to it.nameRev })
    }

    @Test
    fun `a picture taken from another device of ours is stored with its revision or the higher one held, and owes no peer`() = runTest {
        repo.takeAvatar(byteArrayOf(1), NOW + 5)
        repo.takeAvatar(byteArrayOf(2), NOW + 4)

        assertArrayEquals(byteArrayOf(2), database.avatarDao().own())
        assertEquals(NOW + 5, database.accountDao().get()!!.avatarRev)
        repo.takeAvatar(null, NOW + 6)
        assertNull(database.avatarDao().own())
        assertTrue(owed(ControlOutboxKind.PROFILE_AVATAR).isEmpty())
    }

    @Test
    fun `a name already held changes nothing, and a revision stored past our clock is not built on`() = runTest {
        assertTrue(repo.setDisplayName("Old"))
        assertEquals(0L, database.accountDao().get()!!.nameRev)
        assertTrue(owed(ControlOutboxKind.PROFILE_NAME).isEmpty())

        setNameRev(ProfileCodec.MAX_REV)
        assertTrue(repo.setDisplayName("Ana"))

        assertEquals(NOW, database.accountDao().get()!!.nameRev)
    }

    @Test
    fun `two renames while a peer was away send it one frame with the last name, from our DID in each chat`() = runTest {
        repo.setDisplayName("Ana")
        now += 1
        repo.setDisplayName("Anna")

        flushOut()

        val toPeer = sent.filter { it.third == PEER }
        assertEquals(1, toPeer.size)
        assertEquals(DidCommTypes.PROFILE, toPeer.single().first.getString("type"))
        assertEquals(OUR, toPeer.single().second)
        assertEquals(ProfileName(NOW + 1, "Anna"), ProfileCodec.parseProfile(toPeer.single().first.getJSONObject("body"))!!.name)
        assertEquals(OWN_GROUP_DID, sent.single { it.third == MEMBER_A }.second)
        assertEquals(OTHER_GROUP_DID, sent.single { it.third == OTHER_CREATOR }.second)
        assertTrue(owed(ControlOutboxKind.PROFILE_NAME).isEmpty())
    }

    @Test
    fun `a chat blocked after the rename is not sent the frame`() = runTest {
        repo.setDisplayName("Ana")
        database.conversationDao().setBlocked(DIRECT, true)

        flushOut()

        assertEquals(setOf(MEMBER_A, MEMBER_B, OTHER_CREATOR), sent.map { it.third }.toSet())
        assertTrue(owed(ControlOutboxKind.PROFILE_NAME).isEmpty())
    }

    @Test
    fun `the creator renames the group with a line and a frame for every other member`() = runTest {
        assertTrue(repo.renameGroup(OWN_GROUP, "  Home  "))

        val stored = database.conversationDao().getConversationById(OWN_GROUP)!!
        assertEquals("Home", stored.displayName)
        assertEquals(NOW, stored.nameRev)
        assertEquals(listOf<SystemLine?>(SystemLine.GroupRenamed(OWN_GROUP_DID, "Home")), lines(OWN_GROUP))
        assertEquals(setOf(OWN_GROUP to MEMBER_A, OWN_GROUP to MEMBER_B), owed(ControlOutboxKind.GROUP_NAME))

        flushOut()

        val frame = sent.first { it.third == MEMBER_A }
        assertEquals(DidCommTypes.GROUP_INFO, frame.first.getString("type"))
        assertEquals(OWN_GROUP_DID, frame.second)
        val read = ProfileCodec.parseGroupInfo(frame.first.getJSONObject("body"))!!
        assertEquals(OWN_GROUP, read.groupId)
        assertEquals(ProfileName(NOW, "Home"), read.name)
    }

    @Test
    fun `our other devices are told of a group's new name and picture once each, however many members got them`() = runTest {
        repo.renameGroup(OWN_GROUP, "Home")
        repo.setGroupAvatar(OWN_GROUP, byteArrayOf(1))
        flushOut()
        verify(sync, times(2)).sent(eq(OWN_GROUP), any(), any(), anyOrNull())

        now += 1
        repo.renameGroup(OWN_GROUP, "Family")
        flushOut()
        val told = argumentCaptor<String>()
        verify(sync, times(3)).sent(eq(OWN_GROUP), told.capture(), any(), anyOrNull())
        assertEquals("Family", ProfileCodec.parseGroupInfo(JSONObject(told.lastValue).getJSONObject("body"))!!.name!!.value)
    }

    @Test
    fun `renaming is refused for a group we did not create, a blank name, the same name and a chat that is not a group`() = runTest {
        val refused = listOf(OTHER_GROUP to "Home", OWN_GROUP to "  ‮ ", OWN_GROUP to "Family", DIRECT to "Home", "missing" to "Home")

        for ((id, name) in refused) assertFalse("$id $name", repo.renameGroup(id, name))

        assertEquals("Work", database.conversationDao().getConversationById(OTHER_GROUP)!!.displayName)
        assertTrue(owed(ControlOutboxKind.GROUP_NAME).isEmpty())
    }

    @Test
    fun `the group name frame is dropped once we no longer hold the group as its creator`() = runTest {
        repo.renameGroup(OWN_GROUP, "Home")
        database.groupMemberDao().deleteMemberByDid(OWN_GROUP, OWN_GROUP_DID)
        database.groupMemberDao().insertMember(GroupMemberEntity(OWN_GROUP, OWN_GROUP_DID, "Old", isSelf = true, addedAt = 0, adminDid = OTHER_CREATOR))

        flushOut()

        assertTrue(sent.isEmpty())
        assertTrue(owed(ControlOutboxKind.GROUP_NAME).isEmpty())
    }

    @Test
    fun `a direct chat that goes active or is unblocked owes our name only after we have changed it`() = runTest {
        repo.owePeerProfile(DIRECT, handshake = false)
        assertTrue(owed(ControlOutboxKind.PROFILE_NAME).isEmpty())

        setNameRev(5)
        for (chat in listOf(DIRECT, BLOCKED, PENDING, OWN_GROUP, WHISTLE, NOTE, "missing")) repo.owePeerProfile(chat, handshake = false)

        assertEquals(setOf(DIRECT to PEER), owed(ControlOutboxKind.PROFILE_NAME))
    }

    @Test
    fun `a peer whose ratchet was reset is owed our name in each chat and group we share, and the group's name by its creator`() = runTest {
        setNameRev(5)
        setGroupNameRev(OWN_GROUP, 3)
        setGroupNameRev(OTHER_GROUP, 3)

        repo.owePeerProfile(OUR, PEER)
        repo.owePeerProfile(OWN_GROUP_DID, MEMBER_A)
        repo.owePeerProfile(OTHER_GROUP_DID, OTHER_CREATOR)
        repo.owePeerProfile(OUR, MEMBER_B)
        repo.owePeerProfile(OUR, BLOCKED_PEER)

        assertEquals(setOf(DIRECT to PEER, OWN_GROUP to MEMBER_A, OTHER_GROUP to OTHER_CREATOR), owed(ControlOutboxKind.PROFILE_NAME))
        assertEquals(setOf(OWN_GROUP to MEMBER_A), owed(ControlOutboxKind.GROUP_NAME))
    }

    @Test
    fun `a member a roster added is owed the group's name only by the creator of a group that was ever renamed`() = runTest {
        repo.oweGroupInfo(OWN_GROUP, listOf(MEMBER_A))
        setGroupNameRev(OWN_GROUP, 3)
        setGroupNameRev(OTHER_GROUP, 3)
        assertTrue(owed(ControlOutboxKind.GROUP_NAME).isEmpty())

        repo.oweGroupInfo(OWN_GROUP, listOf(MEMBER_A, MEMBER_B))
        repo.oweGroupInfo(OTHER_GROUP, listOf(OTHER_CREATOR))

        assertEquals(setOf(OWN_GROUP to MEMBER_A, OWN_GROUP to MEMBER_B), owed(ControlOutboxKind.GROUP_NAME))
    }
}
