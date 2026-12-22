package com.nyx.nyxchat.data.repository

import com.nyx.nyxchat.data.local.database.dao.GroupMemberDao
import com.nyx.nyxchat.domain.devices.PeerDevices
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.model.Participant
import com.nyx.nyxchat.domain.model.ParticipantRole
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever

/** Whom a chat's control frames go to: each peer, and each linked device of a peer, one frame apiece. */
class ControlPartyTest {

    private val groupMemberDao: GroupMemberDao = mock()

    private val devices = object : PeerDevices {
        private val linked = mapOf("bob" to listOf("bob-phone", "bob-desktop"), "carol" to listOf("carol-tablet"))

        override suspend fun fanOut(roots: List<String>): Map<String, String> = LinkedHashMap<String, String>().also { all ->
            for (root in roots) {
                all[root] = root
                linked[root].orEmpty().forEach { all[it] = root }
            }
        }

        override suspend fun linkedOf(root: String): List<String> = linked[root].orEmpty()

        override suspend fun rootOf(did: String): String = did
    }

    private class Case(val name: String, val type: ConversationType, val status: ConversationStatus, val others: List<String>, val expected: List<String>?)

    @Test
    fun `a party names each peer and the devices of each, and none for a chat that carries no control frame`() = runTest {
        whenever(groupMemberDao.getOurGroupDid("chat")).thenReturn("us")
        whenever(groupMemberDao.getOtherMemberDids("chat")).thenReturn(listOf("bob", "dave", "carol"))

        listOf(
            Case("direct peer with two devices", ConversationType.DIRECT, ConversationStatus.ACTIVE, listOf("bob"), listOf("bob", "bob-phone", "bob-desktop")),
            Case("direct peer with none", ConversationType.DIRECT, ConversationStatus.ACTIVE, listOf("dave"), listOf("dave")),
            Case("group members and their devices", ConversationType.GROUP, ConversationStatus.ACTIVE, emptyList(), listOf("bob", "bob-phone", "bob-desktop", "dave", "carol", "carol-tablet")),
            Case("a closed chat", ConversationType.DIRECT, ConversationStatus.CLOSED, listOf("bob"), null),
            Case("a whistle", ConversationType.WHISTLE, ConversationStatus.ACTIVE, listOf("bob"), null),
        ).forEach { case ->
            val party = ControlParty.of(conversation(case), groupMemberDao, devices)

            assertEquals(case.name, case.expected, party?.recipients)
        }
    }

    private fun conversation(case: Case) = Conversation(
        id = "chat",
        name = "Chat",
        participants = listOf(Participant("us", "Me", null, ParticipantRole.MEMBER, 0L, true)) +
            case.others.map { Participant(it, it, null, ParticipantRole.MEMBER, 0L, false) },
        lastMessage = null,
        unreadCount = 0,
        isPinned = false,
        createdAt = 0L,
        updatedAt = 0L,
        type = case.type,
        status = case.status,
        avatarUrl = null,
    )
}
