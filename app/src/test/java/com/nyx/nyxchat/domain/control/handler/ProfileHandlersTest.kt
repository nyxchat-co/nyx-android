package com.nyx.nyxchat.domain.control.handler

import androidx.room.Room
import com.nyx.nyxchat.data.attachments.transfer.InlineTransactionRunner
import com.nyx.nyxchat.data.local.database.TestAppDatabase
import com.nyx.nyxchat.data.local.database.entity.ContactEntity
import com.nyx.nyxchat.data.local.database.entity.ContactPictureEntity
import com.nyx.nyxchat.data.local.database.entity.GroupMemberEntity
import com.nyx.nyxchat.data.local.database.mapper.ConversationMapper
import com.nyx.nyxchat.data.repository.MessageControlRepositoryImpl
import com.nyx.nyxchat.domain.control.ControlFrameSender
import com.nyx.nyxchat.domain.control.InboundSync
import com.nyx.nyxchat.domain.control.SystemLine
import com.nyx.nyxchat.domain.control.SystemLineCodec
import com.nyx.nyxchat.domain.group.PendingGroupFrameBuffer
import com.nyx.nyxchat.domain.model.AvatarRef
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.model.DidCommTypes
import com.nyx.nyxchat.domain.model.MessageType
import com.nyx.nyxchat.domain.model.Participant
import com.nyx.nyxchat.domain.model.ParticipantRole
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.Base64
import java.util.concurrent.Executor

/**
 * The `profile` and `group-info` handlers over a real in-memory database, each given a frame the
 * way the ratchet pipeline hands it over. One table of cases per handler: what a newer, an equal
 * and a lower revision do, who may send it, and what a sender no chat takes it from changes.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class ProfileHandlersTest {

    private companion object {
        const val DIRECT = "direct-1"
        const val GROUP = "group-1"
        const val PEER = "did:key:zPeer"
        const val OUR = "did:key:zOur"
        const val OUR_GROUP_DID = "did:key:zOurGroup"
        const val CREATOR = "did:key:zCreator"
        const val MEMBER = "did:key:zMember"
        const val NOW = 1_800_000_000_000L
    }

    private lateinit var database: TestAppDatabase
    private val sender: ControlFrameSender = mock()
    private val pendingFrames: PendingGroupFrameBuffer = mock()

    @Before
    fun setUp() = runTest {
        val direct = Executor { it.run() }
        database = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), TestAppDatabase::class.java)
            .allowMainThreadQueries()
            .setQueryExecutor(direct)
            .setTransactionExecutor(direct)
            .build()
        database.conversationDao().insertConversation(
            entity(DIRECT, ConversationType.DIRECT, null, listOf(participant(OUR, "Me", true), participant(PEER, "Peer", false))),
        )
        database.contactDao().insertContact(ContactEntity(id = DIRECT, displayName = "Peer", did = PEER, nickname = "Mum"))
        database.conversationDao().insertConversation(
            entity(GROUP, ConversationType.GROUP, "Old name", listOf(participant(OUR_GROUP_DID, "Me", true), participant(CREATOR, "Creator", false), participant(MEMBER, "Member", false))),
        )
        for ((did, name) in listOf(OUR_GROUP_DID to "Me", CREATOR to "Creator", MEMBER to "Member")) {
            database.groupMemberDao().insertMember(GroupMemberEntity(GROUP, did, name, isSelf = did == OUR_GROUP_DID, addedAt = 0, adminDid = if (did == OUR_GROUP_DID) CREATOR else null))
        }
        resolve(PEER, DIRECT, OUR)
        resolve(CREATOR, GROUP, OUR_GROUP_DID)
        resolve(MEMBER, GROUP, OUR_GROUP_DID)
    }

    @After
    fun tearDown() {
        database.close()
    }

    private fun participant(id: String, name: String, self: Boolean) = Participant(id, name, null, ParticipantRole.MEMBER, 0L, self)

    private fun entity(id: String, type: ConversationType, name: String?, participants: List<Participant>) = ConversationMapper.toEntity(
        Conversation(id, name, participants, null, 0, false, 0, 0, type, ConversationStatus.ACTIVE, null),
    )

    private suspend fun resolve(from: String, conversationId: String, ourDid: String) {
        val conversation = ConversationMapper.toDomainModel(database.conversationDao().getConversationById(conversationId)!!)
        whenever(sender.resolve(from)).thenReturn(ControlFrameSender.Resolved(conversation, ourDid))
    }

    private val repository get() = MessageControlRepositoryImpl(database.messageDao(), database.conversationDao(), database.contactDao(), database.groupMemberDao(), database.avatarDao(), InlineTransactionRunner) { NOW }

    private fun frame(type: String, body: JSONObject, from: String) = JSONObject().put("id", "frame-1").put("type", type).put("from", from).put("body", body).toString()

    private fun nameBody(rev: Long, value: String, groupId: String? = null) = JSONObject().put("name", JSONObject().put("rev", rev).put("value", value)).also { if (groupId != null) it.put("group_id", groupId) }

    private suspend fun lines(conversationId: String) = database.messageDao().getMessagesForConversation(conversationId).first()
        .filter { it.type == MessageType.SYSTEM.name }.map { SystemLineCodec.decode(it.content) }

    private suspend fun peerName() = ConversationMapper.toDomainModel(database.conversationDao().getConversationById(DIRECT)!!).participants.single { !it.isCurrentUser }.displayName

    private suspend fun memberName(did: String) = database.groupMemberDao().getMember(GROUP, did)!!.displayName

    private suspend fun groupName() = database.conversationDao().getConversationById(GROUP)!!.displayName

    private suspend fun peerProfile(rev: Long, value: String, from: String = PEER) = IncomingProfileHandler(sender, repository).handleMessage(frame(DidCommTypes.PROFILE, nameBody(rev, value), from))

    private suspend fun groupInfo(rev: Long, value: String, from: String = CREATOR, groupId: String = GROUP) = IncomingGroupInfoHandler(sender, repository, pendingFrames).handleMessage(frame(DidCommTypes.GROUP_INFO, nameBody(rev, value, groupId), from))

    @Test
    fun `profile in a direct chat renames the contact once and leaves the nickname`() = runTest {
        peerProfile(5, "Ana")
        peerProfile(5, "Ana")

        assertEquals("Ana", peerName())
        assertEquals("Ana", database.contactDao().getContactByDid(PEER)!!.displayName)
        assertEquals("Mum", database.contactDao().getContactByDid(PEER)!!.nickname)
        assertEquals(5L, database.conversationDao().getConversationById(DIRECT)!!.nameRev)
        assertEquals(listOf<SystemLine?>(SystemLine.NameChanged(PEER, "Peer", "Ana")), lines(DIRECT))
    }

    @Test
    fun `profile in a direct chat only moves forward`() = runTest {
        database.conversationDao().setNameRev(DIRECT, 5)
        // Revision, name sent, name held after, lines drawn so far
        val cases = listOf(
            Case(4, "Lower", "Peer", 0),
            Case(5, "Equal", "Peer", 0),
            Case(6, "Higher", "Higher", 1),
            Case(7, "Higher", "Higher", 1),
        )

        for (case in cases) {
            peerProfile(case.rev, case.sent)

            assertEquals("rev ${case.rev}", case.held, peerName())
            assertEquals("rev ${case.rev}", case.lines, lines(DIRECT).size)
        }
        assertEquals(7L, database.conversationDao().getConversationById(DIRECT)!!.nameRev)
    }

    @Test
    fun `profile in a group renames the member in the table and the participants and draws no line`() = runTest {
        peerProfile(5, "Mia", from = MEMBER)
        peerProfile(4, "Stale", from = MEMBER)

        assertEquals("Mia", memberName(MEMBER))
        assertEquals(5L, database.groupMemberDao().getMember(GROUP, MEMBER)!!.nameRev)
        assertEquals("Mia", ConversationMapper.toDomainModel(database.conversationDao().getConversationById(GROUP)!!).participants.single { it.userId == MEMBER }.displayName)
        assertEquals("Creator", memberName(CREATOR))
        assertTrue(lines(GROUP).isEmpty())
    }

    @Test
    fun `profile from a sender no chat takes it from, or with a name that does not read, changes nothing`() = runTest {
        whenever(sender.resolve("did:key:zStranger")).thenReturn(null)

        peerProfile(5, "Ana", from = "did:key:zStranger")
        peerProfile(5, "   ")
        IncomingProfileHandler(sender, repository).handleMessage(frame(DidCommTypes.PROFILE, JSONObject().put("name", "Ana"), PEER))

        assertEquals("Peer", peerName())
        assertEquals(0L, database.conversationDao().getConversationById(DIRECT)!!.nameRev)
        assertTrue(lines(DIRECT).isEmpty())
    }

    @Test
    fun `group-info renames the group only from its creator, for its own id and above the stored revision`() = runTest {
        // Sender, group id named, revision, name sent, name held after
        val cases = listOf(
            GroupCase(MEMBER, GROUP, 5, "Family", "Old name"),
            GroupCase(CREATOR, "another-group", 5, "Family", "Old name"),
            GroupCase(CREATOR, GROUP, 5, "Family", "Family"),
            GroupCase(CREATOR, GROUP, 5, "Replay", "Family"),
            GroupCase(CREATOR, GROUP, 4, "Stale", "Family"),
            GroupCase(CREATOR, GROUP, 6, "Home", "Home"),
        )

        for (case in cases) {
            groupInfo(case.rev, case.sent, case.from, case.groupId)

            assertEquals("${case.sent} at rev ${case.rev}", case.held, groupName())
        }
        assertEquals(6L, database.conversationDao().getConversationById(GROUP)!!.nameRev)
        assertEquals(listOf<SystemLine?>(SystemLine.GroupRenamed(CREATOR, "Family"), SystemLine.GroupRenamed(CREATOR, "Home")), lines(GROUP))
    }

    @Test
    fun `group-info is kept while the creator is not recorded and applies when handed back`() = runTest {
        database.groupMemberDao().deleteMemberByDid(GROUP, OUR_GROUP_DID)
        database.groupMemberDao().insertMember(GroupMemberEntity(GROUP, OUR_GROUP_DID, "Me", isSelf = true, addedAt = 0))
        val kept = frame(DidCommTypes.GROUP_INFO, nameBody(5, "Family", GROUP), CREATOR)

        groupInfo(5, "Family")

        assertEquals("Old name", groupName())
        assertTrue(lines(GROUP).isEmpty())
        verify(pendingFrames).hold(any(), eq(CREATOR), eq("frame-1"))

        database.groupMemberDao().fillAdminDid(GROUP, CREATOR)
        IncomingGroupInfoHandler(sender, repository, pendingFrames).handleMessage(kept)

        assertEquals("Family", groupName())
        assertEquals(listOf<SystemLine?>(SystemLine.GroupRenamed(CREATOR, "Family")), lines(GROUP))
    }

    @Test
    fun `a group-info of our own other device renames a group we created, forward only, and no other group`() = runTest {
        suspend fun own(rev: Long, value: String) = IncomingGroupInfoHandler(sender, repository, pendingFrames)
            .handleMessage(InboundSync.mark(JSONObject(frame(DidCommTypes.GROUP_INFO, nameBody(rev, value, GROUP), OUR_GROUP_DID)), GROUP).toString())

        val group = ConversationMapper.toDomainModel(database.conversationDao().getConversationById(GROUP)!!)
        whenever(sender.resolveOwn(OUR_GROUP_DID, GROUP)).thenReturn(ControlFrameSender.Resolved(group, OUR_GROUP_DID))

        own(5, "Not ours")
        assertEquals("Old name", groupName())

        database.groupMemberDao().deleteMemberByDid(GROUP, OUR_GROUP_DID)
        database.groupMemberDao().insertMember(GroupMemberEntity(GROUP, OUR_GROUP_DID, "Me", isSelf = true, addedAt = 0, adminDid = OUR_GROUP_DID))
        own(5, "Family")
        own(4, "Older")

        assertEquals("Family", groupName())
        verifyNoInteractions(pendingFrames)
    }

    private fun avatarBody(rev: Long, jpeg: ByteArray?, name: JSONObject? = null, groupId: String? = null) = JSONObject()
        .put("avatar", JSONObject().put("rev", rev).also { if (jpeg != null) it.put("jpeg", Base64.getEncoder().encodeToString(jpeg)) })
        .also { body ->
            name?.let { body.put("name", it) }
            groupId?.let { body.put("group_id", it) }
        }

    private suspend fun peerAvatar(body: JSONObject, from: String = PEER) = IncomingProfileHandler(sender, repository).handleMessage(frame(DidCommTypes.PROFILE, body, from))

    private suspend fun groupAvatar(body: JSONObject, from: String = CREATOR) = IncomingGroupInfoHandler(sender, repository, pendingFrames).handleMessage(frame(DidCommTypes.GROUP_INFO, body, from))

    private suspend fun held(conversationId: String) = database.avatarDao().of(conversationId)?.toList()

    @Test
    fun `a picture the contact sends while the user's own for them is set is kept underneath, and shows once that is removed`() = runTest {
        database.contactPictureDao().put(ContactPictureEntity(DIRECT, picture(9), rev = 100))

        peerAvatar(avatarBody(5, picture(1)))

        suspend fun shown() = ConversationMapper.toDomainModel(database.conversationDao().getConversationById(DIRECT)!!, local = database.conversationDao().localOf(DIRECT)).avatarRef
        assertEquals(picture(1).toList(), held(DIRECT))
        assertEquals(AvatarRef(DIRECT, 100, local = true), shown())

        database.contactPictureDao().delete(DIRECT)
        assertEquals(AvatarRef(DIRECT, 5), shown())
    }

    @Test
    fun `a picture in a direct chat is adopted, replaced and removed, newest revision only`() = runTest {
        // Revision, picture sent (null for a removal), picture held after
        val cases = listOf(
            Triple(5L, picture(1), picture(1)),
            Triple(5L, picture(2), picture(1)),
            Triple(4L, picture(3), picture(1)),
            Triple(6L, picture(4), picture(4)),
            Triple(7L, null, null),
        )

        for ((rev, sent, expected) in cases) {
            peerAvatar(avatarBody(rev, sent))

            assertEquals("rev $rev", expected?.toList(), held(DIRECT))
        }
        val chat = database.conversationDao().getConversationById(DIRECT)!!
        assertEquals(7L, chat.avatarRev)
        assertEquals(false, chat.hasAvatar)
    }

    @Test
    fun `a picture from a group DID or an unknown sender is not read`() = runTest {
        peerAvatar(avatarBody(5, picture(1)), from = MEMBER)
        peerAvatar(avatarBody(5, picture(1)), from = "did:key:zStranger")

        assertEquals(null, held(GROUP))
        assertEquals(null, held(DIRECT))
        assertEquals(0L, database.conversationDao().getConversationById(GROUP)!!.avatarRev)
    }

    @Test
    fun `a bad picture beside a good name keeps the name`() = runTest {
        val body = JSONObject().put("name", JSONObject().put("rev", 5).put("value", "Ana")).put("avatar", JSONObject().put("rev", 5).put("jpeg", "not base64 !!"))

        peerAvatar(body)

        assertEquals("Ana", peerName())
        assertEquals(null, held(DIRECT))
        assertEquals(0L, database.conversationDao().getConversationById(DIRECT)!!.avatarRev)
    }

    @Test
    fun `the creator's group picture is adopted with a line, and nobody else's`() = runTest {
        groupAvatar(avatarBody(5, picture(1), groupId = GROUP), from = MEMBER)
        assertEquals(null, held(GROUP))

        groupAvatar(avatarBody(5, picture(1), groupId = GROUP))
        groupAvatar(avatarBody(5, picture(2), groupId = GROUP))
        groupAvatar(avatarBody(6, null, groupId = GROUP))

        assertEquals(null, held(GROUP))
        assertEquals(6L, database.conversationDao().getConversationById(GROUP)!!.avatarRev)
        assertEquals(listOf<SystemLine?>(SystemLine.GroupPictureChanged(CREATOR), SystemLine.GroupPictureChanged(CREATOR)), lines(GROUP))
    }

    private fun picture(seed: Int) = byteArrayOf(-1, -40, -1, -32) + ByteArray(30) { (it + seed).toByte() }

    private class Case(val rev: Long, val sent: String, val held: String, val lines: Int)

    private class GroupCase(val from: String, val groupId: String, val rev: Long, val sent: String, val held: String)
}
