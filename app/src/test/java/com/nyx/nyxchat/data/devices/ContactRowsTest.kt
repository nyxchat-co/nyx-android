package com.nyx.nyxchat.data.devices

import androidx.room.Room
import com.nyx.nyxchat.data.backup.RoomBackupDatabase
import com.nyx.nyxchat.data.local.database.TestAppDatabase
import com.nyx.nyxchat.data.local.database.entity.ContactEntity
import com.nyx.nyxchat.data.local.database.entity.ConversationAvatarEntity
import com.nyx.nyxchat.data.local.database.entity.GroupMemberEntity
import com.nyx.nyxchat.data.local.database.entity.IncomingGroupInviteEntity
import com.nyx.nyxchat.data.local.database.mapper.ConversationMapper
import com.nyx.nyxchat.domain.invite.model.pendingDirectConversation
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.model.GroupInviteStatus
import com.nyx.nyxchat.domain.model.Participant
import com.nyx.nyxchat.domain.model.ParticipantRole
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.concurrent.Executor

/** A `contact` item (protocol 7.7): a chat made after linking, filed on the other device. */
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class ContactRowsTest {

    private val open = mutableListOf<TestAppDatabase>()

    @After
    fun tearDown() = open.forEach { it.close() }

    private fun device(): Pair<TestAppDatabase, ContactRows> {
        val direct = Executor { it.run() }
        val database = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), TestAppDatabase::class.java)
            .allowMainThreadQueries()
            .setQueryExecutor(direct)
            .setTransactionExecutor(direct)
            .build()
        open += database
        val roots = OwnRoots(database.conversationDao(), database.groupMemberDao())
        return database to ContactRows(RoomBackupDatabase(database), roots, database.conversationDao())
    }

    /** The group "g1" as a device holds it, our membership of it made at [joinedAt] under [ours]. */
    private suspend fun TestAppDatabase.group(ours: String, joinedAt: Long, status: ConversationStatus = ConversationStatus.ACTIVE) {
        val me = Participant(ours, "me", null, ParticipantRole.MEMBER, joinedAt, true)
        val them = Participant("did:peer:them", "them", null, ParticipantRole.MEMBER, joinedAt, false)
        conversationDao().insertConversation(
            ConversationMapper.toEntity(Conversation("g1", "Friends", listOf(me, them), null, 0, false, 0L, 0L, ConversationType.GROUP, status, null)),
        )
        groupMemberDao().insertMember(GroupMemberEntity("g1", ours, "me", isSelf = true, addedAt = joinedAt))
        groupMemberDao().insertMember(GroupMemberEntity("g1", "did:peer:them", "them", isSelf = false, addedAt = joinedAt))
    }

    private suspend fun TestAppDatabase.invite(id: String, group: String, status: GroupInviteStatus) = groupInviteDao().insertIncomingInvite(
        IncomingGroupInviteEntity(id, group, "did:peer:them", "did:peer:them-pairwise", "them", nonce = id, receivedAt = 1, status = status.name),
    )

    private suspend fun TestAppDatabase.statusOf(id: String) = groupInviteDao().getIncomingInviteById(id)?.status

    @Test
    fun `filing a group we are in settles the invites to it that still wait, joined for the first time or again`() = runTest {
        val (main, mainRows) = device()
        main.group("did:peer:our-new-group-did", joinedAt = 20)
        val item = mainRows.rows("g1")!!

        for (heldBefore in listOf(false, true)) {
            val (linked, linkedRows) = device()
            if (heldBefore) linked.group("did:peer:our-old-group-did", joinedAt = 10, status = ConversationStatus.CLOSED)
            linked.invite("waits", "g1", GroupInviteStatus.PENDING)
            linked.invite("sent-again", "g1", GroupInviteStatus.REVIVED)
            linked.invite("ignored", "g1", GroupInviteStatus.REJECTED)
            linked.invite("elsewhere", "g2", GroupInviteStatus.PENDING)

            assertEquals(listOf("g1"), linkedRows.file(listOf(item), fromMain = true))

            val statuses = listOf("waits", "sent-again", "ignored", "elsewhere").map { linked.statusOf(it) }
            assertEquals("held before: $heldBefore", listOf("ACCEPTED", "ACCEPTED", "REJECTED", "PENDING"), statuses)
        }
    }

    @Test
    fun `a chat learned of after the link is new, one the link brought is not, and a group joined again is new`() = runTest {
        val (main, mainRows) = device()
        main.group("did:peer:our-new-group-did", joinedAt = 20)
        val item = mainRows.rows("g1")!!

        // What the linked device holds before the item: nothing, the same membership (the snapshot of the link), or an earlier one we left
        for ((held, isNew) in listOf<Pair<Pair<String, ConversationStatus>?, Boolean>>(
            null to true,
            ("did:peer:our-new-group-did" to ConversationStatus.ACTIVE) to false,
            ("did:peer:our-old-group-did" to ConversationStatus.CLOSED) to true,
        )) {
            val (linked, linkedRows) = device()
            held?.let { (did, status) -> linked.group(did, joinedAt = if (status == ConversationStatus.ACTIVE) 20 else 10, status = status) }

            linkedRows.file(listOf(item), fromMain = true)

            val chats = OwnRootChats(OwnRoots(linked.conversationDao(), linked.groupMemberDao()), linked.deviceDao()).all()
            assertEquals("held: $held", listOf("g1" to isNew), chats.map { it.conversationId to it.isNew })
        }
    }

    @Test
    fun `a chat that still waited for its acceptance at the link becomes active and new once it is accepted`() = runTest {
        suspend fun TestAppDatabase.direct(status: ConversationStatus) {
            val me = Participant("did:peer:us", "me", null, ParticipantRole.MEMBER, 1, true)
            val them = Participant("did:peer:them", "them", null, ParticipantRole.MEMBER, 1, false)
            conversationDao().insertConversation(
                ConversationMapper.toEntity(Conversation("c1", "Them", listOf(me, them), null, 0, false, 0L, 0L, ConversationType.DIRECT, status, null)),
            )
        }
        val (main, mainRows) = device()
        main.direct(ConversationStatus.ACTIVE)
        val item = mainRows.rows("c1")!!

        for ((held, isNew) in listOf(ConversationStatus.PENDING to true, ConversationStatus.ACTIVE to false)) {
            val (linked, linkedRows) = device()
            linked.direct(held)

            linkedRows.file(listOf(item), fromMain = true)

            val chats = OwnRootChats(OwnRoots(linked.conversationDao(), linked.groupMemberDao()), linked.deviceDao()).all()
            assertEquals("held: $held", listOf("c1" to isNew), chats.map { it.conversationId to it.isNew })
        }
    }

    @Test
    fun `a contact the snapshot brought while it waited goes active with the item of any version, and an item of the waiting chat changes nothing after`() = runTest {
        val chat = pendingDirectConversation("did:peer:ana", "did:peer:ours", "Me", "Ana")
        val (main, mainRows) = device()
        main.conversationDao().insertConversation(ConversationMapper.toEntity(chat))
        val waiting = mainRows.rows(chat.id)!!
        val (linked, linkedRows) = device()
        assertEquals("it has no root of ours to make a DID for yet", emptyList<String>(), linkedRows.file(listOf(waiting), fromMain = true))
        linked.conversationDao().setPinned(listOf(chat.id), true)

        main.conversationDao().activateVerified(chat.id, "SCAN", 5L)
        main.contactDao().insertContact(ContactEntity(chat.id, "Ana", "did:peer:ana"))
        main.avatarDao().put(ConversationAvatarEntity(chat.id, byteArrayOf(1, 2)))
        main.conversationDao().setAvatarState(chat.id, 7L, true)
        main.conversationDao().setNameRev(chat.id, 6L)
        assertEquals(listOf(chat.id), linkedRows.file(listOf(mainRows.rows(chat.id)!!), fromMain = true))
        assertEquals(emptyList<String>(), linkedRows.file(listOf(waiting), fromMain = true))

        val row = linked.conversationDao().getConversationById(chat.id)!!
        assertEquals(listOf("ACTIVE", "SCAN", 5L, true), listOf(row.status, row.verifiedVia, row.verifiedAt, row.isPinned))
        assertEquals("the picture shows and only a newer one or a newer name replaces them", listOf(true, 7L, 6L), listOf(row.hasAvatar, row.avatarRev, row.nameRev))
        assertEquals("Ana", linked.contactDao().getContactByDid("did:peer:ana")?.displayName)
    }

    @Test
    fun `a group is joined again on the word of the main device alone`() = runTest {
        val (main, mainRows) = device()
        main.group("did:peer:our-new-group-did", joinedAt = 20)
        val item = mainRows.rows("g1")!!
        val (linked, linkedRows) = device()
        linked.group("did:peer:our-old-group-did", joinedAt = 10)

        assertEquals(emptyList<String>(), linkedRows.file(listOf(item), fromMain = false))
        assertEquals("did:peer:our-old-group-did", linked.groupMemberDao().getOurGroupDid("g1"))

        assertEquals(listOf("g1"), linkedRows.file(listOf(item), fromMain = true))
        assertEquals("did:peer:our-new-group-did", linked.groupMemberDao().getOurGroupDid("g1"))
    }
}
