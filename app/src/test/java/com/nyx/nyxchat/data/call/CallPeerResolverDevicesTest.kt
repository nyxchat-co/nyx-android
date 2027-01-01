package com.nyx.nyxchat.data.call

import androidx.room.Room
import com.nyx.nyxchat.data.devices.NewMailboxWait
import com.nyx.nyxchat.data.local.database.TestAppDatabase
import com.nyx.nyxchat.data.local.database.entity.ConversationEntity
import com.nyx.nyxchat.data.local.database.mapper.ConversationMapper
import com.nyx.nyxchat.domain.call.model.CallPeer
import com.nyx.nyxchat.domain.model.Participant
import com.nyx.nyxchat.domain.model.ParticipantRole
import com.nyx.nyxchat.domain.whistle.MailboxDids
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.mock
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** A call signal from or to a device DID belongs to the chat of its root; a DID that is no live device of a root we know belongs to none (protocol 10.4). */
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class CallPeerResolverDevicesTest {

    private lateinit var database: TestAppDatabase

    private val liveDevices = mapOf(TABLET to PEER, PHONE to OURS)

    private val devices = object : CallDevices {
        override suspend fun calleeDevices(peerRoot: String) = listOf(peerRoot)

        override suspend fun ownDevice(ourRoot: String) = ourRoot

        override suspend fun rootOf(did: String) = liveDevices[did] ?: did

        override suspend fun givenToken(callee: String): ByteArray? = null
    }

    @Before
    fun setUp() = runTest {
        database = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), TestAppDatabase::class.java).allowMainThreadQueries().build()
        database.conversationDao().insertConversation(
            ConversationEntity(
                id = "c1",
                displayName = "Ana",
                participants = ConversationMapper.serializeParticipants(
                    listOf(
                        Participant(OURS, "Me", null, ParticipantRole.MEMBER, 0L, isCurrentUser = true),
                        Participant(PEER, "Ana", null, ParticipantRole.MEMBER, 0L, isCurrentUser = false),
                    ),
                ),
                timestamp = 1L,
                type = "DIRECT",
                status = "ACTIVE",
            ),
        )
    }

    @After
    fun tearDown() {
        database.close()
    }

    private fun resolver() = CallPeerResolver(dagger.Lazy { database.conversationDao() }, dagger.Lazy { NoMailboxDevices }, dagger.Lazy { devices })

    @Test
    fun `a signal from a device of the peer to a device of ours is the call of the chat of the two roots`() = runTest {
        val peer = resolver().inbound(TABLET, PHONE)

        assertEquals("c1", peer?.conversationId)
        assertEquals(PEER, peer?.peerDid)
        assertEquals(OURS, peer?.ourDid)
    }

    @Test
    fun `a ring to the new did of our unconfirmed move finds the chat on the did it leaves and answers as the new did, with no mailbox`() = runTest {
        val moving = object : MailboxDids by NoMailboxDevices {
            override suspend fun pendingOldOf(did: String) = if (did == MOVING_TO) OURS else null
        }

        val peer = CallPeerResolver(dagger.Lazy { database.conversationDao() }, dagger.Lazy { moving }, dagger.Lazy { devices }).inbound(PEER, MOVING_TO)

        assertEquals("c1", peer?.conversationId)
        assertEquals(MOVING_TO, peer?.ourDid)
        assertFalse(peer?.mailbox == true)
        assertNull(resolver().inbound(PEER, MOVING_TO))
    }

    @Test
    fun `a signal of a call in play is its peer whatever the chat's dids became, and a signal of no call in play is nobody's`() = runTest {
        val inPlay = CallPeer("c1", OURS, PEER)

        assertEquals(inPlay, resolver().live(TABLET, PHONE, listOf(inPlay)))
        assertNull(resolver().live(TABLET, PHONE, listOf(CallPeer("c1", MOVING_TO, PEER))))
        assertNull(resolver().live(TABLET, PHONE, emptyList()))
    }

    @Test
    fun `a signal to a device's own DID is its call after the root of the chat moved`() = runTest {
        val rungAs = CallPeer("c1", "did:peer:2.EzRootBefore", PEER, mailbox = true, deviceDid = PHONE)

        assertEquals(rungAs, resolver().live(TABLET, PHONE, listOf(rungAs)))
        assertNull(resolver().live(TABLET, "did:peer:2.EzAnotherPhone", listOf(rungAs)))
    }

    @Test
    fun `no call is placed from a chat this device speaks as nothing in`() = runTest {
        val unset = object : CallDevices by devices {
            override suspend fun ownDevice(ourRoot: String): String? = null
        }

        assertNull(CallPeerResolver(dagger.Lazy { database.conversationDao() }, dagger.Lazy { NoMailboxDevices }, dagger.Lazy { unset }).outbound("c1"))
    }

    @Test
    fun `a chat whose new mailbox writes nothing yet neither rings nor starts a call here`() = runTest {
        var held = true
        val waits: NewMailboxWait = mock { onBlocking { holdsSealing(PHONE) } doAnswer { held } }
        val linked = object : CallDevices by devices {
            override suspend fun ownDevice(ourRoot: String) = PHONE
        }
        val resolver = CallPeerResolver(dagger.Lazy { database.conversationDao() }, dagger.Lazy { NoMailboxDevices }, dagger.Lazy { linked }, dagger.Lazy { waits })

        assertNull(resolver.inbound(TABLET, PHONE))
        assertNull(resolver.outbound("c1"))

        held = false
        assertEquals("c1", resolver.inbound(TABLET, PHONE)?.conversationId)
        assertEquals("c1", resolver.outbound("c1")?.conversationId)
    }

    @Test
    fun `a signal from a DID that is no live device of the peer is refused`() = runTest {
        assertNull(resolver().inbound("did:key:zRetiredTablet", PHONE))
    }

    private companion object {
        const val OURS = "did:key:zOurRoot0000000000"
        const val PEER = "did:key:zPeerRoot000000000"
        const val TABLET = "did:key:zPeerTablet0000000"
        const val PHONE = "did:key:zOurPhone000000000"
        const val MOVING_TO = "did:key:zOurMovingTo0000000"
    }
}

private object NoMailboxDevices : com.nyx.nyxchat.domain.whistle.MailboxDids {
    override suspend fun isMailbox(did: String) = false

    override suspend fun withoutMailboxes(dids: List<String>) = dids

    override suspend fun hasAny() = false
}
