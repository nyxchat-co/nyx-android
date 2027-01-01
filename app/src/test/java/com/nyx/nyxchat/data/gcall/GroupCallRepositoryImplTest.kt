package com.nyx.nyxchat.data.gcall

import androidx.room.Room
import com.nyx.nyxchat.TestNyxChatApplication
import com.nyx.nyxchat.data.local.database.TestAppDatabase
import com.nyx.nyxchat.data.local.database.entity.ConversationEntity
import com.nyx.nyxchat.data.local.database.entity.GroupMemberEntity
import com.nyx.nyxchat.domain.gcall.GroupCallMedia
import com.nyx.nyxchat.domain.gcall.GroupCallRules
import com.nyx.nyxchat.domain.gcall.GroupCallStart
import com.nyx.nyxchat.domain.gcall.GroupCallStatus
import com.nyx.nyxchat.domain.gcall.GroupRingKey
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** What the rows of the group calls say (`docs/protocols/group-calls.md`, "Ring wake" and "Group frames"). */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class)
class GroupCallRepositoryImplTest {

    private companion object {
        const val GROUP = "group-1"
        const val BOB = "did:peer:2.EzBob"
        const val CAROL = "did:peer:2.EzCarol"
        const val NOW = 1_800_000_000_000L
    }

    private val database = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), TestAppDatabase::class.java).allowMainThreadQueries().build()
    private val calls = GroupCallRepositoryImpl({ database.groupCallDao() }, { database.groupRingKeyDao() })

    @Before
    fun setUp() = runTest {
        for (id in listOf(GROUP, "group-2")) database.conversationDao().insertConversation(ConversationEntity(id = id, displayName = "", participants = "[]", timestamp = 1_000, type = "GROUP"))
    }

    @After
    fun tearDown() = database.close()

    private suspend fun record(callId: String, receivedAt: Long, groupId: String = GROUP, ownStart: Boolean = false) {
        calls.record(GroupCallStart(groupId, callId, ByteArray(32), GroupCallMedia.AUDIO), "did:peer:2.EzBob", receivedAt, receivedAt, ownStart)
    }

    @Test
    fun `only another open call of the group whose ring may have followed ours is a later one`() = runTest {
        record("ours", NOW, ownStart = true)
        record("our older one", NOW - GroupCallRules.RING_SPREAD_MAX_MS - 1, ownStart = true)
        record("older", NOW - GroupCallRules.RING_SPREAD_MAX_MS - 1)
        record("other group", NOW + 1, groupId = "group-2")
        record("ended", NOW + 1)
        calls.end("ended", NOW + 2)
        assertEquals(false, calls.hasLaterLive(GROUP, "ours", NOW))

        val within = NOW - GroupCallRules.RING_SPREAD_MAX_MS
        for ((later, receivedAt, ownStart) in listOf(Triple("after", NOW, false), Triple("within the spread", within, false), Triple("another device of ours", within, true))) {
            record(later, receivedAt, ownStart = ownStart)
            assertEquals(later, true, calls.hasLaterLive(GROUP, "ours", NOW))
            calls.end(later, NOW + 2)
        }
    }

    @Test
    fun `a ring key kept under a number far ahead gives way to the next one, and any other stays over a lower number`() = runTest {
        for (did in listOf(BOB, CAROL)) database.groupMemberDao().insertMember(GroupMemberEntity(groupId = GROUP, groupDid = did, displayName = "", isSelf = false, addedAt = 1_000, addedByDid = null))
        val latest = NOW + GroupCallRules.RING_KEY_MAX_AHEAD_MS
        suspend fun store(did: String, byte: Int, n: Long, upTo: Long = latest) = calls.storeRingKey(GROUP, did, GroupRingKey(GROUP, ByteArray(32) { byte.toByte() }, n), upTo)
        // Kept before such a number was refused
        store(BOB, 1, latest + 1, upTo = Long.MAX_VALUE)
        store(CAROL, 2, NOW)

        store(BOB, 3, NOW)
        store(CAROL, 4, NOW - 1)

        assertEquals(listOf(3, 2), listOf(BOB, CAROL).map { calls.ringKeyOf(GROUP, it)?.first()?.toInt() })
    }

    @Test
    fun `a call whose room has expired ends and loses its secret, a younger one stays open and an earlier end keeps its time`() = runTest {
        val before = NOW - GroupCallRules.ROOM_LIFETIME_MS
        record("expired", before - 1)
        record("young", before)
        record("ended", before - 1)
        calls.end("ended", before + 5)

        calls.expire(before, NOW)

        val rows = listOf("expired", "young", "ended").map { calls.get(it)!! }
        assertEquals(listOf(GroupCallStatus.ENDED, GroupCallStatus.LIVE, GroupCallStatus.ENDED), rows.map { it.status })
        assertEquals(listOf(true, false, true), rows.map { it.secret == null })
        assertEquals(listOf(NOW, null, before + 5), rows.map { it.endedAtMs })
    }
}
