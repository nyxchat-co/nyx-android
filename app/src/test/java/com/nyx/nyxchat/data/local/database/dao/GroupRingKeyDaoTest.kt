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
        const val OURS = "did:peer:2.EzOurs"
        const val BOB = "did:peer:2.EzBob"
        const val BOB_PHONE = "did:peer:2.EzBobPhone"
        const val CAROL = "did:peer:2.EzCarol"
        const val OUR_TABLET = "did:peer:2.EzOurTablet"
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

    @Test
    fun `a new key of ours is owed to everyone again, and so is any key to a DID with a new session`() = runTest {
        suspend fun sent() = dao.rows(GROUP).associate { it.did to it.sentN }
        dao.renew(GROUP, OURS, key(1), 5)
        dao.store(GROUP, BOB, key(9), 1)
        listOf(BOB, CAROL).forEach { dao.markSent(GROUP, it, 5) }

        assertEquals(1, dao.clearSent(BOB))
        assertEquals(0, dao.clearSent(BOB))
        assertEquals(mapOf(OURS to null, BOB to null, CAROL to 5L), sent())

        dao.renew(GROUP, OURS, key(2), 6)

        assertEquals(mapOf(OURS to null, BOB to null, CAROL to null), sent())
        assertEquals("a member's own key stays", 9, keyOf(BOB))
        assertEquals(2, dao.rows(GROUP).single { it.did == OURS }.key?.first()?.toInt())
    }

    @Test
    fun `our keys are taken back, those under this linked device's DID too, and those of members stay`() = runTest {
        database.groupMemberDao().insertMember(GroupMemberEntity(groupId = GROUP, groupDid = OURS, displayName = "", isSelf = true, addedAt = 1_000L))
        database.deviceDao().putDevice(DeviceEntity(deviceDid = OUR_TABLET, rootDid = OURS, ik = null, thisDevice = true))
        dao.renew(GROUP, OURS, key(1), 5)
        dao.store(GROUP, OUR_TABLET, key(2), 7)
        dao.store(GROUP, BOB, key(9), 1)
        dao.store(GROUP, BOB_PHONE, key(8), 1)

        assertEquals(2, dao.withdraw())
        assertEquals(0, dao.withdraw())
        assertEquals(listOf(null, null, 9, 8), listOf(OURS, OUR_TABLET, BOB, BOB_PHONE).map { keyOf(it) })
        assertEquals(5L, dao.rows(GROUP).single { it.did == OURS }.n)
    }

    @Test
    fun `a pruned group keeps the row of a leaver that was sent our key until it is deleted`() = runTest {
        dao.markSent(GROUP, CAROL, 5)
        database.groupMemberDao().markLeft(GROUP, CAROL, 2_000L, "LEFT")

        dao.prune(GROUP)
        assertEquals(listOf(CAROL), dao.rows(GROUP).map { it.did })

        dao.delete(GROUP, listOf(CAROL))
        assertEquals(emptyList<String>(), dao.rows(GROUP).map { it.did })
    }
}
