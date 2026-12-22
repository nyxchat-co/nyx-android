package com.nyx.nyxchat.data.websocket

import com.nyx.nyxchat.data.local.database.dao.ConversationDao
import com.nyx.nyxchat.data.local.database.mapper.ConversationMapper
import com.nyx.nyxchat.data.ratchet.RatchetWire
import com.nyx.nyxchat.domain.control.ChatDeleteCodec
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.model.DidCommTypes
import com.nyx.nyxchat.domain.model.Participant
import com.nyx.nyxchat.domain.model.ParticipantRole
import dagger.Lazy
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class BlockedInboundTest {

    private companion object {
        const val OUR_DID = "did:peer:2.Ez6LSourDid"
        const val PEER_DID = "did:peer:2.Ez6LSpeerDid"
        const val OTHER_DID = "did:peer:2.Ez6LSotherDid"
    }

    private val conversationDao: ConversationDao = mock()
    private val blocked = BlockedInbound(Lazy { conversationDao })

    private fun message(type: String, from: String = PEER_DID) = """{"id":"m","type":"$type","from":"$from","to":["$OUR_DID"],"body":"x"}"""

    private suspend fun contact(blocked: Boolean) {
        val entity = ConversationMapper.toEntity(
            Conversation(
                id = "c",
                name = "Peer",
                participants = listOf(participant(OUR_DID, true), participant(PEER_DID, false)),
                lastMessage = null,
                unreadCount = 0,
                isPinned = false,
                createdAt = 0L,
                updatedAt = 0L,
                type = ConversationType.DIRECT,
                status = ConversationStatus.ACTIVE,
                avatarUrl = null,
                blocked = blocked,
            ),
        )
        whenever(conversationDao.findDirectConversationCandidates(PEER_DID)).thenReturn(listOf(entity))
        whenever(conversationDao.findDirectConversationCandidates(OTHER_DID)).thenReturn(emptyList())
    }

    private fun participant(did: String, isCurrentUser: Boolean) = Participant(
        userId = did,
        displayName = "Name",
        avatarUrl = null,
        role = ParticipantRole.MEMBER,
        joinedAt = 0L,
        isCurrentUser = isCurrentUser,
    )

    @Test
    fun `a blocked contact's content is dropped and its session messages are kept`() = runTest {
        contact(blocked = true)
        val cases = mapOf(
            DidCommTypes.CHAT_MESSAGE to true,
            DidCommTypes.ATTACHMENT to true,
            DidCommTypes.DELIVERED to true,
            "https://didcomm.org/navia/1.0/reaction" to true,
            "https://didcomm.org/navia/1.0/message-edit" to true,
            "https://didcomm.org/navia/1.0/message-delete" to true,
            DidCommTypes.PROFILE to true,
            DidCommTypes.GROUP_INFO to true,
            ChatDeleteCodec.TYPE_CHAT_DELETE to false,
            RatchetWire.TYPE_HELLO to false,
            RatchetWire.TYPE_INIT to false,
        )
        for ((type, dropped) in cases) {
            assertEquals(type, dropped, blocked.drops(message(type)))
        }
    }

    @Test
    fun `a blocked contact is dropped whichever of our DIDs it writes to`() = runTest {
        contact(blocked = true)
        val toAnotherDid = """{"id":"m","type":"${DidCommTypes.CHAT_MESSAGE}","from":"$PEER_DID","to":["$OTHER_DID"],"body":"x"}"""
        assertEquals(true, blocked.drops(toAnotherDid))
    }

    @Test
    fun `nothing is dropped from a contact who is not blocked or from a sender with no conversation`() = runTest {
        contact(blocked = false)
        assertEquals(false, blocked.drops(message(DidCommTypes.CHAT_MESSAGE)))
        assertEquals(false, blocked.drops(message(DidCommTypes.CHAT_MESSAGE, from = OTHER_DID)))
    }
}
