package com.nyx.nyxchat.data.local.database.mapper

import com.google.gson.annotations.SerializedName
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.model.Participant
import com.nyx.nyxchat.domain.model.ParticipantRole
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.lang.reflect.Modifier

/**
 * Unit tests for [ConversationMapper].
 *
 * Two things are worth pinning here. The whistle columns have to round trip, because `org_id` is
 * the only stable handle to an organisation once its DID has been rebound. And an unknown enum
 * value has to degrade rather than throw: this mapper sits on the path every conversation list
 * goes through, so one unreadable row used to empty the user's whole chat list.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class ConversationMapperTest {

    // whistle columns

    @Test
    fun `should round trip the organisation id and logo of a whistle`() {
        // Given
        val conversation = whistle()

        // When
        val entity = ConversationMapper.toEntity(conversation)
        val restored = ConversationMapper.toDomainModel(entity)

        // Then
        assertEquals(ORG_ID, entity.orgId)
        assertEquals(LOGO_URL, entity.logoUrl)
        assertEquals(ORG_ID, restored.orgId)
        assertEquals(LOGO_URL, restored.avatarUrl)
        assertEquals(ConversationType.WHISTLE, restored.type)
        assertEquals(ConversationStatus.PENDING, restored.status)
    }

    @Test
    fun `should leave the whistle columns null for a direct conversation`() {
        // Given
        val conversation = whistle().copy(
            type = ConversationType.DIRECT,
            status = ConversationStatus.ACTIVE,
            orgId = null,
            avatarUrl = null,
        )

        // When
        val entity = ConversationMapper.toEntity(conversation)

        // Then
        assertNull(entity.orgId)
        assertNull(entity.logoUrl)
        assertNull(ConversationMapper.toDomainModel(entity).orgId)
    }

    @Test
    fun `should round trip a closed whistle`() {
        // Given a whistle either side has ended
        val conversation = whistle().copy(status = ConversationStatus.CLOSED)

        // When
        val restored = ConversationMapper.toDomainModel(ConversationMapper.toEntity(conversation))

        // Then
        assertEquals(ConversationStatus.CLOSED, restored.status)
    }

    @Test
    fun `should preserve the participants of a whistle`() {
        // Given
        val restored = ConversationMapper.toDomainModel(ConversationMapper.toEntity(whistle()))

        // Then
        assertEquals(WHISTLE_DID, restored.participants.single { it.isCurrentUser }.userId)
        assertEquals(OPENER_DID, restored.participants.single { !it.isCurrentUser }.userId)
    }

    // unreadable enum values

    @Test
    fun `should fall back to DIRECT for a conversation type this build does not know`() {
        // Given a row written by a newer build
        val entity = ConversationMapper.toEntity(whistle()).copy(type = "BROADCAST")

        // When
        val restored = ConversationMapper.toDomainModel(entity)

        // Then one strange row degrades instead of taking the whole list down with it
        assertEquals(ConversationType.DIRECT, restored.type)
    }

    @Test
    fun `should fall back to ACTIVE for a conversation status this build does not know`() {
        // Given
        val entity = ConversationMapper.toEntity(whistle()).copy(status = "ARCHIVED")

        // When
        val restored = ConversationMapper.toDomainModel(entity)

        // Then ACTIVE, so an unreadable status never silently hides a conversation or disables
        // sending in it
        assertEquals(ConversationStatus.ACTIVE, restored.status)
    }

    @Test
    fun `should fall back for an empty enum column`() {
        // Given
        val entity = ConversationMapper.toEntity(whistle()).copy(type = "", status = "")

        // When
        val restored = ConversationMapper.toDomainModel(entity)

        // Then
        assertEquals(ConversationType.DIRECT, restored.type)
        assertEquals(ConversationStatus.ACTIVE, restored.status)
    }

    // participant matching

    @Test
    fun `should confirm a participant by exact DID rather than a substring of the blob`() {
        // Given a peer whose display name happens to contain somebody else's DID
        val entity = ConversationMapper.toEntity(
            whistle().copy(
                participants = listOf(
                    Participant(WHISTLE_DID, "", null, ParticipantRole.MEMBER, 0L, true),
                    Participant(OPENER_DID, "did:peer:2.Ez6LSthread", null, ParticipantRole.MEMBER, 0L, false),
                ),
            ),
        )

        // When / Then the name mentions it, but nobody is actually that participant
        assertEquals(false, ConversationMapper.hasParticipant(entity, "did:peer:2.Ez6LSthread"))
        assertEquals(true, ConversationMapper.hasParticipant(entity, OPENER_DID))
        assertNull(ConversationMapper.firstWithParticipant(listOf(entity), "did:peer:2.Ez6LSthread"))
    }

    @Test
    fun `the DID a contact had before its last move is kept, and a blob from before it was stored still reads`() {
        val before = Participant("did:peer:2.EzNow", "Peer", null, ParticipantRole.MEMBER, 5L, false)
        val moved = before.copy(formerDid = "did:peer:2.EzFormer", formerUntil = 7_000L)
        val old = """[{"userId":"did:peer:2.EzNow","displayName":"Peer","role":"MEMBER","joinedAt":5,"isCurrentUser":false}]"""

        assertEquals(listOf(moved), ConversationMapper.deserializeParticipants(ConversationMapper.serializeParticipants(listOf(moved))))
        assertEquals(listOf(before), ConversationMapper.deserializeParticipants(old))
    }

    @Test
    fun `should serialize participants to the same blob the entity carries`() {
        // Given the rebind path, which rewrites only this column
        val conversation = whistle()

        // When
        val serialized = ConversationMapper.serializeParticipants(conversation.participants)

        // Then
        assertEquals(ConversationMapper.toEntity(conversation).participants, serialized)
    }

    @Test
    fun `should write the names every platform reads, spelled out on each field so a release build keeps them`() {
        assertEquals(
            """[{"userId":"$WHISTLE_DID","displayName":"","role":"MEMBER","joinedAt":0,"isCurrentUser":true},""" +
                """{"userId":"$OPENER_DID","displayName":"Demo News","avatarUrl":"$LOGO_URL","role":"MEMBER","joinedAt":0,"isCurrentUser":false}]""",
            ConversationMapper.serializeParticipants(whistle().participants),
        )
        for (field in ConversationMapper.ParticipantData::class.java.declaredFields.filterNot { it.isSynthetic || Modifier.isStatic(it.modifiers) }) {
            assertEquals(field.name, field.getAnnotation(SerializedName::class.java)?.value)
        }
    }

    @Test
    fun `should read the rows a release build wrote under the letters R8 gave the fields`() {
        // As 1.0.2 wrote them, then as a build that had kept the avatar does, without one and with one
        val dropped = """[{"a":"$WHISTLE_DID","b":"","c":"OWNER","d":7,"e":true},{"a":"$OPENER_DID","b":"Ana","c":"MEMBER","d":8,"e":false}]"""
        val kept = """[{"a":"$WHISTLE_DID","b":"","d":"OWNER","e":7,"f":true},{"a":"$OPENER_DID","b":"Ana","c":"$LOGO_URL","d":"MEMBER","e":8,"f":false}]"""
        val us = Participant(WHISTLE_DID, "", null, ParticipantRole.OWNER, 7L, true)
        val ana = Participant(OPENER_DID, "Ana", null, ParticipantRole.MEMBER, 8L, false)

        fun read(column: String) = ConversationMapper.toDomainModel(ConversationMapper.toEntity(whistle()).copy(participants = column)).participants

        assertEquals(listOf(us, ana), read(dropped))
        assertEquals(listOf(us, ana.copy(avatarUrl = LOGO_URL)), read(kept))
        assertEquals(listOf(WHISTLE_DID), ConversationMapper.currentUserIds(dropped))
    }

    private fun whistle() = Conversation(
        id = "conversation-1",
        name = "Demo News",
        participants = listOf(
            Participant(WHISTLE_DID, "", null, ParticipantRole.MEMBER, 0L, true),
            Participant(OPENER_DID, "Demo News", LOGO_URL, ParticipantRole.MEMBER, 0L, false),
        ),
        lastMessage = null,
        unreadCount = 0,
        isPinned = false,
        createdAt = 1_700_000_000_000L,
        updatedAt = 1_700_000_000_000L,
        type = ConversationType.WHISTLE,
        status = ConversationStatus.PENDING,
        avatarUrl = LOGO_URL,
        orgId = ORG_ID,
    )

    private companion object {
        const val ORG_ID = "org_demo_news"
        const val LOGO_URL = "https://mediator.example.org/orgs/org_demo_news/logo.png"
        const val WHISTLE_DID = "did:peer:2.Ez6LSwhistle"
        const val OPENER_DID = "did:peer:2.Ez6LSopener"
    }
}
