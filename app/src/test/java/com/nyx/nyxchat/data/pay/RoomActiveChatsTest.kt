package com.nyx.nyxchat.data.pay

import androidx.room.Room
import com.nyx.nyxchat.constants.AppConstants
import com.nyx.nyxchat.data.local.database.TestAppDatabase
import com.nyx.nyxchat.data.local.database.entity.ConversationEntity
import com.nyx.nyxchat.data.local.database.entity.DeviceEntity
import com.nyx.nyxchat.data.local.database.entity.GroupMemberEntity
import com.nyx.nyxchat.data.local.database.entity.MessageEntity
import com.nyx.nyxchat.data.local.database.entity.OwnDeviceEntity
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class RoomActiveChatsTest {
    private val database = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), TestAppDatabase::class.java).allowMainThreadQueries().build()
    private val chats = RoomActiveChats(database.conversationDao(), database.messageDao(), database.groupMemberDao(), database.deviceDao()) { 1_000L }

    @After
    fun tearDown() = database.close()

    private suspend fun chat(id: String, at: Long, type: String = "DIRECT", status: String = "ACTIVE", blocked: Boolean = false) = database.conversationDao().insertConversation(
        ConversationEntity(
            id = id,
            displayName = null,
            participants = """[{"userId":"own-$id","displayName":"","role":"MEMBER","joinedAt":0,"isCurrentUser":true},{"userId":"peer-$id","displayName":"","role":"MEMBER","joinedAt":0,"isCurrentUser":false}]""",
            timestamp = at,
            type = type,
            status = status,
            blocked = blocked,
        ),
    )

    private suspend fun wrote(chat: String, from: String, at: Long, status: String = "SENT") = database.messageDao().insertMessage(
        MessageEntity(id = "$chat-$at", wireId = "$chat-$at", conversationId = chat, senderId = from, content = "", timestamp = at, status = status, type = "TEXT"),
    )

    private suspend fun since() = chats.since(SINCE).map { it.own to it.peers }

    @Test
    fun `only live chats with traffic are named, and a peer only once we wrote to it from the DID the chat has now`() = runTest {
        chat("wrote", at = 890)
        wrote("wrote", "own-wrote", 800)
        chat("answered", at = 800)
        wrote("answered", "peer-answered", 800, status = "READ")
        chat("moved", at = 700)
        wrote("moved", "own-before-the-move", 700)
        chat("failed", at = 600)
        wrote("failed", "own-failed", 600, status = "FAILED")
        chat("quiet", at = SINCE - 1)
        chat("blocked", at = 900, blocked = true)
        chat("asked", at = 900, status = "PENDING")
        chat("expired", at = 900 - AppConstants.Invite.PENDING_REQUEST_TTL_MS, status = "PENDING")
        chat("whistle", at = 900, type = "WHISTLE")

        assertEquals(
            listOf("own-asked" to emptyList(), "own-wrote" to listOf("peer-wrote"), "own-answered" to emptyList(), "own-moved" to emptyList(), "own-failed" to emptyList()),
            since(),
        )
    }

    @Test
    fun `a group names the members who were there when we last wrote, and one we left names nobody`() = runTest {
        chat("group", at = 900, type = "GROUP")
        chat("left", at = 900, type = "GROUP", status = "CLOSED")
        wrote("group", "own", 800)
        listOf(
            GroupMemberEntity(groupId = "group", groupDid = "own", displayName = "", isSelf = true, addedAt = 0),
            GroupMemberEntity(groupId = "group", groupDid = "ana", displayName = "", addedAt = 0),
            GroupMemberEntity(groupId = "group", groupDid = "gone", displayName = "", addedAt = 0, leftAt = 500),
            GroupMemberEntity(groupId = "group", groupDid = "newcomer", displayName = "", addedAt = 850),
        ).forEach { database.groupMemberDao().insertMember(it) }

        assertEquals(listOf("own" to listOf("ana")), since())
    }

    @Test
    fun `a linked device names the DID of its own and no other`() = runTest {
        chat("chat", at = 900)
        wrote("chat", "own-chat", 800)
        chat("elsewhere", at = 800)
        database.deviceDao().putOwnDevice(OwnDeviceEntity(id = "phone", name = "", platform = "", main = true, linkOurDid = "", linkPeerDid = ""))
        database.deviceDao().putDevice(DeviceEntity(deviceDid = "device-chat", rootDid = "own-chat", ik = null, thisDevice = true))

        assertEquals(listOf("device-chat" to emptyList<String>()), since())
    }

    private companion object {
        const val SINCE = 500L
    }
}
