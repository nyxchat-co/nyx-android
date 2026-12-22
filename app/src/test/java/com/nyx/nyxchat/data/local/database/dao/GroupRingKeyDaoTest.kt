package com.nyx.nyxchat.data.local.database.dao

import androidx.room.Room
import com.nyx.nyxchat.data.local.database.TestAppDatabase
import com.nyx.nyxchat.data.local.database.entity.ConversationEntity
import com.nyx.nyxchat.data.local.database.entity.DeviceEntity
import com.nyx.nyxchat.data.local.database.entity.GroupMemberEntity
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** The ring keys members handed us (`docs/protocols/group-calls.md`, "Ring wake"): a higher `n` only, and only of DIDs on the roster. */
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class GroupRingKeyDaoTest {

    private companion object {
        const val GROUP = "group-1"
        const val BOB = "did:peer:2.EzBob"
        const val BOB_PHONE = "did:peer:2.EzBobPhone"
        const val CAROL = "did:peer:2.EzCarol"
    }

    private lateinit var database: TestAppDatabase
    private lateinit var dao: GroupRingKeyDao

    @Before
    fun setup() = runTest {
        database = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), TestAppDatabase::class.java).allowMainThreadQueries().build()
        dao = database.groupRingKeyDao()
        database.conversationDao().insertConversation(ConversationEntity(id = GROUP, displayName = "Group", participants = "[]", timestamp = 1_000, type = "GROUP"))
        for (did in listOf(BOB, CAROL)) database.groupMemberDao().insertMember(GroupMemberEntity(groupId = GROUP, groupDid = did, displayName = did, isSelf = false, addedAt = 1_000L, addedByDid = null))
        database.deviceDao().putDevice(DeviceEntity(deviceDid = BOB_PHONE, rootDid = BOB, ik = null))
    }

    @After
    fun tearDown() {
        database.close()
    }

    private fun key(byte: Int) = ByteArray(32) { byte.toByte() }

    private suspend fun keyOf(did: String) = dao.keyOf(GROUP, did)?.first()?.toInt()

    @Test
    fun `a key is kept over a lower n only`() = runTest {
        dao.store(GROUP, BOB, key(1), 5)
        dao.store(GROUP, BOB, key(2), 5)
        dao.store(GROUP, BOB, key(3), 4)
        assertEquals(1, keyOf(BOB))

        dao.store(GROUP, BOB, key(4), 6)
        assertEquals(4, keyOf(BOB))
    }

    @Test
    fun `the key of a member that left or of a device unlinked rings nobody and is forgotten`() = runTest {
        listOf(BOB, BOB_PHONE, CAROL).forEach { dao.store(GROUP, it, key(1), 1) }
        dao.store(GROUP, "did:peer:2.EzStranger", key(1), 1)

        database.groupMemberDao().markLeft(GROUP, CAROL, 2_000L, "LEFT")
        database.deviceDao().putDevice(DeviceEntity(deviceDid = BOB_PHONE, rootDid = BOB, ik = null, retiredAt = 2_000L))
        val rung = listOf(BOB, BOB_PHONE, CAROL).associateWith { keyOf(it) }
        dao.prune(GROUP)
        dao.store(GROUP, CAROL, key(2), 2)
        database.groupMemberDao().insertMember(GroupMemberEntity(groupId = GROUP, groupDid = "did:peer:2.EzStranger", displayName = "", isSelf = false, addedAt = 3_000L, addedByDid = null))

        assertEquals(mapOf(BOB to 1, BOB_PHONE to null, CAROL to null), rung)
        assertEquals(null, keyOf("did:peer:2.EzStranger"))
    }
}
