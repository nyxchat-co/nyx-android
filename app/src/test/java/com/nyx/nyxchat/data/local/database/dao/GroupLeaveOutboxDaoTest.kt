package com.nyx.nyxchat.data.local.database.dao

import androidx.room.Room
import com.nyx.nyxchat.data.local.database.TestAppDatabase
import com.nyx.nyxchat.data.local.database.entity.GroupLeaveOutboxEntity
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
 * Pins the SQL behind [GroupLeaveOutboxDao] against a real in-memory database: the order the
 * reconnect sweep walks the groups in, the IGNORE that keeps the first row of an owed leave, the
 * key that tells two leaves of one group apart by our group DID, and the count a remove reports.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class GroupLeaveOutboxDaoTest {

    private companion object {
        const val GROUP_ID = "group-uuid-1"
        const val OTHER_GROUP_ID = "group-uuid-2"
        const val OUR_GROUP_DID = "did:key:zOurGroupDid000000000"
        const val OUR_LATER_GROUP_DID = "did:key:zOurGroupDid111111111"
        const val BOB_GROUP_DID = "did:key:zBobGroupDid000000000"
        const val CAROL_GROUP_DID = "did:key:zCarolGroupDid00000000"
    }

    private lateinit var database: TestAppDatabase
    private lateinit var outboxDao: GroupLeaveOutboxDao

    @Before
    fun setup() {
        database = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), TestAppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        outboxDao = database.groupLeaveOutboxDao()
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun `should list groups by their oldest queued row first`() = runTest {
        // Given
        outboxDao.enqueue(
            listOf(
                row(GROUP_ID, BOB_GROUP_DID, queuedAt = 2_000L),
                row(OTHER_GROUP_ID, CAROL_GROUP_DID, queuedAt = 1_000L),
            ),
        )

        // When
        val groups = outboxDao.getGroupsWithQueuedLeave()

        // Then
        assertEquals(listOf(OTHER_GROUP_ID, GROUP_ID), groups)
    }

    @Test
    fun `should keep the first row when the same leave is queued again`() = runTest {
        // Given
        outboxDao.enqueue(listOf(row(GROUP_ID, BOB_GROUP_DID, queuedAt = 1_000L)))

        // When
        outboxDao.enqueue(listOf(row(GROUP_ID, BOB_GROUP_DID, queuedAt = 2_000L)))

        // Then
        assertEquals(listOf(row(GROUP_ID, BOB_GROUP_DID, queuedAt = 1_000L)), outboxDao.getQueued(GROUP_ID))
    }

    @Test
    fun `should keep a leave per group DID of ours, and remove only the one named`() = runTest {
        // Given we left the group twice, under two group DIDs, and Bob is owed both leaves
        outboxDao.enqueue(
            listOf(
                row(GROUP_ID, BOB_GROUP_DID, queuedAt = 1_000L),
                row(GROUP_ID, BOB_GROUP_DID, ourGroupDid = OUR_LATER_GROUP_DID, queuedAt = 3_000L),
            ),
        )

        // When the first goes out
        val removed = outboxDao.remove(GROUP_ID, OUR_GROUP_DID, BOB_GROUP_DID)

        // Then only the later one is left
        assertEquals(1, removed)
        assertEquals(listOf(OUR_LATER_GROUP_DID), outboxDao.getQueued(GROUP_ID).map { it.ourGroupDid })
        assertEquals(0, outboxDao.remove(GROUP_ID, OUR_GROUP_DID, BOB_GROUP_DID))
    }

    private fun row(
        groupId: String,
        recipientDid: String,
        ourGroupDid: String = OUR_GROUP_DID,
        queuedAt: Long,
    ) = GroupLeaveOutboxEntity(
        groupId = groupId,
        recipientDid = recipientDid,
        ourGroupDid = ourGroupDid,
        queuedAt = queuedAt,
    )
}
