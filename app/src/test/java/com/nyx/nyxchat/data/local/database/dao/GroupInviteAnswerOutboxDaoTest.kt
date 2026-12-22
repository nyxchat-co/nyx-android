package com.nyx.nyxchat.data.local.database.dao

import androidx.room.Room
import com.nyx.nyxchat.data.local.database.TestAppDatabase
import com.nyx.nyxchat.data.local.database.entity.GroupInviteAnswerOutboxEntity
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * Pins the SQL behind [GroupInviteAnswerOutboxDao] against a real in-memory database: the order the
 * reconnect sweep walks the groups in, the key that keeps one answer per invite of a group, and the
 * counts a remove and a clear report.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class GroupInviteAnswerOutboxDaoTest {

    private companion object {
        const val GROUP_ID = "group-uuid-1"
        const val OTHER_GROUP_ID = "group-uuid-2"
    }

    private lateinit var database: TestAppDatabase
    private lateinit var outboxDao: GroupInviteAnswerOutboxDao

    @Before
    fun setup() {
        database = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), TestAppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        outboxDao = database.groupInviteAnswerOutboxDao()
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun `should list groups by their oldest queued answer first`() = runTest {
        // Given
        outboxDao.enqueue(row(GROUP_ID, "nonce-1", queuedAt = 2_000L))
        outboxDao.enqueue(row(OTHER_GROUP_ID, "nonce-2", queuedAt = 1_000L))
        outboxDao.enqueue(row(GROUP_ID, "nonce-3", queuedAt = 500L))

        // Then
        assertEquals(listOf(GROUP_ID, OTHER_GROUP_ID), outboxDao.getGroupsWithQueuedAnswer())
        assertEquals(listOf("nonce-3", "nonce-1"), outboxDao.getQueued(GROUP_ID).map { it.nonce })
    }

    @Test
    fun `should keep the first row when the same invite is queued again`() = runTest {
        // Given
        assertTrue(outboxDao.enqueue(row(GROUP_ID, "nonce-1", queuedAt = 1_000L)) > 0)

        // When
        val again = outboxDao.enqueue(row(GROUP_ID, "nonce-1", queuedAt = 2_000L))

        // Then
        assertEquals(-1L, again)
        assertEquals(listOf(row(GROUP_ID, "nonce-1", queuedAt = 1_000L)), outboxDao.getQueued(GROUP_ID))
    }

    @Test
    fun `should tell the same nonce in two groups apart, and remove or clear only what is named`() = runTest {
        // Given
        outboxDao.enqueue(row(GROUP_ID, "nonce-1", queuedAt = 1_000L))
        outboxDao.enqueue(row(GROUP_ID, "nonce-2", queuedAt = 1_000L))
        outboxDao.enqueue(row(OTHER_GROUP_ID, "nonce-1", queuedAt = 1_000L))

        // Then
        assertEquals(1, outboxDao.remove(GROUP_ID, "nonce-1"))
        assertEquals(0, outboxDao.remove(GROUP_ID, "nonce-1"))
        assertEquals(listOf("nonce-2"), outboxDao.getQueued(GROUP_ID).map { it.nonce })
        assertEquals(1, outboxDao.clearGroup(GROUP_ID))
        assertEquals(listOf(OTHER_GROUP_ID), outboxDao.getGroupsWithQueuedAnswer())
    }

    private fun row(groupId: String, nonce: String, queuedAt: Long) = GroupInviteAnswerOutboxEntity(
        groupId = groupId,
        nonce = nonce,
        inviterGroupDid = "did:key:zInviterGroupDid000000",
        ourGroupDid = "did:key:zOurGroupDid000000000",
        ourPairwiseDid = "did:key:zOurPairwise000000000",
        queuedAt = queuedAt,
    )
}
