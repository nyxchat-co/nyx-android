package com.nyx.nyxchat.data.repository

import com.nyx.nyxchat.constants.AppConstants
import com.nyx.nyxchat.data.local.database.dao.ConversationDao
import com.nyx.nyxchat.data.local.database.dao.GroupMemberDao
import com.nyx.nyxchat.data.local.database.dao.RingFact
import com.nyx.nyxchat.data.local.database.entity.ConversationEntity
import com.nyx.nyxchat.data.local.database.entity.GroupMemberEntity
import com.nyx.nyxchat.data.local.database.mapper.ConversationMapper
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.model.Participant
import com.nyx.nyxchat.domain.model.ParticipantRole
import com.nyx.nyxchat.domain.websocket.model.AdvertiseAttrs
import com.nyx.nyxchat.domain.websocket.model.AdvertiseRequest
import com.nyx.nyxchat.domain.websocket.model.DidClass
import com.nyx.nyxchat.domain.websocket.model.ReceiveDidSource
import com.nyx.nyxchat.domain.websocket.model.WakeType
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Tests for [ReceiveDidAttributesReader]: what one advertise of one of our DIDs says, worked out
 * from Room at the moment the writer asks (`docs/protocols/push.md`, "Advertise attributes and hints" table).
 *
 * Robolectric supplies the real org.json behind the participants' serialisation.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class ReceiveDidAttributesReaderTest {

    private companion object {
        const val OUR_DID = "did:peer:2.Ez6LSourDid"
        const val PEER_DID = "did:peer:2.Ez6LSpeerDid"
        const val MOVING_TO = "did:peer:2.Ez6LSmovingTo"
        const val GROUP_ID = "group-1"
        const val NOW = 10_000_000_000L
    }

    private val conversationDao: ConversationDao = mock()
    private val groupMemberDao: GroupMemberDao = mock()
    private val reader = ReceiveDidAttributesReader(conversationDao, groupMemberDao) { NOW }

    /** An ACTIVE DIRECT DID of a contact we have not blocked is callable and takes a ring wake unless it is always muted (`docs/protocols/calls.md`, "Mediator control plane"). */
    private fun callable(attrs: AdvertiseAttrs, wake: Set<WakeType> = attrs.wake + WakeType.RING) = attrs.copy(call = true, callPeer = PEER_DID, wake = wake)

    @Before
    fun setUp() = runTest {
        whenever(conversationDao.findAnyConversationCandidates(any())).thenReturn(emptyList())
        whenever(groupMemberDao.findAllRowsByGroupDid(any())).thenReturn(emptyList())
    }

    // a DID coming into use

    @Test
    fun `an opening DID carries its class and accepts a message wake, whatever Room holds`() = runTest {
        for (didClass in DidClass.entries) {
            assertEquals(AdvertiseAttrs.of(didClass), reader.attributesFor(OUR_DID, AdvertiseRequest.Opening(didClass)))
        }
    }

    @Test
    fun `a new did that our unconfirmed move names reads the attributes of the chat it will carry, and is no closing one`() = runTest {
        val moving = ReceiveDidAttributesReader(conversationDao, groupMemberDao, pendingOldOf = { if (it == MOVING_TO) OUR_DID else null }, now = { NOW })
        stored(row(ConversationType.DIRECT, ConversationStatus.ACTIVE, muted = true))

        val muted = callable(AdvertiseAttrs.of(DidClass.CHAT, muted = true), wake = emptySet())
        assertEquals(muted, moving.attributesFor(MOVING_TO, AdvertiseRequest.Listed(ReceiveDidSource.CONVERSATION)))
        assertEquals(muted, moving.attributesFor(MOVING_TO, AdvertiseRequest.Changed))
        assertEquals(AdvertiseAttrs.CLOSING, reader.attributesFor(MOVING_TO, AdvertiseRequest.Changed))
    }

    // the pass: invite source

    @Test
    fun `an invite DID is class connection and wakes for a message`() = runTest {
        assertEquals(AdvertiseAttrs.of(DidClass.CONNECTION), listed(ReceiveDidSource.INVITE))
    }

    @Test
    fun `an invite DID whose accept is still finishing on a PENDING row stays class connection`() = runTest {
        stored(row(ConversationType.DIRECT, ConversationStatus.PENDING, createdAt = NOW))

        assertEquals(AdvertiseAttrs.of(DidClass.CONNECTION), listed(ReceiveDidSource.INVITE))
    }

    @Test
    fun `an invite DID whose conversation went ACTIVE is advertised as that conversation`() = runTest {
        stored(row(ConversationType.DIRECT, ConversationStatus.ACTIVE, muted = true))

        assertEquals(callable(AdvertiseAttrs.of(DidClass.CHAT, muted = true), wake = emptySet()), listed(ReceiveDidSource.INVITE))
    }

    // the pass: conversation source

    @Test
    fun `our DID on an ACTIVE DIRECT conversation is class chat, without a wake while muted`() = runTest {
        stored(row(ConversationType.DIRECT, ConversationStatus.ACTIVE))
        assertEquals(callable(AdvertiseAttrs.of(DidClass.CHAT)), listed(ReceiveDidSource.CONVERSATION))

        stored(row(ConversationType.DIRECT, ConversationStatus.ACTIVE, muted = true))
        assertEquals(callable(AdvertiseAttrs.of(DidClass.CHAT, muted = true), wake = emptySet()), listed(ReceiveDidSource.CONVERSATION))
    }

    @Test
    fun `a direct chat rings only while it is neither muted nor hidden`() = runTest {
        // (mutedUntil, hidden) to the wake types; call stays true in every row
        val table = listOf(
            Triple(null, false, setOf(WakeType.MESSAGE, WakeType.RING)),
            Triple(NOW - 1, false, setOf(WakeType.MESSAGE, WakeType.RING)),
            Triple(NOW, false, setOf(WakeType.MESSAGE, WakeType.RING)),
            Triple(NOW + 3_600_000, false, setOf(WakeType.MESSAGE)),
            Triple(null, true, setOf(WakeType.MESSAGE)),
            Triple(NOW + 3_600_000, true, setOf(WakeType.MESSAGE)),
            Triple(Conversation.MUTED_ALWAYS, false, emptySet()),
            Triple(Conversation.MUTED_ALWAYS, true, emptySet()),
        )
        for ((mutedUntil, hidden, wake) in table) {
            stored(row(ConversationType.DIRECT, ConversationStatus.ACTIVE).copy(mutedUntil = mutedUntil, isHidden = hidden))
            val attrs = listed(ReceiveDidSource.CONVERSATION)
            assertEquals("mutedUntil=$mutedUntil hidden=$hidden", wake, attrs?.wake)
            assertEquals(true, attrs?.call)
        }
    }

    @Test
    fun `a timed mute is a ring pass change when it runs out, a first look is not one`() {
        val facts = listOf(RingFact("a", NOW + 1_000, false), RingFact("b", null, true), RingFact("c", null, false))
        val first = ringPass(emptyMap(), facts, NOW)
        assertEquals(emptyList<String>(), first.changed)
        assertEquals(NOW + 1_000, first.nextExpiry)

        val later = ringPass(first.rings, facts, NOW + 1_000)
        assertEquals(listOf("a"), later.changed)
        assertNull(later.nextExpiry)

        val unhidden = ringPass(later.rings, listOf(RingFact("b", null, false)), NOW + 2_000)
        assertEquals(listOf("b"), unhidden.changed)
    }

    @Test
    fun `our DID on a PENDING DIRECT conversation is class connection until the invite TTL ends`() = runTest {
        stored(row(ConversationType.DIRECT, ConversationStatus.PENDING, createdAt = NOW - AppConstants.Invite.PENDING_CONNECTION_TTL_MS))
        assertEquals(AdvertiseAttrs.of(DidClass.CONNECTION), listed(ReceiveDidSource.CONVERSATION))

        stored(row(ConversationType.DIRECT, ConversationStatus.PENDING, createdAt = NOW - AppConstants.Invite.PENDING_CONNECTION_TTL_MS - 1))
        assertNull(listed(ReceiveDidSource.CONVERSATION))
    }

    @Test
    fun `our DID on a blocked contact is class chat with no message wake and no call`() = runTest {
        stored(row(ConversationType.DIRECT, ConversationStatus.ACTIVE, blocked = true))
        assertEquals(AdvertiseAttrs.of(DidClass.CHAT, muted = true).copy(call = false), listed(ReceiveDidSource.CONVERSATION))
    }

    @Test
    fun `our group DID is class chat with no ring wake, a group call ringing from its start, and no wake at all while muted`() = runTest {
        ourGroup(muted = false)
        assertEquals(AdvertiseAttrs.of(DidClass.CHAT), listed(ReceiveDidSource.CONVERSATION))

        ourGroup(muted = true)
        assertEquals(AdvertiseAttrs.of(DidClass.CHAT, muted = true), listed(ReceiveDidSource.CONVERSATION))
    }

    @Test
    fun `a conversation deleted since the pass listed it is skipped`() = runTest {
        assertNull(listed(ReceiveDidSource.CONVERSATION))
    }

    @Test
    fun `a peer's DID on a row is not ours, so it is not advertised as that row`() = runTest {
        // Given a row where the DID asked about is the peer's, as the substring query can return
        stored(row(ConversationType.DIRECT, ConversationStatus.ACTIVE, ours = PEER_DID, peer = OUR_DID))

        assertNull(listed(ReceiveDidSource.CONVERSATION))
    }

    @Test
    fun `a linked device's DID is advertised as its root's chat, callable with the peer's root and silent while the chat is always muted`() = runTest {
        val device = "did:peer:2.Ez6LSourLinkedDevice"
        val onDevice = ReceiveDidAttributesReader(conversationDao, groupMemberDao, { if (it == device) OUR_DID else null }, now = { NOW })

        stored(row(ConversationType.DIRECT, ConversationStatus.ACTIVE))
        assertEquals(callable(AdvertiseAttrs.of(DidClass.CHAT)), onDevice.attributesFor(device, AdvertiseRequest.Changed))

        stored(row(ConversationType.DIRECT, ConversationStatus.ACTIVE, muted = true))
        assertEquals(callable(AdvertiseAttrs.of(DidClass.CHAT, muted = true), wake = emptySet()), onDevice.attributesFor(device, AdvertiseRequest.Changed))
    }

    // a change

    @Test
    fun `a change reads the conversation as it is now`() = runTest {
        stored(row(ConversationType.DIRECT, ConversationStatus.ACTIVE, muted = true))
        assertEquals(callable(AdvertiseAttrs.of(DidClass.CHAT, muted = true), wake = emptySet()), changed())

        ourGroup(muted = true)
        stored()
        assertEquals(AdvertiseAttrs.of(DidClass.CHAT, muted = true), changed())
    }

    @Test
    fun `a change to a conversation that is gone sends the closing advertise`() = runTest {
        assertEquals(AdvertiseAttrs.CLOSING, changed())
    }

    @Test
    fun `a change to a PENDING DIRECT row past the invite TTL sends the closing advertise`() = runTest {
        stored(row(ConversationType.DIRECT, ConversationStatus.PENDING, createdAt = NOW - AppConstants.Invite.PENDING_CONNECTION_TTL_MS - 1))

        assertEquals(AdvertiseAttrs.CLOSING, changed())
    }

    @Test
    fun `a change to a conversation turning ACTIVE makes its DID class chat`() = runTest {
        stored(row(ConversationType.DIRECT, ConversationStatus.ACTIVE, createdAt = NOW))

        assertEquals(callable(AdvertiseAttrs.of(DidClass.CHAT)), changed())
    }

    private suspend fun listed(source: ReceiveDidSource) = reader.attributesFor(OUR_DID, AdvertiseRequest.Listed(source))

    private suspend fun changed() = reader.attributesFor(OUR_DID, AdvertiseRequest.Changed)

    private suspend fun stored(vararg rows: ConversationEntity) {
        whenever(conversationDao.findAnyConversationCandidates(OUR_DID)).thenReturn(rows.toList())
    }

    private suspend fun ourGroup(muted: Boolean) {
        whenever(groupMemberDao.findAllRowsByGroupDid(OUR_DID)).thenReturn(
            listOf(GroupMemberEntity(groupId = GROUP_ID, groupDid = OUR_DID, displayName = "Alice", isSelf = true, addedAt = 0L)),
        )
        whenever(conversationDao.getConversationById(GROUP_ID)).thenReturn(
            row(ConversationType.GROUP, ConversationStatus.ACTIVE, muted = muted).copy(id = GROUP_ID),
        )
    }

    private fun row(
        type: ConversationType,
        status: ConversationStatus,
        muted: Boolean = false,
        createdAt: Long = 0L,
        blocked: Boolean = false,
        ours: String = OUR_DID,
        peer: String = PEER_DID,
    ): ConversationEntity = ConversationMapper.toEntity(
        Conversation(
            id = "conversation-${type.name}",
            name = "Peer",
            participants = listOf(participant(ours, isCurrentUser = true), participant(peer, isCurrentUser = false)),
            lastMessage = null,
            unreadCount = 0,
            isPinned = false,
            mutedUntil = if (muted) Long.MAX_VALUE else null,
            blocked = blocked,
            createdAt = createdAt,
            updatedAt = createdAt,
            type = type,
            status = status,
            avatarUrl = null,
        ),
    )

    private fun participant(did: String, isCurrentUser: Boolean) = Participant(
        userId = did,
        displayName = if (isCurrentUser) "Alice" else "Peer",
        avatarUrl = null,
        role = ParticipantRole.MEMBER,
        joinedAt = 0L,
        isCurrentUser = isCurrentUser,
    )
}
