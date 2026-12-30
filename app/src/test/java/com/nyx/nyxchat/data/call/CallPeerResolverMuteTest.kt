package com.nyx.nyxchat.data.call

import androidx.room.Room
import com.nyx.nyxchat.data.local.database.TestAppDatabase
import com.nyx.nyxchat.data.local.database.entity.ConversationEntity
import com.nyx.nyxchat.data.local.database.mapper.ConversationMapper
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.Participant
import com.nyx.nyxchat.domain.model.ParticipantRole
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** An incoming call carries the chat's mute, so a muted chat rings without sound and a mute that has run out rings again. */
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class CallPeerResolverMuteTest {

    private lateinit var database: TestAppDatabase

    @Before
    fun setUp() {
        database = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), TestAppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun `should mark the peer muted for an always mute and a mute still to run, and not for no mute or one that ran out`() = runTest {
        val cases = linkedMapOf(
            "always" to (Conversation.MUTED_ALWAYS to true),
            "timed, not yet over" to (System.currentTimeMillis() + 3_600_000L to true),
            "timed, expired" to (System.currentTimeMillis() - 1_000L to false),
            "not muted" to (null to false),
        )
        cases.forEach { (name, case) ->
            val (mutedUntil, expected) = case
            database.conversationDao().insertConversation(directConversation(name, mutedUntil))

            val peer = CallPeerResolver(dagger.Lazy { database.conversationDao() }, dagger.Lazy { NoMailboxes }).inbound(peerOf(name), OURS)

            assertEquals(name, expected, peer?.muted)
        }
    }

    @Test
    fun `should tell a blocked contact from a pair with no chat`() = runTest {
        database.conversationDao().insertConversation(directConversation("ana", null))
        database.conversationDao().setBlocked("ana", true)
        val resolver = CallPeerResolver(dagger.Lazy { database.conversationDao() }, dagger.Lazy { NoMailboxes })

        assertNull(resolver.inbound(peerOf("ana"), OURS))
        assertTrue(resolver.blocked(peerOf("ana"), OURS))
        assertFalse(resolver.blocked(peerOf("nobody"), OURS))
    }

    private fun peerOf(id: String) = "did:key:zPeer-$id"

    private fun directConversation(id: String, mutedUntil: Long?) = ConversationEntity(
        id = id,
        displayName = "Ana",
        participants = ConversationMapper.serializeParticipants(
            listOf(
                Participant(OURS, "Me", null, ParticipantRole.MEMBER, 0L, isCurrentUser = true),
                Participant(peerOf(id), "Ana", null, ParticipantRole.MEMBER, 0L, isCurrentUser = false),
            ),
        ),
        mutedUntil = mutedUntil,
        timestamp = 1L,
        type = "DIRECT",
        status = "ACTIVE",
    )

    private companion object {
        const val OURS = "did:key:zOurPairwise000000000"
    }
}

private object NoMailboxes : com.nyx.nyxchat.domain.whistle.MailboxDids {
    override suspend fun isMailbox(did: String) = false

    override suspend fun withoutMailboxes(dids: List<String>) = dids

    override suspend fun hasAny() = false
}
