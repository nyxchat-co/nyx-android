package com.nyx.nyxchat.data.local.database.dao

import androidx.room.Room
import com.nyx.nyxchat.data.local.database.TestAppDatabase
import com.nyx.nyxchat.data.local.database.entity.GroupMemberEntity
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Pins the SQL behind the member lookups and the member insert against a real in-memory database.
 *
 * [GroupMemberDao.insertMember] never replaces a row: a roster or an accept that names a DID we
 * already hold in a group must leave that row (our own self row above all) exactly as it is.
 *
 * Inbound routing reads [GroupMemberDao.findAllRowsByGroupDid]: the chat handler files a group
 * message under the group it names, and the delivered-receipt handler lets a group DID confirm our
 * messages only when it resolves. `GroupRepository.findGroupIdByMemberDid` fails closed on what
 * this returns, so it has to return every row, our own included. [GroupMemberDao.isGroupDidUsedOutside]
 * is how the repository keeps a group DID in one group when it writes a member.
 *
 * [GroupMemberDao.getAllOurGroupDids] feeds the re-advertise after every reconnect: it has to
 * return our own DID in each group and only ours: another member's DID is theirs to advertise, and
 * this device holds no key to sign an AUTH for it.
 *
 * A member who left keeps their row with `left_at` set, as a tombstone (`docs/protocols/groups.md`, "Leaving and removal"):
 * the routing, sending and member-list reads skip it, the DID-occupancy checks and [GroupMemberDao.getMember]
 * still see it, and nothing but [GroupMemberDao.markLeft] writes it.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class GroupMemberDaoTest {

    private companion object {
        const val GROUP_ID = "group-uuid-1"
        const val OTHER_GROUP_ID = "group-uuid-2"
        const val OUR_GROUP_DID = "did:key:zOurGroupDid000000000"
        const val BOB_GROUP_DID = "did:key:zBobGroupDid000000000"
        const val OUR_SECOND_GROUP_DID = "did:key:zOurGroupDid111111111"
        const val CAROL_GROUP_DID = "did:key:zCarolGroupDid00000000"
    }

    private lateinit var database: TestAppDatabase
    private lateinit var groupMemberDao: GroupMemberDao

    @Before
    fun setup() {
        database = Room.inMemoryDatabaseBuilder(
            org.robolectric.RuntimeEnvironment.getApplication(),
            TestAppDatabase::class.java,
        ).allowMainThreadQueries()
            .build()
        groupMemberDao = database.groupMemberDao()
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun insertMember_keepsTheExistingRowWhenTheGroupAlreadyHasTheDid() = runTest {
        // Given Bob's row as we first learned it
        val first = groupMemberDao.insertMember(member(BOB_GROUP_DID, isSelf = false, name = "Bobo", addedAt = 1_000L))

        // When a later write names the same DID in the same group with another name and join time
        val second = groupMemberDao.insertMember(member(BOB_GROUP_DID, isSelf = false, name = "Mallory", addedAt = 2_000L))

        // Then the write is ignored rather than replacing the row
        assertTrue(first > 0)
        assertEquals(-1L, second)
        val stored = groupMemberDao.getMember(GROUP_ID, BOB_GROUP_DID)
        assertEquals("Bobo", stored?.displayName)
        assertEquals(1_000L, stored?.addedAt)
        assertEquals(1, groupMemberDao.getMemberCount(GROUP_ID))
    }

    @Test
    fun insertMember_neverTurnsOurOwnRowIntoAnotherMembers() = runTest {
        // Given our own membership row
        groupMemberDao.insertMember(member(OUR_GROUP_DID, isSelf = true))

        // When a write names our group DID as somebody else in the same group
        val result = groupMemberDao.insertMember(member(OUR_GROUP_DID, isSelf = false, name = "Mallory", addedAt = 2_000L))

        // Then our row still says it is ours
        assertEquals(-1L, result)
        assertEquals(OUR_GROUP_DID, groupMemberDao.getOurGroupDid(GROUP_ID))
        assertEquals("Alice", groupMemberDao.getSelfMember(GROUP_ID)?.displayName)
    }

    @Test
    fun isGroupDidUsedOutside_seesOurSelfRowInAnotherGroup() = runTest {
        // Given our self row in the other group
        groupMemberDao.insertMember(member(OUR_SECOND_GROUP_DID, isSelf = true, groupId = OTHER_GROUP_ID))

        // When / Then
        assertTrue(groupMemberDao.isGroupDidUsedOutside(OUR_SECOND_GROUP_DID, GROUP_ID))
    }

    @Test
    fun isGroupDidUsedOutside_seesAnotherMembersRowInAnotherGroup() = runTest {
        // Given Carol is a member of the other group
        groupMemberDao.insertMember(member(CAROL_GROUP_DID, isSelf = false, groupId = OTHER_GROUP_ID))

        // When / Then
        assertTrue(groupMemberDao.isGroupDidUsedOutside(CAROL_GROUP_DID, GROUP_ID))
    }

    @Test
    fun isGroupDidUsedOutside_ignoresRowsInTheSameGroup() = runTest {
        // Given the DID is known only in this group, as our row and as another member's
        groupMemberDao.insertMember(member(OUR_GROUP_DID, isSelf = true))
        groupMemberDao.insertMember(member(BOB_GROUP_DID, isSelf = false))

        // When / Then neither counts as "used outside"
        assertFalse(groupMemberDao.isGroupDidUsedOutside(OUR_GROUP_DID, GROUP_ID))
        assertFalse(groupMemberDao.isGroupDidUsedOutside(BOB_GROUP_DID, GROUP_ID))
        assertFalse(groupMemberDao.isGroupDidUsedOutside("did:key:zStranger00000000000", GROUP_ID))
    }

    @Test
    fun getGroupDidsOutside_returnsEveryOtherGroupsDidOnceOurSelfRowsIncluded() = runTest {
        // Given our self row and Bob's row in this group; our self row and Carol in another group;
        // and Bob's DID again in both of the other groups
        groupMemberDao.insertMember(member(OUR_GROUP_DID, isSelf = true))
        groupMemberDao.insertMember(member(BOB_GROUP_DID, isSelf = false))
        groupMemberDao.insertMember(member(OUR_SECOND_GROUP_DID, isSelf = true, groupId = OTHER_GROUP_ID))
        groupMemberDao.insertMember(member(CAROL_GROUP_DID, isSelf = false, groupId = OTHER_GROUP_ID))
        groupMemberDao.insertMember(member(BOB_GROUP_DID, isSelf = false, groupId = OTHER_GROUP_ID))
        groupMemberDao.insertMember(member(BOB_GROUP_DID, isSelf = false, groupId = "group-uuid-3"))

        // When
        val outside = groupMemberDao.getGroupDidsOutside(GROUP_ID)

        // Then every DID the other groups hold, each once, and nothing only this group holds
        assertEquals(listOf(BOB_GROUP_DID, CAROL_GROUP_DID, OUR_SECOND_GROUP_DID), outside.sorted())
    }

    @Test
    fun findAllRowsByGroupDid_returnsEveryRowCarryingTheDid() = runTest {
        // Given the same DID as our self row in one group and as a member row in another, next to
        // an unrelated member
        groupMemberDao.insertMember(member(OUR_GROUP_DID, isSelf = true))
        groupMemberDao.insertMember(member(OUR_GROUP_DID, isSelf = false, groupId = OTHER_GROUP_ID))
        groupMemberDao.insertMember(member(BOB_GROUP_DID, isSelf = false))

        // When
        val rows = groupMemberDao.findAllRowsByGroupDid(OUR_GROUP_DID)

        // Then both rows come back, the self row included, and nothing else
        assertEquals(
            setOf(GROUP_ID to true, OTHER_GROUP_ID to false),
            rows.map { it.groupId to it.isSelf }.toSet(),
        )
        assertEquals(2, rows.size)
        assertEquals(emptyList<GroupMemberEntity>(), groupMemberDao.findAllRowsByGroupDid("did:key:zStranger00000000000"))
    }

    @Test
    fun findMemberByGroupDid_resolvesAnotherMembersGroupDid() = runTest {
        // Given
        groupMemberDao.insertMember(member(OUR_GROUP_DID, isSelf = true))
        groupMemberDao.insertMember(member(BOB_GROUP_DID, isSelf = false))

        // When
        val found = groupMemberDao.findMemberByGroupDid(BOB_GROUP_DID)

        // Then
        assertEquals(GROUP_ID, found?.groupId)
        assertEquals(BOB_GROUP_DID, found?.groupDid)
    }

    @Test
    fun findMemberByGroupDid_neverResolvesOurOwnGroupDid() = runTest {
        // Given our own membership row is the only row carrying this DID
        groupMemberDao.insertMember(member(OUR_GROUP_DID, isSelf = true))

        // When a frame claims to come from our own group DID
        val found = groupMemberDao.findMemberByGroupDid(OUR_GROUP_DID)

        // Then it resolves to nothing: we never file our own DID as inbound or let it confirm our
        // own messages
        assertNull(found)
    }

    @Test
    fun findMemberByGroupDid_skipsOurRowEvenWhenAnotherGroupListsTheSameDid() = runTest {
        // Given a peer's roster that (wrongly or maliciously) names our group DID as a member of
        // a second group, next to our own self row in the first
        groupMemberDao.insertMember(member(OUR_GROUP_DID, isSelf = true))
        groupMemberDao.insertMember(member(OUR_GROUP_DID, isSelf = false, groupId = OTHER_GROUP_ID))

        // When
        val found = groupMemberDao.findMemberByGroupDid(OUR_GROUP_DID)

        // Then only the non-self row can match; our own row is never the answer
        assertEquals(OTHER_GROUP_ID, found?.groupId)
    }

    @Test
    fun findMemberByGroupDid_resolvesNothingForAnUnknownDid() = runTest {
        // Given
        groupMemberDao.insertMember(member(BOB_GROUP_DID, isSelf = false))

        // When
        val found = groupMemberDao.findMemberByGroupDid("did:key:zStranger00000000000")

        // Then
        assertNull(found)
    }

    @Test
    fun getAllOurGroupDids_returnsOurDidInEveryGroupAndNoOtherMember() = runTest {
        // Given our self row in two groups, next to other members in both
        groupMemberDao.insertMember(member(OUR_GROUP_DID, isSelf = true))
        groupMemberDao.insertMember(member(BOB_GROUP_DID, isSelf = false))
        groupMemberDao.insertMember(member(OUR_SECOND_GROUP_DID, isSelf = true, groupId = OTHER_GROUP_ID))
        groupMemberDao.insertMember(member(CAROL_GROUP_DID, isSelf = false, groupId = OTHER_GROUP_ID))

        // When
        val ours = groupMemberDao.getAllOurGroupDids()

        // Then exactly the DIDs the mediator routes group traffic to us on, one per group
        assertEquals(setOf(OUR_GROUP_DID, OUR_SECOND_GROUP_DID), ours.toSet())
        assertEquals(2, ours.size)
    }

    @Test
    fun getAllOurGroupDids_returnsNothingWhenWeAreInNoGroup() = runTest {
        // Given only another member's row
        groupMemberDao.insertMember(member(BOB_GROUP_DID, isSelf = false))

        // When / Then
        assertEquals(emptyList<String>(), groupMemberDao.getAllOurGroupDids())
    }

    // tombstones (group-leave)

    @Test
    fun markLeft_setsWhenAndWhyOnceAndKeepsTheRow() = runTest {
        // Given Carol is a member
        groupMemberDao.insertMember(member(CAROL_GROUP_DID, isSelf = false, name = "Caty"))

        // When she leaves, and a second leave for her follows later
        val first = groupMemberDao.markLeft(GROUP_ID, CAROL_GROUP_DID, leftAt = 5_000L, reason = "LEFT")
        val second = groupMemberDao.markLeft(GROUP_ID, CAROL_GROUP_DID, leftAt = 9_000L, reason = "REMOVED")

        // Then the first one stands, and the row keeps her name and join time
        assertEquals(1, first)
        assertEquals(0, second)
        val row = groupMemberDao.getMember(GROUP_ID, CAROL_GROUP_DID)
        assertEquals(5_000L, row?.leftAt)
        assertEquals("LEFT", row?.leftReason)
        assertEquals("Caty", row?.displayName)
        assertEquals(1_000L, row?.addedAt)
    }

    @Test
    fun markLeft_neverTouchesOurOwnRow() = runTest {
        // Given our own row
        groupMemberDao.insertMember(member(OUR_GROUP_DID, isSelf = true))

        // When a leave names our DID
        val changed = groupMemberDao.markLeft(GROUP_ID, OUR_GROUP_DID, leftAt = 5_000L, reason = "LEFT")

        // Then
        assertEquals(0, changed)
        assertNull(groupMemberDao.getSelfMember(GROUP_ID)?.leftAt)
    }

    @Test
    fun routingAndSendingReads_skipAMemberWhoLeft() = runTest {
        // Given us, Bob and Carol, and Carol has left
        givenCarolLeftAGroupWithUsAndBob()

        // Then sending and routing see only Bob
        assertEquals(listOf(BOB_GROUP_DID), groupMemberDao.getOtherMemberDids(GROUP_ID))
        assertEquals(listOf(BOB_GROUP_DID), groupMemberDao.getOtherMembers(GROUP_ID).map { it.groupDid })
        assertFalse(groupMemberDao.isMember(GROUP_ID, CAROL_GROUP_DID))
        assertTrue(groupMemberDao.isMember(GROUP_ID, BOB_GROUP_DID))
        assertEquals(emptyList<GroupMemberEntity>(), groupMemberDao.findAllRowsByGroupDid(CAROL_GROUP_DID))
        assertEquals(2, groupMemberDao.getMemberCount(GROUP_ID))
    }

    @Test
    fun memberList_skipsAMemberWhoLeftAndTheSenderListKeepsThem() = runTest {
        // Given us, Bob and Carol, and Carol has left
        givenCarolLeftAGroupWithUsAndBob()

        // Then the member list and the roster snapshot name us and Bob
        assertEquals(listOf(OUR_GROUP_DID, BOB_GROUP_DID), groupMemberDao.getMembersForGroup(GROUP_ID).first().map { it.groupDid })
        assertEquals(listOf(OUR_GROUP_DID, BOB_GROUP_DID), groupMemberDao.getMembersForGroupSnapshot(GROUP_ID).map { it.groupDid })

        // And the senders still name Carol, so her old messages keep her name
        val senders = groupMemberDao.getMembersIncludingLeft(GROUP_ID).first()
        assertEquals(listOf(OUR_GROUP_DID, BOB_GROUP_DID, CAROL_GROUP_DID), senders.map { it.groupDid })
        assertEquals("Caty", senders.single { it.groupDid == CAROL_GROUP_DID }.displayName)
    }

    @Test
    fun getLeftMembers_returnsOnlyTheRowsOfMembersWhoLeftInEveryGroup() = runTest {
        // Given us, Bob and Carol, and Carol has left; and our own row in another group
        givenCarolLeftAGroupWithUsAndBob()
        groupMemberDao.insertMember(member(OUR_SECOND_GROUP_DID, isSelf = true, groupId = OTHER_GROUP_ID, addedAt = 4_000L))

        // Then only Carol's tombstone is returned, under the name her old messages carry
        val left = groupMemberDao.getLeftMembers().first()
        assertEquals(listOf(GROUP_ID to CAROL_GROUP_DID), left.map { it.groupId to it.groupDid })
        assertEquals("Caty", left.single().displayName)
    }

    @Test
    fun occupancyChecks_stillCountAMemberWhoLeft() = runTest {
        // Given us, Bob and Carol, and Carol has left
        givenCarolLeftAGroupWithUsAndBob()

        // Then her DID stays spoken for everywhere on the device
        assertNotNull(groupMemberDao.findMemberByGroupDid(CAROL_GROUP_DID))
        assertTrue(groupMemberDao.isGroupDidUsedOutside(CAROL_GROUP_DID, OTHER_GROUP_ID))
        assertTrue(CAROL_GROUP_DID in groupMemberDao.getGroupDidsOutside(OTHER_GROUP_ID))
        assertNotNull(groupMemberDao.getMember(GROUP_ID, CAROL_GROUP_DID))
    }

    @Test
    fun insertMember_neverClearsATombstone() = runTest {
        // Given Carol has left
        givenCarolLeftAGroupWithUsAndBob()

        // When a write names her again
        val rowId = groupMemberDao.insertMember(member(CAROL_GROUP_DID, isSelf = false, name = "Carol again", addedAt = 7_000L))

        // Then IGNORE keeps the tombstone as it was
        assertEquals(-1L, rowId)
        val row = groupMemberDao.getMember(GROUP_ID, CAROL_GROUP_DID)
        assertEquals(5_000L, row?.leftAt)
        assertEquals("Caty", row?.displayName)
    }

    @Test
    fun deleteCurrentMembersForGroup_keepsTheTombstones() = runTest {
        // Given us, Bob and Carol, and Carol has left
        givenCarolLeftAGroupWithUsAndBob()

        // When we leave
        groupMemberDao.deleteCurrentMembersForGroup(GROUP_ID)

        // Then our row and Bob's are gone, and Carol's tombstone still names her and holds her DID
        assertNull(groupMemberDao.getSelfMember(GROUP_ID))
        assertNull(groupMemberDao.getMember(GROUP_ID, BOB_GROUP_DID))
        assertEquals(listOf("Caty"), groupMemberDao.getMembersIncludingLeft(GROUP_ID).first().map { it.displayName })
        assertTrue(groupMemberDao.isGroupDidUsedOutside(CAROL_GROUP_DID, OTHER_GROUP_ID))
    }

    private suspend fun givenCarolLeftAGroupWithUsAndBob() {
        groupMemberDao.insertMember(member(OUR_GROUP_DID, isSelf = true, addedAt = 1_000L))
        groupMemberDao.insertMember(member(BOB_GROUP_DID, isSelf = false, addedAt = 2_000L))
        groupMemberDao.insertMember(member(CAROL_GROUP_DID, isSelf = false, name = "Caty", addedAt = 3_000L))
        assertEquals(1, groupMemberDao.markLeft(GROUP_ID, CAROL_GROUP_DID, leftAt = 5_000L, reason = "LEFT"))
    }

    private fun member(
        did: String,
        isSelf: Boolean,
        groupId: String = GROUP_ID,
        name: String = if (isSelf) "Alice" else "Bobo",
        addedAt: Long = 1_000L,
    ) = GroupMemberEntity(
        groupId = groupId,
        groupDid = did,
        displayName = name,
        isSelf = isSelf,
        addedAt = addedAt,
        addedByDid = null,
    )
}
