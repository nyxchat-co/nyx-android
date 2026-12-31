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
import com.nyx.nyxchat.domain.control.SystemLine
import com.nyx.nyxchat.domain.control.SystemLineCodec
import com.nyx.nyxchat.domain.control.WireResult
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.model.MessageType
import com.nyx.nyxchat.domain.model.Participant
import com.nyx.nyxchat.domain.model.ParticipantRole
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.concurrent.Executor
import kotlin.random.Random

/**
 * The send side of the pictures ([ControlOutboxRepositoryImpl]): who is owed our profile picture
 * and the group's picture, what hiding it from one contact sends, and the frames the flush builds,
 * over a real in-memory database and a fake wire.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class ControlOutboxPictureTest {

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

    private suspend fun lines(conversationId: String) = database.messageDao().getMessagesForConversation(conversationId).first()
        .filter { it.type == MessageType.SYSTEM.name }.map { SystemLineCodec.decode(it.content) }

    private val picture = byteArrayOf(-1, -40, -1, -32) + ByteArray(40) { it.toByte() }

    private suspend fun accountRev() = database.accountDao().get()!!.avatarRev

    @Test
    fun `a picture is owed to every active unblocked direct peer and to no group, whistle or note`() = runTest {
        assertTrue(repo.setAvatar(picture))

        assertEquals(setOf(DIRECT to PEER), owed(ControlOutboxKind.PROFILE_AVATAR))
        assertTrue(owed(ControlOutboxKind.GROUP_AVATAR).isEmpty())
        assertEquals(NOW, accountRev())
        assertTrue(picture.contentEquals(database.avatarDao().own()))
    }

    @Test
    fun `the same picture again, or removing none, changes nothing, and a revision stored past our clock is not built on`() = runTest {
        repo.setAvatar(picture)
        now += 1
        assertTrue(repo.setAvatar(picture.copyOf()))
        assertEquals(NOW, accountRev())

        database.avatarDao().deleteOwn()
        assertTrue(repo.setAvatar(null))
        assertEquals(NOW, accountRev())

        database.accountDao().setAvatarRev(ProfileCodec.MAX_REV)
        assertTrue(repo.setAvatar(picture))
        assertEquals(now, accountRev())
    }

    @Test
    fun `turning it off for one contact sends that contact a removal under a new revision and nobody else anything`() = runTest {
        repo.setAvatar(picture)
        flushOut()
        sent.clear()
        now += 10

        assertTrue(repo.setShareAvatar(DIRECT, false))
        flushOut()

        val frame = sent.single { it.third == PEER }
        val avatar = ProfileCodec.parseProfile(frame.first.getJSONObject("body"))!!.avatar!!
        assertEquals(NOW + 10, avatar.rev)
        assertEquals(null, avatar.jpeg)
        assertEquals(1, sent.size)

        repo.setShareAvatar(DIRECT, true)
        flushOut()
        assertTrue(picture.contentEquals(ProfileCodec.parseProfile(sent.last().first.getJSONObject("body"))!!.avatar!!.jpeg))
    }

    @Test
    fun `a contact the picture is hidden from is sent nothing when the picture changes later`() = runTest {
        repo.setAvatar(picture)
        repo.setShareAvatar(DIRECT, false)
        flushOut()
        sent.clear()
        now += 10

        assertTrue(repo.setAvatar(byteArrayOf(-1, -40, -1, -32, 9, 9)))
        flushOut()

        assertTrue(sent.isEmpty())
    }

    @Test
    fun `removing it sends removals`() = runTest {
        repo.setAvatar(picture)
        flushOut()
        sent.clear()
        now += 1

        repo.setAvatar(null)
        flushOut()

        assertEquals(null, ProfileCodec.parseProfile(sent.single().first.getJSONObject("body"))!!.avatar!!.jpeg)
        assertEquals(null, database.avatarDao().own())
    }

    @Test
    fun `a maximal picture frame between long did-peer addresses stays within 46000 bytes`() = runTest {
        // org.json writes "/" as "\/", so a picture whose base64 has slashes is the larger frame
        val maximal = byteArrayOf(-1, -40, -1, -32) + Random(7).nextBytes(ProfileCodec.MAX_AVATAR_BYTES - 4)
        val longDid = { tag: String -> "did:peer:2.Ez6LS$tag" + "x".repeat(700) }
        val conversations = database.conversationDao()
        conversations.insertConversation(entity("direct-long", ConversationType.DIRECT, participants = listOf(participant(longDid("a"), false), participant(longDid("b"), true))))
        repo.setAvatar(maximal)
        flushOut()

        val frame = sent.single { it.third == longDid("a") }
        assertTrue(frame.first.toString().contains("\\/"))
        assertTrue("${frame.first.toString().length}", frame.first.toString().length <= 46_000)
    }

    @Test
    fun `the creator sets the group picture with a line and a frame for every other member, and a member who is not the creator cannot`() = runTest {
        assertTrue(repo.setGroupAvatar(OWN_GROUP, picture))
        assertFalse(repo.setGroupAvatar(OTHER_GROUP, picture))
        assertFalse(repo.setGroupAvatar(OWN_GROUP, picture))

        assertEquals(setOf(OWN_GROUP to MEMBER_A, OWN_GROUP to MEMBER_B), owed(ControlOutboxKind.GROUP_AVATAR))
        assertEquals(listOf<SystemLine?>(SystemLine.GroupPictureChanged(OWN_GROUP_DID)), lines(OWN_GROUP))
        flushOut()
        val read = ProfileCodec.parseGroupInfo(sent.first { it.third == MEMBER_A }.first.getJSONObject("body"))!!
        assertEquals(OWN_GROUP, read.groupId)
        assertTrue(picture.contentEquals(read.avatar!!.jpeg))
    }

    @Test
    fun `triggers owe the picture again only once it was ever set, and a new member of our group is owed the group's`() = runTest {
        repo.owePeerProfile(DIRECT, handshake = false)
        assertTrue(owed(ControlOutboxKind.PROFILE_AVATAR).isEmpty())

        repo.setAvatar(picture)
        repo.setGroupAvatar(OWN_GROUP, picture)
        database.messageControlOutboxDao().getAll().forEach { database.messageControlOutboxDao().removeIfUnchanged(it.kind, it.conversationId, it.targetSenderDid, it.targetWireId, it.recipientDid, it.queuedAt) }
        repo.owePeerProfile(OUR, PEER)
        repo.owePeerProfile(OWN_GROUP_DID, MEMBER_A)
        repo.oweGroupInfo(OWN_GROUP, listOf(MEMBER_B))

        assertEquals(setOf(DIRECT to PEER), owed(ControlOutboxKind.PROFILE_AVATAR))
        assertEquals(setOf(OWN_GROUP to MEMBER_A, OWN_GROUP to MEMBER_B), owed(ControlOutboxKind.GROUP_AVATAR))
    }
}
