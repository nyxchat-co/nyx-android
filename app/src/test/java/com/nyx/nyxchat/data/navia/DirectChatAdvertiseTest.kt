package com.nyx.nyxchat.data.navia

import com.nyx.nyxchat.CallTokenKat
import com.nyx.nyxchat.data.local.database.dao.ConversationDao
import com.nyx.nyxchat.data.local.database.mapper.ConversationMapper
import com.nyx.nyxchat.data.repository.ReceiveDidAttributesReader
import com.nyx.nyxchat.data.websocket.WebSocketManager
import com.nyx.nyxchat.data.websocket.control.ControlCorrelator
import com.nyx.nyxchat.data.websocket.control.MediatorControlClient
import com.nyx.nyxchat.data.websocket.control.MediatorSession
import com.nyx.nyxchat.data.whistle.NoMailboxDids
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.model.Participant
import com.nyx.nyxchat.domain.model.ParticipantRole
import com.nyx.nyxchat.domain.push.repository.BackgroundDeliverySettingRepository
import com.nyx.nyxchat.domain.websocket.model.AdvertiseRequest
import com.nyx.nyxchat.domain.websocket.model.MediatorFeature
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.doSuspendableAnswer
import org.mockito.kotlin.mock
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** What the DID of a direct chat says to the mediator, from its row to the bytes of the frame: without it nobody's one-to-one call rings. */
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class DirectChatAdvertiseTest {

    /** The body the DID of an ACTIVE chat muted until [mutedUntil] is advertised with, null when nothing goes out. */
    private suspend fun TestScope.advertised(naviaOpen: Boolean, mutedUntil: Long? = null): String? {
        var frame: JSONObject? = null
        val correlator = ControlCorrelator().apply { onAuthenticated(1, MediatorSession(nonce = "n", features = setOf(MediatorFeature.PUSH, MediatorFeature.CALL))) }
        val navia: NaviaManager = mock {
            onBlocking { callVerifierIfOpen(US, PEER) } doSuspendableAnswer { if (naviaOpen) CallTokenKat.aliceRingsBob.verifier else throw NaviaClosedException() }
            onBlocking { packDirectIfOpen(any(), any(), any()) } doSuspendableAnswer { call -> "packed".also { frame = JSONObject(call.getArgument<String>(0)) } }
        }
        val socket: WebSocketManager = mock { onBlocking { sendOnConnection(any(), any()) } doSuspendableAnswer { true.also { correlator.onAck(1, listOf(frame!!.getString("id"))) } } }
        val row = Conversation(
            id = "c",
            name = "Peer",
            participants = listOf(participant(US, ours = true), participant(PEER, ours = false)),
            lastMessage = null,
            unreadCount = 0,
            isPinned = false,
            createdAt = 0,
            updatedAt = 0,
            type = ConversationType.DIRECT,
            status = ConversationStatus.ACTIVE,
            avatarUrl = null,
            mutedUntil = mutedUntil,
        )
        val conversations: ConversationDao = mock { onBlocking { findAnyConversationCandidates(US) } doReturn listOf(ConversationMapper.toEntity(row)) }
        MediatorAuthAdvertiser(
            controlClient = MediatorControlClient(correlator, dagger.Lazy { socket }, navia, mock(), lockDeadlineCheck = { false }),
            attributes = dagger.Lazy { ReceiveDidAttributesReader(conversations, mock()) },
            backgroundDelivery = mock<BackgroundDeliverySettingRepository> { onBlocking { isOn() } doReturn true },
            navia = navia,
            mailboxDids = NoMailboxDids,
            mailboxLinks = dagger.Lazy { mock() },
            scope = backgroundScope,
        ).advertise(US, AdvertiseRequest.Changed)
        return frame?.getJSONObject("body")?.toString()
    }

    @Test
    fun `the DID of a direct chat stays callable with its peer's verifier and rings unless muted, and says nothing while Navia is closed`() = runTest {
        val auth = CallTokenKat.aliceRingsBob.verifierB64Url
        fun body(wake: String) = """{"class":"chat","wake":[$wake],"call":true,"call_auth":"$auth","session":"n"}"""

        assertEquals("open", body(""""message","ring""""), advertised(naviaOpen = true))
        assertEquals("muted for an hour", body(""""message""""), advertised(naviaOpen = true, mutedUntil = System.currentTimeMillis() + 3_600_000))
        assertEquals("muted", body(""), advertised(naviaOpen = true, mutedUntil = Conversation.MUTED_ALWAYS))
        assertEquals("closed", null, advertised(naviaOpen = false))
    }

    private fun participant(did: String, ours: Boolean) = Participant(did, "", null, ParticipantRole.MEMBER, joinedAt = 0, isCurrentUser = ours)

    private companion object {
        const val US = "did:peer:2.EzUs"
        const val PEER = "did:peer:2.EzPeer"
    }
}
