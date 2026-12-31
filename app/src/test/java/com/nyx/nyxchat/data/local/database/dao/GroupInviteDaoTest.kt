package com.nyx.nyxchat.data.local.database.dao

import androidx.room.Room
import com.nyx.nyxchat.data.local.database.TestAppDatabase
import com.nyx.nyxchat.data.local.database.entity.GroupInviteEntity
import com.nyx.nyxchat.data.local.database.entity.GroupMemberEntity
import com.nyx.nyxchat.data.local.database.entity.IncomingGroupInviteEntity
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * Pins the SQL behind the link between a contact we invited and the group DID that answered
 * (`docs/protocols/groups.md`, "Creating and joining") against a real in-memory database: the link is written once, and a link
 * that would contradict one this device already holds for the group is recognised from both
 * invite tables, in both directions.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class GroupInviteDaoTest {

    private companion object {
        const val G1 = "group-uuid-1"
        const val G2 = "group-uuid-2"
        const val BOB_PAIRWISE_DID = "did:key:zBobPairwise000000000"
        const val DAVID_PAIRWISE_DID = "did:key:zDavidPairwise00000000"
        const val ERIN_PAIRWISE_DID = "did:key:zErinPairwise00000000"
        const val BOB_G1_DID = "did:key:zBobGroupDidG10000000"
        const val DAVID_G1_DID = "did:key:zDavidGroupDidG1000000"
        const val DAVID_OTHER_DID = "did:key:zDavidOtherGroupDid000"
        const val DAVID_OLDEST_DID = "did:key:zDavidOldestGroupDid00"
    }

    private lateinit var database: TestAppDatabase
    private lateinit var inviteDao: GroupInviteDao

    @Before
    fun setup() {
        database = Room.inMemoryDatabaseBuilder(
            RuntimeEnvironment.getApplication(),
            TestAppDatabase::class.java,
        ).allowMainThreadQueries()
            .build()
        inviteDao = database.groupInviteDao()
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun `the invite of a group from one member is the one that waits, else the newest`() = runTest {
        suspend fun store(id: String, group: String, inviter: String, at: Long, status: String) = inviteDao.insertIncomingInvite(
            IncomingGroupInviteEntity(id, group, inviter, BOB_PAIRWISE_DID, "Bob", nonce = id, receivedAt = at, status = status),
        )
        store("old-answered", G1, BOB_G1_DID, 1, "ACCEPTED")
        store("waits", G1, BOB_G1_DID, 2, "PENDING")
        store("newer-ignored", G1, BOB_G1_DID, 3, "REJECTED")
        store("of-another-member", G1, DAVID_G1_DID, 4, "PENDING")
        store("older", G2, BOB_G1_DID, 5, "ACCEPTED")
        store("newest", G2, BOB_G1_DID, 6, "REJECTED")

        assertEquals("waits", inviteDao.findIncomingInviteFrom(G1, BOB_G1_DID)?.id)
        assertEquals("newest", inviteDao.findIncomingInviteFrom(G2, BOB_G1_DID)?.id)
        assertNull(inviteDao.findIncomingInviteFrom(G2, DAVID_G1_DID))
    }

    // recordAccepterGroupDid

    @Test
    fun `should record the accepter of an invite once and keep the first`() = runTest {
        // Given
        inviteDao.insertGroupInvite(outgoing("i1", G1, DAVID_PAIRWISE_DID))

        // When
        val first = inviteDao.recordAccepterGroupDid("nonce-i1", DAVID_G1_DID)
        val second = inviteDao.recordAccepterGroupDid("nonce-i1", BOB_G1_DID)

        // Then
        assertEquals(1, first)
        assertEquals(0, second)
        assertEquals(DAVID_G1_DID, inviteDao.findInviteByNonce("nonce-i1")?.accepterGroupDid)
    }

    @Test
    fun `should record nothing for a nonce we never sent`() = runTest {
        // Given
        inviteDao.insertGroupInvite(outgoing("i1", G1, DAVID_PAIRWISE_DID))

        // When
        val written = inviteDao.recordAccepterGroupDid("nonce-unknown", DAVID_G1_DID)

        // Then
        assertEquals(0, written)
        assertNull(inviteDao.findInviteByNonce("nonce-i1")?.accepterGroupDid)
    }

    // isLinkContradicted

    @Test
    fun `should find no contradiction for a link nothing else speaks to`() = runTest {
        // Given an unanswered invite to David, and an invite to us from Bob
        inviteDao.insertGroupInvite(outgoing("i1", G1, DAVID_PAIRWISE_DID))
        inviteDao.insertIncomingInvite(incoming("r1", G1, BOB_PAIRWISE_DID, BOB_G1_DID))

        // Then
        assertFalse(inviteDao.isLinkContradicted(G1, DAVID_PAIRWISE_DID, DAVID_G1_DID))
    }

    @Test
    fun `should find no contradiction in the links that agree with it`() = runTest {
        // Given David's own invite to us names the same group DID, and an earlier invite of ours
        // to him was answered from it
        inviteDao.insertIncomingInvite(incoming("r1", G1, DAVID_PAIRWISE_DID, DAVID_G1_DID))
        inviteDao.insertGroupInvite(outgoing("i1", G1, DAVID_PAIRWISE_DID, status = "REJECTED", accepter = DAVID_G1_DID))

        // Then
        assertFalse(inviteDao.isLinkContradicted(G1, DAVID_PAIRWISE_DID, DAVID_G1_DID))
    }

    @Test
    fun `should find a group DID that answered our invite to another contact`() = runTest {
        // Given David's group DID answered the invite we sent to Erin
        inviteDao.insertGroupInvite(outgoing("i1", G1, ERIN_PAIRWISE_DID, status = "ACCEPTED", accepter = DAVID_G1_DID))

        // Then
        assertTrue(inviteDao.isLinkContradicted(G1, DAVID_PAIRWISE_DID, DAVID_G1_DID))
    }

    @Test
    fun `should find a contact whose invite of ours another group DID answered`() = runTest {
        // Given an invite of ours to David was answered from another group DID
        inviteDao.insertGroupInvite(outgoing("i1", G1, DAVID_PAIRWISE_DID, status = "ACCEPTED", accepter = DAVID_OTHER_DID))

        // Then
        assertTrue(inviteDao.isLinkContradicted(G1, DAVID_PAIRWISE_DID, DAVID_G1_DID))
    }

    @Test
    fun `should find a group DID another contact's invite to us named as theirs`() = runTest {
        // Given Bob's invite to us named the group DID now answering for David
        inviteDao.insertIncomingInvite(incoming("r1", G1, BOB_PAIRWISE_DID, BOB_G1_DID, status = "ACCEPTED"))

        // Then
        assertTrue(inviteDao.isLinkContradicted(G1, DAVID_PAIRWISE_DID, BOB_G1_DID))
    }

    @Test
    fun `should find a contact whose invite to us named another group DID`() = runTest {
        // Given David's invite to us named another group DID, and was rejected
        inviteDao.insertIncomingInvite(incoming("r1", G1, DAVID_PAIRWISE_DID, DAVID_OTHER_DID, status = "REJECTED"))

        // Then
        assertTrue(inviteDao.isLinkContradicted(G1, DAVID_PAIRWISE_DID, DAVID_G1_DID))
    }

    @Test
    fun `should not count a group DID of the contact's whose membership ended in the group`() = runTest {
        // Given an invite of ours to David was answered from a group DID that has since left, and
        // David's own invite to us named a group DID that was removed
        inviteDao.insertGroupInvite(outgoing("i1", G1, DAVID_PAIRWISE_DID, status = "ACCEPTED", accepter = DAVID_OTHER_DID))
        inviteDao.insertIncomingInvite(incoming("r1", G1, DAVID_PAIRWISE_DID, DAVID_OLDEST_DID, status = "ACCEPTED"))
        database.groupMemberDao().insertMember(tombstone(G1, DAVID_OTHER_DID, reason = "LEFT"))
        database.groupMemberDao().insertMember(tombstone(G1, DAVID_OLDEST_DID, reason = "REMOVED"))

        // Then his new group DID, after an invite to join again, links
        assertFalse(inviteDao.isLinkContradicted(G1, DAVID_PAIRWISE_DID, DAVID_G1_DID))
    }

    @Test
    fun `should still count a group DID of the contact's that is a current member, or ended in another group`() = runTest {
        // Given an invite of ours to David was answered from a group DID that is still a member,
        // and one of Erin's was answered from a group DID that left another group only
        inviteDao.insertGroupInvite(outgoing("i1", G1, DAVID_PAIRWISE_DID, status = "ACCEPTED", accepter = DAVID_OTHER_DID))
        database.groupMemberDao().insertMember(tombstone(G1, DAVID_OTHER_DID, reason = null))
        inviteDao.insertGroupInvite(outgoing("i2", G1, ERIN_PAIRWISE_DID, status = "ACCEPTED", accepter = DAVID_OLDEST_DID))
        database.groupMemberDao().insertMember(tombstone(G2, DAVID_OLDEST_DID, reason = "LEFT"))

        // Then
        assertTrue(inviteDao.isLinkContradicted(G1, DAVID_PAIRWISE_DID, DAVID_G1_DID))
        assertTrue(inviteDao.isLinkContradicted(G1, ERIN_PAIRWISE_DID, DAVID_G1_DID))
    }

    @Test
    fun `should still count a group DID that ended in the group answering for another contact`() = runTest {
        // Given David's old group DID answered our invite to him and has left since
        inviteDao.insertGroupInvite(outgoing("i1", G1, DAVID_PAIRWISE_DID, status = "ACCEPTED", accepter = DAVID_OTHER_DID))
        database.groupMemberDao().insertMember(tombstone(G1, DAVID_OTHER_DID, reason = "LEFT"))

        // Then that DID still answers for David alone
        assertTrue(inviteDao.isLinkContradicted(G1, ERIN_PAIRWISE_DID, DAVID_OTHER_DID))
    }

    // getAcceptedIncomingInvites

    @Test
    fun `should list the accepted invites to the group asked about only`() = runTest {
        // Given accepted, pending and rejected invites to G1, and an accepted one to G2
        inviteDao.insertIncomingInvite(incoming("r1", G1, BOB_PAIRWISE_DID, BOB_G1_DID, status = "ACCEPTED"))
        inviteDao.insertIncomingInvite(incoming("r2", G1, DAVID_PAIRWISE_DID, DAVID_G1_DID, status = "PENDING"))
        inviteDao.insertIncomingInvite(incoming("r3", G1, ERIN_PAIRWISE_DID, DAVID_OTHER_DID, status = "REJECTED"))
        inviteDao.insertIncomingInvite(incoming("r4", G2, ERIN_PAIRWISE_DID, DAVID_OLDEST_DID, status = "ACCEPTED"))

        // Then
        assertEquals(listOf(BOB_PAIRWISE_DID to BOB_G1_DID), inviteDao.getAcceptedIncomingInvites(G1).map { it.inviterPairwiseDid to it.inviterGroupDid })
    }

    @Test
    fun `should look at the links of the group asked about only`() = runTest {
        // Given contradicting links that all belong to another group
        inviteDao.insertGroupInvite(outgoing("i1", G2, ERIN_PAIRWISE_DID, status = "ACCEPTED", accepter = DAVID_G1_DID))
        inviteDao.insertIncomingInvite(incoming("r1", G2, BOB_PAIRWISE_DID, DAVID_G1_DID))

        // Then
        assertFalse(inviteDao.isLinkContradicted(G1, DAVID_PAIRWISE_DID, DAVID_G1_DID))
    }

    private fun outgoing(
        id: String,
        groupId: String,
        inviteePairwiseDid: String,
        status: String = "PENDING",
        accepter: String? = null,
    ) = GroupInviteEntity(
        id = id,
        groupId = groupId,
        inviteePairwiseDid = inviteePairwiseDid,
        inviterGroupDid = "did:key:zOurGroupDid-$groupId",
        nonce = "nonce-$id",
        contactName = "Contact $id",
        createdAt = 1_000L,
        status = status,
        accepterGroupDid = accepter,
    )

    /** A member row of [groupDid] in [groupId]: a tombstone with [reason], or current when [reason] is null. */
    private fun tombstone(groupId: String, groupDid: String, reason: String?) = GroupMemberEntity(
        groupId = groupId,
        groupDid = groupDid,
        displayName = "Member",
        addedAt = 1_000L,
        leftAt = reason?.let { 2_000L },
        leftReason = reason,
    )

    private fun incoming(
        id: String,
        groupId: String,
        inviterPairwiseDid: String,
        inviterGroupDid: String,
        status: String = "PENDING",
    ) = IncomingGroupInviteEntity(
        id = id,
        groupId = groupId,
        inviterGroupDid = inviterGroupDid,
        inviterPairwiseDid = inviterPairwiseDid,
        inviterName = "Inviter $id",
        nonce = "nonce-$id",
        receivedAt = 1_000L,
        status = status,
    )
}
