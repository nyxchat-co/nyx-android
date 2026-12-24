package com.nyx.nyxchat.data.repository

import androidx.room.Room
import com.nyx.nyxchat.data.local.database.TestAppDatabase
import com.nyx.nyxchat.data.local.database.entity.GroupInviteEntity
import com.nyx.nyxchat.data.local.database.entity.GroupMemberEntity
import com.nyx.nyxchat.data.local.database.entity.GroupRemoveOutboxEntity
import com.nyx.nyxchat.domain.model.GroupMember
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** The group move against Room: what [moveDid] writes and what the queries around it retarget. */
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class GroupDidMoveTest {

    private lateinit var database: TestAppDatabase

    @Before
    fun setup() {
        database = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), TestAppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
    }

    @After
    fun tearDown() {
        database.close()
    }

    private val members get() = database.groupMemberDao()

    private suspend fun givenMembers(vararg rows: GroupMemberEntity) = rows.forEach { members.insertMember(it) }

    private fun member(did: String, addedBy: String? = null, admin: String? = null, isSelf: Boolean = false) = GroupMemberEntity(groupId = GROUP, groupDid = did, displayName = did, isSelf = isSelf, addedAt = 1L, addedByDid = addedBy, adminDid = admin)

    @Test
    fun `a member moved twice keeps the first did as the avatar seed, and a direct chat still wins`() = runTest {
        givenMembers(member(US, isSelf = true, admin = X), member(X), member(Y))
        members.moveDid(GROUP, X, X2, at = 5L)
        members.moveDid(GROUP, X2, X3, at = 6L)

        val first = firstDids(members.getAllRowsForGroup(GROUP))
        val seeds = listOf(X3, Y).associateWith { GroupMember(name = it, groupDid = it, firstDid = first.getValue(it)).avatarSeed }

        assertEquals(mapOf(X3 to X, Y to Y), seeds)
        assertEquals("chat-1", GroupMember(name = "x", groupDid = X3, chatId = "chat-1", firstDid = X).avatarSeed)
    }

    @Test
    fun `the seeds of a group are the first did of each member, and a loop in the rows ends`() = runTest {
        givenMembers(member(US, isSelf = true, admin = X), member(X), member(Y))
        members.moveDid(GROUP, X, X2, at = 5L)
        members.moveDid(GROUP, X2, X3, at = 6L)

        assertEquals(mapOf(US to US, X to X, X2 to X, X3 to X, Y to Y), memberLooks(database.conversationDao(), database.groupInviteDao(), members, GROUP).mapValues { it.value.seed })

        val loop = listOf(member(X).copy(leftReason = "MOVED", movedTo = X2), member(X2).copy(leftReason = "MOVED", movedTo = X))
        assertEquals(setOf(X, X2), firstDids(loop).keys)
    }

    @Test
    fun `a member's move renames the row, keeps the old did as a tombstone with its successor, and repoints what named it`() = runTest {
        givenMembers(member(US, isSelf = true, admin = X), member(X), member(Y, addedBy = X))
        database.groupInviteDao().insertGroupInvite(
            GroupInviteEntity(id = "i", groupId = GROUP, inviteePairwiseDid = "pw", inviterGroupDid = US, nonce = "n", contactName = "X", createdAt = 1L, status = "ACCEPTED", accepterGroupDid = X),
        )

        members.moveDid(GROUP, X, X2, at = 9L)

        assertEquals(setOf(Y, X2), members.getOtherMemberDids(GROUP).toSet())
        val tombstone = members.getMember(GROUP, X)!!
        assertEquals("MOVED", tombstone.leftReason)
        assertEquals(X2, tombstone.movedTo)
        assertEquals(X2, members.getMember(GROUP, Y)!!.addedByDid)
        assertEquals(X2, members.getSelfMember(GROUP)!!.adminDid)
        assertEquals(X2, database.groupInviteDao().findInviteByNonce("n")!!.accepterGroupDid)
    }

    @Test
    fun `a roster that named the new did first leaves one current row, and the old did only a tombstone`() = runTest {
        givenMembers(member(US, isSelf = true), member(X), member(X2))

        members.moveDid(GROUP, X, X2, at = 9L)

        assertEquals(listOf(X2), members.getOtherMemberDids(GROUP))
        assertEquals(X2, members.getMember(GROUP, X)!!.movedTo)
    }

    @Test
    fun `a did a member moved away from resolves to where they are now, through every move`() = runTest {
        givenMembers(member(US, isSelf = true), member(X))
        members.moveDid(GROUP, X, X2, at = 1L)
        members.moveDid(GROUP, X2, X3, at = 2L)

        assertEquals(X3, members.currentDidOf(GROUP, X))
        assertEquals(X3, members.currentDidOf(GROUP, X2))
        assertEquals(Y, members.currentDidOf(GROUP, Y))
    }

    @Test
    fun `a member who left is not resolved to anybody`() = runTest {
        givenMembers(member(US, isSelf = true), member(X))
        members.markLeft(GROUP, X, 5L, "LEFT")

        assertEquals(X, members.currentDidOf(GROUP, X))
        assertNull(members.getMember(GROUP, X)!!.movedTo)
    }

    @Test
    fun `frames in flight during both flips still find the group, from whichever DID the sender wrote`() = runTest {
        givenMembers(member(US, isSelf = true), member(X), member(Y))

        // Our flip: frames to the old DID of ours and from members keep resolving, ours is one row on the new DID
        members.moveDid(GROUP, US, US2, at = 5L)
        assertEquals(US2, members.getOurGroupDid(GROUP))
        assertEquals(setOf(X, Y), members.getOtherMemberDids(GROUP).toSet())
        assertEquals("MOVED", members.getMember(GROUP, US)!!.leftReason)
        assertEquals(listOf(GROUP), members.findAllRowsByGroupDid(X).map { it.groupId })

        // A member's flip: a frame still written from the old DID after it is dropped, one from the new DID resolves
        members.moveDid(GROUP, X, X2, at = 6L)
        assertEquals(emptyList<String>(), members.findAllRowsByGroupDid(X).map { it.groupId })
        assertEquals(listOf(GROUP), members.findAllRowsByGroupDid(X2).map { it.groupId })
        assertEquals(X2, members.currentDidOf(GROUP, X))
        assertEquals(setOf(X2, Y), members.getOtherMemberDids(GROUP).toSet())
    }

    @Test
    fun `a removal owed from the old did of ours is handed to the new one`() = runTest {
        database.groupRemoveOutboxDao().enqueue(listOf(GroupRemoveOutboxEntity(groupId = GROUP, removedDid = Y, recipientDid = X, ourGroupDid = US, queuedAt = 1L)))

        database.groupRemoveOutboxDao().reown(GROUP, US, US2)

        assertEquals(listOf(US2), database.groupRemoveOutboxDao().getQueued(GROUP).map { it.ourGroupDid })
    }

    private companion object {
        const val GROUP = "group-1"
        const val US = "did:peer:2.Ez6LSus"
        const val US2 = "did:peer:2.Ez6LSus2"
        const val X = "did:peer:2.Ez6LSx"
        const val X2 = "did:peer:2.Ez6LSx2"
        const val X3 = "did:peer:2.Ez6LSx3"
        const val Y = "did:peer:2.Ez6LSy"
    }
}
