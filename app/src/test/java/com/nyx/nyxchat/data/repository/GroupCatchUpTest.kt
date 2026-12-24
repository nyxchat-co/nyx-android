package com.nyx.nyxchat.data.repository

import androidx.room.Room
import com.nyx.nyxchat.constants.AppConstants.Group.CATCH_UP_ABSENCE_MS
import com.nyx.nyxchat.constants.AppConstants.Group.CATCH_UP_MAX_DELAY_MS
import com.nyx.nyxchat.constants.AppConstants.Group.CATCH_UP_MIN_DELAY_MS
import com.nyx.nyxchat.data.attachments.transfer.InMemoryAutoDownloadPreferences
import com.nyx.nyxchat.data.backup.FakeHistory
import com.nyx.nyxchat.data.local.database.TestAppDatabase
import com.nyx.nyxchat.data.local.database.entity.GroupMemberEntity
import com.nyx.nyxchat.domain.storage.StorageClock
import kotlinx.coroutines.flow.first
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
import kotlin.random.Random

@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class GroupCatchUpTest {

    private companion object {
        const val GROUP = "group-1"
        const val OURS = "did:key:zOurs"
        const val BACK = "did:key:zBack"
        const val JOINED = "did:key:zJoined"
        const val REMOVED = "did:key:zRemoved"
        const val LEFT = "did:key:zLeft"
        const val LONG_GONE = "did:key:zLongGone"
        const val DAY = 24L * 60 * 60 * 1000
        const val NOW = 1_800_000_000_000L
        const val LAST_HEARD = NOW - 40 * DAY
    }

    private lateinit var database: TestAppDatabase
    private val preferences = InMemoryAutoDownloadPreferences()
    private val history = FakeHistory()
    private var now = NOW

    @Before
    fun setUp() {
        database = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), TestAppDatabase::class.java).allowMainThreadQueries().build()
    }

    @After
    fun tearDown() = database.close()

    /** [draw] is what decides whether a member who is not the creator answers. */
    private fun catchUp(draw: Double = 0.0) = GroupCatchUp(database.groupMemberDao(), database.groupRosterOutboxDao(), database.groupRemoveOutboxDao(), preferences, history, StorageClock { now }).apply {
        random = object : Random() {
            override fun nextBits(bitCount: Int) = Random.Default.nextBits(bitCount)

            override fun nextDouble() = draw
        }
    }

    private suspend fun member(did: String, addedAt: Long = NOW - 300 * DAY, leftAt: Long? = null, reason: String? = null, creator: String? = null) = database.groupMemberDao().insertMember(
        GroupMemberEntity(groupId = GROUP, groupDid = did, displayName = "Name", isSelf = did == OURS, addedAt = addedAt, leftAt = leftAt, leftReason = reason, adminDid = creator),
    )

    /** A group in which, while [BACK] was away, one member joined, one was removed and one left. */
    private suspend fun givenGroup(creator: String, ourAddedAt: Long = NOW - 300 * DAY) {
        member(OURS, ourAddedAt, creator = creator)
        member(BACK)
        member(JOINED, addedAt = NOW - 20 * DAY)
        member(REMOVED, leftAt = NOW - 15 * DAY, reason = "REMOVED")
        member(LEFT, leftAt = NOW - 10 * DAY, reason = "LEFT")
        member(LONG_GONE, leftAt = NOW - 200 * DAY, reason = "REMOVED")
    }

    private suspend fun rosters() = database.groupRosterOutboxDao().getAllQueued().map { it.recipientDid }

    private suspend fun removals() = database.groupRemoveOutboxDao().getAllQueued()

    @Test
    fun `the creator owes a member who is back the roster and what it missed, at one random moment soon`() = runTest {
        givenGroup(creator = OURS)

        catchUp().heard(OURS, BACK, LAST_HEARD)

        assertEquals(listOf(BACK), rosters())
        assertEquals(setOf(REMOVED, LEFT), removals().map { it.removedDid }.toSet())
        assertTrue(removals().all { it.recipientDid == BACK && it.ourGroupDid == OURS })
        val at = catchUp().due().first()
        assertTrue(at - NOW in CATCH_UP_MIN_DELAY_MS until CATCH_UP_MAX_DELAY_MS)
        assertEquals(setOf(at), (database.groupRosterOutboxDao().getAllQueued().map { it.queuedAt } + removals().map { it.queuedAt }).toSet())
    }

    @Test
    fun `about ten members of a large group answer, with the roster alone`() = runTest {
        givenGroup(creator = BACK, ourAddedAt = NOW - 5 * DAY)
        repeat(38) { member("did:key:zOther$it") }

        // 39 other members who are not the one that is back: ten of them is a chance of 0.256
        catchUp(draw = 0.26).heard(OURS, BACK, LAST_HEARD)
        assertEquals(emptyList<String>(), rosters())

        catchUp(draw = 0.25).heard(OURS, BACK, LAST_HEARD)
        assertEquals(listOf(BACK), rosters())
        assertTrue(removals().isEmpty())
    }

    @Test
    fun `nothing is owed to a removed member, to a stranger, or when nobody joined or left`() = runTest {
        givenGroup(creator = OURS)
        catchUp().heard(OURS, REMOVED, LAST_HEARD)
        catchUp().heard(OURS, "did:key:zStranger", LAST_HEARD)
        catchUp().heard("did:key:zContactChat", BACK, LAST_HEARD)

        listOf(JOINED, REMOVED, LEFT).forEach { deleteRow(it) }
        catchUp().heard(OURS, BACK, LAST_HEARD)

        assertEquals(emptyList<String>(), rosters())
        assertTrue(removals().isEmpty())
    }

    @Test
    fun `a member that may itself have missed a removal gives out no roster`() = runTest {
        givenGroup(creator = BACK, ourAddedAt = NOW - 100 * DAY)

        // An absence before this version, which kept no note of it, could have hidden the removal
        catchUp().heard(OURS, BACK, LAST_HEARD)

        assertEquals(emptyList<String>(), rosters())
    }

    @Test
    fun `the creator gives out nothing after a restore, or for a silence that was its own absence`() = runTest {
        givenGroup(creator = OURS)
        history.value = NOW - 60 * DAY
        catchUp().heard(OURS, BACK, LAST_HEARD)
        assertEquals(emptyList<String>(), rosters())

        history.value = null
        now += CATCH_UP_ABSENCE_MS + DAY
        catchUp().heard(OURS, BACK, LAST_HEARD)
        assertEquals(emptyList<String>(), rosters())
    }

    private fun deleteRow(did: String) = database.openHelper.writableDatabase.execSQL("DELETE FROM group_members WHERE group_did = '$did'")
}
