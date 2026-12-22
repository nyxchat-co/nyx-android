package com.nyx.nyxchat.data.local.database.dao

import androidx.room.Room
import com.nyx.nyxchat.data.local.database.TestAppDatabase
import com.nyx.nyxchat.data.local.database.entity.GroupMemberEntity
import com.nyx.nyxchat.data.local.database.entity.GroupPendingRemovalEntity
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * Pins the SQL behind [GroupPendingRemovalDao] against a real in-memory database: the order the
 * kept removals come back in, the unique key that keeps one row per removal, and the trims that
 * keep only the newest rows of one sender, or of the senders that are not current members.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class GroupPendingRemovalDaoTest {

    private companion object {
        const val GROUP_ID = "group-uuid-1"
        const val OTHER_GROUP_ID = "group-uuid-2"
        const val BOB_GROUP_DID = "did:key:zBobGroupDid000000000"
        const val CAROL_GROUP_DID = "did:key:zCarolGroupDid00000000"
        const val OUR_GROUP_DID = "did:key:zOurGroupDid000000000"
    }

    private lateinit var database: TestAppDatabase
    private lateinit var dao: GroupPendingRemovalDao

    @Before
    fun setup() {
        database = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), TestAppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        dao = database.groupPendingRemovalDao()
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun `should keep one row per removal, in the order the removals arrived`() = runTest {
        // Given
        dao.insert(row(GROUP_ID, BOB_GROUP_DID, "did:key:zFirst"))
        dao.insert(row(GROUP_ID, CAROL_GROUP_DID, "did:key:zFirst"))

        // When the first removal arrives again
        val again = dao.insert(row(GROUP_ID, BOB_GROUP_DID, "did:key:zFirst"))

        // Then it keeps its place
        assertEquals(-1L, again)
        assertEquals(
            listOf(BOB_GROUP_DID to "did:key:zFirst", CAROL_GROUP_DID to "did:key:zFirst"),
            dao.getForGroup(GROUP_ID).map { it.senderDid to it.removedDid },
        )
    }

    @Test
    fun `should trim one sender to its newest rows and leave other senders and groups alone`() = runTest {
        // Given
        (1..5).forEach { dao.insert(row(GROUP_ID, BOB_GROUP_DID, "did:key:z$it")) }
        dao.insert(row(GROUP_ID, CAROL_GROUP_DID, "did:key:zCarols"))
        dao.insert(row(OTHER_GROUP_ID, BOB_GROUP_DID, "did:key:zOther"))

        // When
        val dropped = dao.trimSender(GROUP_ID, BOB_GROUP_DID, keep = 3)

        // Then
        assertEquals(2, dropped)
        assertEquals(
            listOf("did:key:z3", "did:key:z4", "did:key:z5", "did:key:zCarols"),
            dao.getForGroup(GROUP_ID).map { it.removedDid },
        )
        assertEquals(0, dao.trimSender(GROUP_ID, BOB_GROUP_DID, keep = 3))
        assertEquals(1, dao.getForGroup(OTHER_GROUP_ID).size)
    }

    @Test
    fun `should trim the senders that are not current members together, and never touch a current member's rows`() = runTest {
        // Given Bob is a current member of the group, Carol left it, we hold our own row, and
        // Mallory's DIDs have no row at all; Bob's rows are the oldest
        val members = database.groupMemberDao()
        members.insertMember(member(BOB_GROUP_DID))
        members.insertMember(member(CAROL_GROUP_DID, leftAt = 2_000L))
        members.insertMember(member(OUR_GROUP_DID, isSelf = true))
        // In another group the minted DIDs are members, which says nothing about this one
        members.insertMember(member("did:key:zMinted1", groupId = OTHER_GROUP_ID))
        dao.insert(row(GROUP_ID, BOB_GROUP_DID, "did:key:zBobs1"))
        dao.insert(row(GROUP_ID, BOB_GROUP_DID, "did:key:zBobs2"))
        dao.insert(row(GROUP_ID, CAROL_GROUP_DID, "did:key:zCarols"))
        dao.insert(row(GROUP_ID, OUR_GROUP_DID, "did:key:zOurs"))
        (1..3).forEach { dao.insert(row(GROUP_ID, "did:key:zMinted$it", "did:key:zRandom$it")) }
        dao.insert(row(OTHER_GROUP_ID, "did:key:zMinted9", "did:key:zOther"))

        // When
        val dropped = dao.trimNonMemberSenders(GROUP_ID, keep = 2)

        // Then the oldest rows of everybody but Bob went, and Bob's stayed
        assertEquals(3, dropped)
        assertEquals(
            listOf("did:key:zBobs1", "did:key:zBobs2", "did:key:zRandom2", "did:key:zRandom3"),
            dao.getForGroup(GROUP_ID).map { it.removedDid },
        )
        assertEquals(0, dao.trimNonMemberSenders(GROUP_ID, keep = 2))
        assertEquals(1, dao.getForGroup(OTHER_GROUP_ID).size)
    }

    @Test
    fun `should clear only the group named`() = runTest {
        // Given
        dao.insert(row(GROUP_ID, BOB_GROUP_DID, "did:key:z1"))
        dao.insert(row(OTHER_GROUP_ID, BOB_GROUP_DID, "did:key:z1"))

        // Then
        assertEquals(1, dao.clearGroup(GROUP_ID))
        assertEquals(emptyList<GroupPendingRemovalEntity>(), dao.getForGroup(GROUP_ID))
        assertEquals(1, dao.getForGroup(OTHER_GROUP_ID).size)
    }

    private fun row(groupId: String, sender: String, removed: String) = GroupPendingRemovalEntity(
        groupId = groupId,
        senderDid = sender,
        removedDid = removed,
        receivedAt = 1_000L,
    )

    private fun member(did: String, groupId: String = GROUP_ID, isSelf: Boolean = false, leftAt: Long? = null) = GroupMemberEntity(
        groupId = groupId,
        groupDid = did,
        displayName = "",
        isSelf = isSelf,
        addedAt = 1_000L,
        leftAt = leftAt,
        leftReason = leftAt?.let { "LEFT" },
    )
}
