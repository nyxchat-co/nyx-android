package com.nyx.nyxchat.data.repository

import androidx.room.Room
import com.nyx.nyxchat.constants.AppConstants.Group.CATCH_UP_ABSENCE_MS
import com.nyx.nyxchat.constants.AppConstants.Group.CATCH_UP_LOOK_BACK_MS
import com.nyx.nyxchat.constants.AppConstants.Group.CATCH_UP_MAX_DELAY_MS
import com.nyx.nyxchat.constants.AppConstants.Group.CATCH_UP_MIN_DELAY_MS
import com.nyx.nyxchat.data.attachments.transfer.InMemoryAutoDownloadPreferences
import com.nyx.nyxchat.data.backup.FakeHistory
import com.nyx.nyxchat.data.local.database.TestAppDatabase
import com.nyx.nyxchat.data.local.database.entity.ConversationEntity
import com.nyx.nyxchat.data.local.database.entity.GroupLeaveOutboxEntity
import com.nyx.nyxchat.data.local.database.entity.GroupMemberEntity
import com.nyx.nyxchat.data.local.database.entity.MessageEntity
import com.nyx.nyxchat.data.local.preferences.AutoDownloadPreferences
import com.nyx.nyxchat.domain.storage.StorageClock
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.doThrow
import org.mockito.kotlin.mock
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import kotlin.random.Random

@OptIn(ExperimentalCoroutinesApi::class)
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
    private fun catchUp(draw: Double = 0.0, notes: AutoDownloadPreferences = preferences) = GroupCatchUp(database.groupMemberDao(), database.groupRosterOutboxDao(), database.groupRemoveOutboxDao(), database.groupLeaveOutboxDao(), database.messageDao(), notes, history, StorageClock { now }).apply {
        random = object : Random() {
            override fun nextBits(bitCount: Int) = Random.Default.nextBits(bitCount)

            override fun nextDouble() = draw
        }
    }

    private suspend fun member(did: String, addedAt: Long = NOW - 300 * DAY, leftAt: Long? = null, reason: String? = null, creator: String? = null, movedTo: String? = null, addedBy: String? = null) = database.groupMemberDao().insertMember(
        GroupMemberEntity(groupId = GROUP, groupDid = did, displayName = "Name", isSelf = did == OURS, addedAt = addedAt, addedByDid = addedBy, leftAt = leftAt, leftReason = reason, adminDid = creator, movedTo = movedTo),
    )

    /** A group in which, while [BACK] was away, one member joined, one was removed and one left. */
    private suspend fun givenGroup(creator: String, ourAddedAt: Long = NOW - 300 * DAY, addedBy: String? = null) {
        member(OURS, ourAddedAt, creator = creator, addedBy = addedBy)
        member(BACK)
        member(JOINED, addedAt = NOW - 30 * DAY)
        member(REMOVED, leftAt = NOW - 28 * DAY, reason = "REMOVED")
        member(LEFT, leftAt = NOW - 25 * DAY, reason = "LEFT")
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
    fun `an admin who was handed the group sends the removals only to a member who said they know`() = runTest {
        // Somebody added us, so the group we are the admin of was handed to us
        givenGroup(creator = OURS, addedBy = BACK)

        catchUp().heard(OURS, BACK, LAST_HEARD)
        assertEquals(listOf(BACK), rosters())
        assertTrue(removals().isEmpty())

        database.groupMemberDao().markKnowsUsAdmin(OURS, BACK)
        catchUp().heard(OURS, BACK, LAST_HEARD)
        assertEquals(setOf(REMOVED, LEFT), removals().map { it.removedDid }.toSet())
    }

    @Test
    fun `a member's first mark brings them the removals of a group that was handed to us, at a random moment soon`() = runTest {
        givenGroup(creator = OURS, addedBy = BACK)

        val catchUp = catchUp()
        catchUp.marked(OURS, BACK)

        assertEquals(setOf(REMOVED, LONG_GONE), removals().map { it.removedDid }.toSet())
        assertTrue(removals().all { it.recipientDid == BACK && it.ourGroupDid == OURS })
        val at = catchUp.due().first()
        assertTrue(at - NOW in CATCH_UP_MIN_DELAY_MS until CATCH_UP_MAX_DELAY_MS)
        assertEquals(emptyList<String>(), rosters())
    }

    @Test
    fun `a mark brings nothing in a group we created or do not administer`() = runTest {
        givenGroup(creator = OURS)
        catchUp().marked(OURS, BACK)
        assertTrue("we created it", removals().isEmpty())

        database.clearAllTables()
        givenGroup(creator = BACK, addedBy = BACK)
        catchUp().marked(OURS, BACK)

        assertTrue(removals().isEmpty())
    }

    @Test
    fun `a leave that is held is due when its time comes, and so is one somebody else queues`() = runTest {
        database.groupLeaveOutboxDao().enqueue(
            listOf(
                GroupLeaveOutboxEntity(groupId = GROUP, recipientDid = BACK, ourGroupDid = OURS, queuedAt = NOW, notBefore = NOW + 90_000),
                GroupLeaveOutboxEntity(groupId = GROUP, recipientDid = JOINED, ourGroupDid = OURS, queuedAt = NOW),
            ),
        )
        val catchUp = catchUp()

        // The held leave is the first to come; another is queued by somebody else while it is taken
        val due = catchUp.due().onEach { if (it == NOW + 90_000) catchUp.wakeAt(NOW + 5_000) }.take(2).toList()

        assertEquals(listOf(NOW + 90_000, NOW + 5_000), due)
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

    @Test
    fun `this device is just back for a month after an absence of its own, and never after the update that brings the notes`() = runTest {
        assertFalse(catchUp().isJustBack())

        now += CATCH_UP_ABSENCE_MS
        assertTrue(catchUp().isJustBack())

        repeat(2) {
            now += CATCH_UP_LOOK_BACK_MS / 2
            catchUp().isJustBack()
        }
        assertFalse(catchUp().isJustBack())
    }

    /** Everybody in a group of 100 writes once in five weeks, and nothing tells a member who was there and only read from one who was away. */
    @Test
    fun `a quiet member is told of a change once, by the creator alone when nobody joined, and not while the mediator still holds it`() = runTest {
        val quiet = (1..98).map { "did:key:zQuiet$it" }
        member(OURS, creator = OURS)
        quiet.forEach { member(it) }
        givenMessages(quiet, NOW - 35 * DAY)
        val catchUp = catchUp()
        val held = CompletableDeferred<Unit>()
        val due = mutableListOf<Long>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            catchUp.due().collect {
                due += it
                held.await()
            }
        }

        // Somebody left ten days ago
        member(LEFT, leftAt = NOW - 10 * DAY, reason = "LEFT")
        quiet.forEach { catchUp.heard(OURS, it, NOW - 35 * DAY) }
        assertEquals("the leave waits for them at the mediator", 0, rosters().size + removals().size)

        // Somebody else was removed 33 days ago: one frame to each of the 98, with no member list
        member(REMOVED, leftAt = NOW - 33 * DAY, reason = "REMOVED")
        quiet.forEach { catchUp.heard(OURS, it, NOW - 35 * DAY) }
        assertEquals(emptyList<String>(), rosters())
        assertEquals(quiet.map { it to REMOVED }.toSet(), removals().map { it.recipientDid to it.removedDid }.toSet())
        assertEquals(98, removals().size)
        held.complete(Unit)
        assertEquals("no due time is lost while a sweep runs", 98, due.size)

        // Five weeks later they write again, and have been told
        database.openHelper.writableDatabase.execSQL("DELETE FROM group_remove_outbox")
        givenMessages(quiet, NOW)
        now += 20 * DAY
        catchUp.isJustBack()
        now += 15 * DAY
        quiet.forEach { catchUp.heard(OURS, it, NOW) }
        assertEquals(0, rosters().size + removals().size)
    }

    @Test
    fun `a removal names a member who moved by the did the one who is back still knows`() = runTest {
        givenGroup(creator = OURS)
        member("did:key:zOld", leftAt = NOW - 30 * DAY, reason = "MOVED", movedTo = "did:key:zNew")
        member("did:key:zNew", leftAt = NOW - 5 * DAY, reason = "REMOVED")
        member("did:key:zOldBack", leftAt = NOW - 30 * DAY, reason = "MOVED", movedTo = BACK)
        member("did:key:zOldHere", leftAt = NOW - 30 * DAY, reason = "MOVED", movedTo = "did:key:zHere")
        member("did:key:zHere")

        catchUp().heard(OURS, BACK, LAST_HEARD)

        assertEquals(setOf(REMOVED, LEFT, "did:key:zOld"), removals().map { it.removedDid }.toSet())
    }

    @Test
    fun `a member who joined after somebody moved is not told of the did it moved from`() = runTest {
        member(OURS, creator = OURS)
        member(BACK, addedAt = NOW - 45 * DAY)
        member("did:key:zOld", leftAt = NOW - 50 * DAY, reason = "MOVED", movedTo = "did:key:zNew")
        member("did:key:zNew", leftAt = NOW - 30 * DAY, reason = "REMOVED")

        catchUp().heard(OURS, BACK, LAST_HEARD)

        assertEquals(listOf("did:key:zNew"), removals().map { it.removedDid })
    }

    @Test
    fun `a device that does not know the creator, or cannot read its own notes, stays silent`() = runTest {
        givenGroup(creator = BACK, ourAddedAt = NOW - 5 * DAY)
        database.openHelper.writableDatabase.execSQL("UPDATE group_members SET admin_did = NULL")
        catchUp().heard(OURS, BACK, LAST_HEARD)
        assertEquals(emptyList<String>(), rosters())

        database.openHelper.writableDatabase.execSQL("UPDATE group_members SET admin_did = '$OURS' WHERE is_self = 1")
        catchUp(notes = mock { on { getString(any()) } doThrow IllegalStateException("locked") }).heard(OURS, BACK, LAST_HEARD)
        assertEquals(emptyList<String>(), rosters())
        assertTrue(removals().isEmpty())
    }

    /** The last message of each of [members] in the group, sent at [at]. */
    private suspend fun givenMessages(members: List<String>, at: Long) {
        database.conversationDao().insertConversation(
            ConversationEntity(id = GROUP, displayName = "Group", participants = "[]", timestamp = at, type = "GROUP"),
        )
        members.forEach {
            database.messageDao().insertMessage(MessageEntity(id = "$it-$at", wireId = "$it-$at", conversationId = GROUP, senderId = it, content = "hi", timestamp = at, status = "DELIVERED", type = "TEXT"))
        }
    }

    private fun deleteRow(did: String) = database.openHelper.writableDatabase.execSQL("DELETE FROM group_members WHERE group_did = '$did'")
}
