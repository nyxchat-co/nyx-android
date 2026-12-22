package com.nyx.nyxchat.data.local.database.dao

import androidx.room.Room
import com.nyx.nyxchat.data.local.database.TestAppDatabase
import com.nyx.nyxchat.data.local.database.entity.GroupRosterOutboxEntity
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
 * Pins the SQL behind [GroupRosterOutboxDao] against a real in-memory database.
 *
 * The repository tests drive the roster outbox through an in-memory fake, so this is the one test
 * that exercises the queries themselves: the order the reconnect sweep walks the groups in, the
 * REPLACE that keeps one row per owed recipient, and the counts the deletes report.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class GroupRosterOutboxDaoTest {

    private companion object {
        const val GROUP_ID = "group-uuid-1"
        const val OTHER_GROUP_ID = "group-uuid-2"
        const val BOB_GROUP_DID = "did:key:zBobGroupDid000000000"
        const val CAROL_GROUP_DID = "did:key:zCarolGroupDid00000000"
        const val DAVE_GROUP_DID = "did:key:zDaveGroupDid000000000"
    }

    private lateinit var database: TestAppDatabase
    private lateinit var outboxDao: GroupRosterOutboxDao

    @Before
    fun setup() {
        database = Room.inMemoryDatabaseBuilder(
            RuntimeEnvironment.getApplication(),
            TestAppDatabase::class.java,
        ).allowMainThreadQueries()
            .build()
        outboxDao = database.groupRosterOutboxDao()
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun `should list groups by their oldest queued row first`() = runTest {
        // Given the second group queued later overall but holds the single oldest row
        outboxDao.enqueue(
            listOf(
                row(GROUP_ID, BOB_GROUP_DID, queuedAt = 2_000L),
                row(GROUP_ID, CAROL_GROUP_DID, queuedAt = 5_000L),
                row(OTHER_GROUP_ID, DAVE_GROUP_DID, queuedAt = 1_000L),
            ),
        )

        // When
        val groups = outboxDao.getGroupsWithQueuedRoster()

        // Then each group is listed once, the longest-waiting obligation leading
        assertEquals(listOf(OTHER_GROUP_ID, GROUP_ID), groups)
    }

    @Test
    fun `should keep one row and refresh its age when a recipient is queued again`() = runTest {
        // Given Bob has waited the longest
        outboxDao.enqueue(listOf(row(GROUP_ID, BOB_GROUP_DID, queuedAt = 1_000L)))
        outboxDao.enqueue(listOf(row(OTHER_GROUP_ID, DAVE_GROUP_DID, queuedAt = 2_000L)))

        // When a later accept queues Bob again
        outboxDao.enqueue(listOf(row(GROUP_ID, BOB_GROUP_DID, queuedAt = 3_000L)))

        // Then Bob is owed one roster, not two, and his group now counts as the newer queue
        assertEquals(listOf(BOB_GROUP_DID), outboxDao.getQueuedRecipients(GROUP_ID))
        assertEquals(listOf(OTHER_GROUP_ID, GROUP_ID), outboxDao.getGroupsWithQueuedRoster())
    }

    @Test
    fun `should list only the recipients queued for the asked group`() = runTest {
        // Given
        outboxDao.enqueue(
            listOf(
                row(GROUP_ID, BOB_GROUP_DID),
                row(GROUP_ID, CAROL_GROUP_DID),
                row(OTHER_GROUP_ID, DAVE_GROUP_DID),
            ),
        )

        // When
        val recipients = outboxDao.getQueuedRecipients(GROUP_ID)

        // Then
        assertEquals(setOf(BOB_GROUP_DID, CAROL_GROUP_DID), recipients.toSet())
    }

    @Test
    fun `should remove one recipient and report how many rows went`() = runTest {
        // Given
        outboxDao.enqueue(listOf(row(GROUP_ID, BOB_GROUP_DID), row(GROUP_ID, CAROL_GROUP_DID)))

        // When
        val removed = outboxDao.remove(GROUP_ID, BOB_GROUP_DID)
        val removedAgain = outboxDao.remove(GROUP_ID, BOB_GROUP_DID)

        // Then only Bob left the queue, and a second remove is a no-op
        assertEquals(1, removed)
        assertEquals(0, removedAgain)
        assertEquals(listOf(CAROL_GROUP_DID), outboxDao.getQueuedRecipients(GROUP_ID))
    }

    @Test
    fun `should clear one group's queue and leave the other groups queued`() = runTest {
        // Given
        outboxDao.enqueue(
            listOf(
                row(GROUP_ID, BOB_GROUP_DID),
                row(GROUP_ID, CAROL_GROUP_DID),
                row(OTHER_GROUP_ID, DAVE_GROUP_DID),
            ),
        )

        // When
        val cleared = outboxDao.clearGroup(GROUP_ID)

        // Then
        assertEquals(2, cleared)
        assertEquals(emptyList<String>(), outboxDao.getQueuedRecipients(GROUP_ID))
        assertEquals(listOf(OTHER_GROUP_ID), outboxDao.getGroupsWithQueuedRoster())
    }

    private fun row(groupId: String, recipientDid: String, queuedAt: Long = 1_000L) = GroupRosterOutboxEntity(
        groupId = groupId,
        recipientDid = recipientDid,
        queuedAt = queuedAt,
    )
}
