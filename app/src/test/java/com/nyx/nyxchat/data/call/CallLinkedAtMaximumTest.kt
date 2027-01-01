package com.nyx.nyxchat.data.call

import androidx.room.Room
import com.nyx.nyxchat.data.devices.DeviceDirectory
import com.nyx.nyxchat.data.devices.RingTokens
import com.nyx.nyxchat.data.local.database.TestAppDatabase
import com.nyx.nyxchat.data.local.database.entity.ConversationEntity
import com.nyx.nyxchat.data.local.database.entity.DeviceEntity
import com.nyx.nyxchat.data.local.database.entity.OwnDeviceEntity
import com.nyx.nyxchat.data.local.database.mapper.ConversationMapper
import com.nyx.nyxchat.data.navia.NaviaManager
import com.nyx.nyxchat.data.navia.WhistleDidOnMainSocketException
import com.nyx.nyxchat.data.websocket.control.MediatorControlClient
import com.nyx.nyxchat.data.whistle.ControlReply
import com.nyx.nyxchat.data.whistle.MailboxLinks
import com.nyx.nyxchat.data.whistle.PeerDirectPacked
import com.nyx.nyxchat.domain.call.CallConstants
import com.nyx.nyxchat.domain.call.CallEffect
import com.nyx.nyxchat.domain.call.CallEvent
import com.nyx.nyxchat.domain.call.CallHarness
import com.nyx.nyxchat.domain.call.CallIds
import com.nyx.nyxchat.domain.call.grant
import com.nyx.nyxchat.domain.call.model.CallEndReason
import com.nyx.nyxchat.domain.call.model.CallFailure
import com.nyx.nyxchat.domain.call.model.CallMedia
import com.nyx.nyxchat.domain.call.model.CallPeer
import com.nyx.nyxchat.domain.call.model.CallPhase
import com.nyx.nyxchat.domain.call.model.CallSignal
import com.nyx.nyxchat.domain.call.offer
import com.nyx.nyxchat.domain.call.sdp
import com.nyx.nyxchat.domain.devices.MainDeviceLevel
import com.nyx.nyxchat.domain.model.Participant
import com.nyx.nyxchat.domain.model.ParticipantRole
import com.nyx.nyxchat.domain.pay.FakeUiState
import com.nyx.nyxchat.domain.pay.FundResult
import com.nyx.nyxchat.domain.pay.MarkKind
import com.nyx.nyxchat.domain.pay.PayFunding
import com.nyx.nyxchat.domain.tor.MaxAnonymityMode
import com.nyx.nyxchat.domain.tor.model.PrivacyLevel
import com.nyx.nyxchat.domain.websocket.model.ControlResult
import com.nyx.nyxchat.domain.whistle.MailboxDids
import com.nyx.nyxchat.utils.Base64Url
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.concurrent.Executor

/**
 * A linked device whose own DID of a chat is a mailbox, through a whole call: the chat names the account's root, every signal, the
 * relay credentials and the held link are the device's own DID and its link, and the main socket carries nothing of it.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class CallLinkedAtMaximumTest {

    private lateinit var database: TestAppDatabase

    private val givenToken = ByteArray(32) { 7 }

    private val devices = object : CallDevices {
        override suspend fun calleeDevices(peerRoot: String) = listOf(peerRoot)

        override suspend fun ownDevice(ourRoot: String) = if (ourRoot == ROOT) OWN else ourRoot

        override suspend fun rootOf(did: String) = if (did == OWN) ROOT else did

        override suspend fun givenToken(callee: String) = givenToken.takeIf { callee == PEER }
    }

    private var maximum = true

    /** Whether [OWN] is a mailbox. */
    private var ownIsMailbox = true
    private var mainTold: PrivacyLevel? = null
    private val mainLevel: MainDeviceLevel = mock { on { level } doAnswer { mainTold } }

    private val mailboxDids = object : MailboxDids {
        override suspend fun isMailbox(did: String) = did == OWN && ownIsMailbox

        override suspend fun withoutMailboxes(dids: List<String>) = dids - OWN

        override suspend fun hasAny() = true
    }

    private val control: MediatorControlClient = mock()
    private val navia: NaviaManager = mock()
    private val links: MailboxLinks = mock()

    /** What went over the link of [OWN], in order: the type, and the members. */
    private val onLink = mutableListOf<Pair<String, JSONObject>>()

    /** The own DIDs the marks were paid for. */
    private val marked = mutableListOf<String?>()

    private val pay = object : PayFunding by PayFunding.None {
        override suspend fun fund(dids: Collection<String>, kind: MarkKind, ownDid: String?, group: Boolean): FundResult {
            marked += ownDid
            return PayFunding.None.fund(dids, kind, ownDid, group)
        }
    }

    @Before
    fun setUp() = runTest {
        // Room on the calling thread: a query on a thread of its own would let the call's timers run ahead of the test
        val direct = Executor { it.run() }
        database = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), TestAppDatabase::class.java)
            .allowMainThreadQueries()
            .setQueryExecutor(direct)
            .setTransactionExecutor(direct)
            .build()
        database.conversationDao().insertConversation(
            ConversationEntity(
                id = "c1",
                displayName = "Ana",
                participants = ConversationMapper.serializeParticipants(
                    listOf(
                        Participant(ROOT, "Me", null, ParticipantRole.MEMBER, 0L, isCurrentUser = true),
                        Participant(PEER, "Ana", null, ParticipantRole.MEMBER, 0L, isCurrentUser = false),
                    ),
                ),
                timestamp = 1L,
                type = "DIRECT",
                status = "ACTIVE",
            ),
        )
        // Navia refuses a main-socket pack from a mailbox DID, and holds no key of the root
        whenever(navia.packDirectIfOpen(any(), any(), any())).thenAnswer { throw WhistleDidOnMainSocketException() }
        whenever(navia.packPeerDirectIfOpen(any(), eq(OWN), eq(PEER))).thenReturn(PeerDirectPacked(OWN, """{"protected":"x"}"""))
        whenever(navia.isMailboxDidIfOpen(OWN)).thenReturn(true)
        whenever(links.owns(OWN)).thenReturn(true)
        whenever(links.mustStayOffMain(OWN)).thenReturn(true)
        whenever(links.dial(OWN)).thenReturn(true)
        whenever(links.request(eq(OWN), any(), any(), any(), any())).thenAnswer {
            val type = it.getArgument<String>(1)
            onLink += type to it.getArgument<JSONObject>(3)
            ControlReply(if (type == CallControlTypes.ICE_SERVERS_REQUEST) ControlResult.Replied(CallControlTypes.ICE_SERVERS, grantBody()) else ControlResult.Acked, 1)
        }
    }

    @After
    fun tearDown() {
        database.close()
    }

    private fun resolver() = CallPeerResolver(dagger.Lazy { database.conversationDao() }, dagger.Lazy { mailboxDids }, dagger.Lazy { devices })

    /** The device: the call machine, and what the runtime does with its effects, over the real sender, TURN client and link holds. */
    private inner class Device(test: TestScope) {
        val call = CallHarness(test)
        val sender = CallSignalSender(control, navia, CallSignalCodec(), pay, dagger.Lazy { links }, FakeUiState(), dagger.Lazy { devices })
        private val ice = IceServersClient(control, dagger.Lazy { links })
        private val holds = MailboxCallHolds(dagger.Lazy { links })

        suspend fun run(event: CallEvent) {
            assertTrue("$event", call.handle(event))
            settle()
        }

        suspend fun settle() {
            while (true) {
                holds.follow(call.state.linkHolds.dids)
                val effects = call.take()
                if (effects.isEmpty()) return
                for (effect in effects) carryOut(effect)
            }
        }

        private suspend fun carryOut(effect: CallEffect) {
            when (effect) {
                is CallEffect.CheckPack -> call.handle(CallEvent.PackChecked(effect.token, sender.canPack(effect.peer)))
                is CallEffect.RequestIceServers -> when (val result = ice.request(effect.wireDid)) {
                    is GrantResult.Granted -> call.handle(CallEvent.IceServersGranted(effect.token, result.grant))
                    is GrantResult.Refused -> call.handle(CallEvent.IceServersRefused(effect.token, result.failure))
                }
                is CallEffect.ReleaseIceServers -> {
                    ice.release(effect.username, effect.wireDid)
                    call.handle(CallEvent.EffectFinished())
                }
                is CallEffect.CreateAnswer -> call.handle(CallEvent.LocalDescriptionReady(effect.callId, effect.op, sdp("ours")))
                is CallEffect.CreateOffer -> call.handle(CallEvent.LocalDescriptionReady(effect.callId, effect.op, sdp("ours")))
                is CallEffect.SendSignal -> {
                    assertEquals(RelayOutcome.Acked, sender.send(effect.peer, effect.signal))
                    call.handle(CallEvent.RelayAcked(effect.signal.callId, effect.signal.seq))
                    call.handle(CallEvent.EffectFinished())
                }
                is CallEffect.LogCall, is CallEffect.DropCallLog -> call.handle(CallEvent.EffectFinished())
                else -> Unit
            }
        }
    }

    private fun relayed() = onLink.filter { it.first == CallControlTypes.CALL_RELAY }.map { it.second }

    private fun assertMainSocketSilent() = verifyNoInteractions(control)

    @Test
    fun `a ring is answered and ended on the link of the device's own DID`() = runTest {
        val device = Device(this)
        val peer = requireNotNull(resolver().inbound(PEER, OWN))
        val callId = CallIds.MID_ID

        device.run(CallEvent.SignalReceived(peer, offer(callId), 0))
        device.run(CallEvent.Accept(CallMedia.AUDIO, warned = true))
        device.run(CallEvent.IceConnected(callId))

        assertEquals(CallPhase.ACTIVE, device.call.state.phase)
        verify(links).pinForCall(OWN)
        // The credentials are asked for anew before they run out
        device.call.advance(grant().ttlSeconds * 1000 * CallConstants.TURN_REFRESH_AT_PERCENT / 100)
        device.settle()

        device.run(CallEvent.HangUp)
        runCurrent()

        assertEquals(
            listOf(CallControlTypes.ICE_SERVERS_REQUEST, CallControlTypes.CALL_RELAY, CallControlTypes.ICE_SERVERS_REQUEST, CallControlTypes.CALL_RELAY, CallControlTypes.ICE_SERVERS_RELEASE),
            onLink.map { it.first },
        )
        assertTrue(relayed().all { it.getString("next") == PEER && it.getString("auth") == Base64Url.encode(givenToken) })
        verify(links).unpinForCall(OWN)
        verify(links, never()).pinForCall(ROOT)
        verify(navia, never()).callTokenIfOpen(any(), any())
        assertMainSocketSilent()
    }

    @Test
    fun `a call it places warns first, then rings, connects and is called elsewhere from the same DID`() = runTest {
        val device = Device(this)
        val peer = requireNotNull(resolver().outbound("c1"))

        assertTrue(peer.mailbox)
        assertTrue(!device.call.handle(CallEvent.StartCall(peer, CallMedia.AUDIO)))
        device.run(CallEvent.StartCall(peer, CallMedia.AUDIO, warned = true))
        val callId = requireNotNull(device.call.state.call).callId
        device.run(CallEvent.SignalReceived(requireNotNull(resolver().inbound(PEER, OWN)), CallSignal.Answer(callId, 1, 1, CallMedia.AUDIO, sdp("theirs")), 0))
        device.run(CallEvent.IceConnected(callId))
        device.sender.send(peer, CallSignal.End(callId, seq = 9, reason = CallEndReason.HANGUP))

        assertEquals(CallPhase.ACTIVE, device.call.state.phase)
        assertEquals("ring", relayed().first().getJSONObject("wake").getString("kind"))
        assertEquals(2, relayed().size)
        assertEquals(listOf<String?>(OWN), marked)
        verify(links).pinForCall(OWN)
        assertMainSocketSilent()
    }

    @Test
    fun `the resolver names the root for the chat and the device's DID for the wire, both ways alike`() = runTest {
        val incoming = requireNotNull(resolver().inbound(PEER, OWN))
        val outgoing = requireNotNull(resolver().outbound("c1"))

        assertEquals(CallPeer("c1", ROOT, PEER, mailbox = true, deviceDid = OWN), incoming)
        assertTrue(incoming.isSame(outgoing))
        assertEquals(OWN, outgoing.wireDid)
    }

    /** The rule as the app asks it, over the tables a linked device keeps. */
    private suspend fun linkedDevices(): CallDevices {
        database.deviceDao().putOwnDevice(OwnDeviceEntity("phone", "Phone", "android", main = true, linkOurDid = "did:peer:l1", linkPeerDid = "did:peer:l2"))
        database.deviceDao().putDevice(DeviceEntity(OWN, ROOT, ByteArray(32), thisDevice = true))
        val mode = object : MaxAnonymityMode {
            override fun isOn() = maximum
            override val isLevelChosen = true
        }
        return DirectoryCallDevices(DeviceDirectory(database.deviceDao()), mock<RingTokens> { onBlocking { given(PEER) } doReturn givenToken }, mode, dagger.Lazy { mailboxDids }, dagger.Lazy { mainLevel })
    }

    @Test
    fun `at Maximum a linked device places no call and takes none from a DID that is no mailbox of its own`() = runTest {
        val devices = linkedDevices()
        val resolver = CallPeerResolver(dagger.Lazy { database.conversationDao() }, dagger.Lazy { mailboxDids }, dagger.Lazy { devices })

        ownIsMailbox = false
        assertNull(resolver.outbound("c1"))
        assertNull(resolver.inbound(PEER, OWN))

        maximum = false
        assertEquals(OWN, resolver.outbound("c1")?.wireDid)
        assertEquals(OWN, resolver.inbound(PEER, OWN)?.wireDid)

        // A raise the main device told that failed here holds as well
        mainTold = PrivacyLevel.MAXIMUM
        assertNull(resolver.outbound("c1"))
        assertNull(resolver.inbound(PEER, OWN))
        mainTold = PrivacyLevel.TOR
        assertEquals(OWN, resolver.outbound("c1")?.wireDid)

        maximum = true
        ownIsMailbox = true
        assertEquals(OWN, resolver.outbound("c1")?.wireDid)
        assertEquals(OWN, resolver.inbound(PEER, OWN)?.wireDid)
    }

    @Test
    fun `nothing of a call leaves once the level is raised over a DID that is no mailbox`() = runTest {
        val devices = linkedDevices()
        val resolver = CallPeerResolver(dagger.Lazy { database.conversationDao() }, dagger.Lazy { mailboxDids }, dagger.Lazy { devices })
        whenever(navia.packDirectIfOpen(any(), any(), any())).thenReturn("""{"protected":"x"}""")
        // An ordinary DID: it has no link of its own, so what it sends goes on the main socket
        whenever(links.owns(OWN)).thenReturn(false)
        ownIsMailbox = false
        maximum = false
        val peer = requireNotNull(resolver.outbound("c1"))
        val sender = CallSignalSender(control, navia, CallSignalCodec(), pay, dagger.Lazy { links }, FakeUiState(), dagger.Lazy { devices })

        maximum = true
        val sent = sender.send(peer, CallSignal.End(CallIds.MID_ID, seq = 1, reason = CallEndReason.DECLINED))

        assertEquals(RelayOutcome.Failed(CallFailure.UNAVAILABLE, mayHaveBeenQueued = false), sent)
        assertMainSocketSilent()
    }

    private fun grantBody(): String = JSONObject()
        .put("ice_transport_policy", "relay")
        .put("ttl_s", grant().ttlSeconds)
        .put("ice_servers", JSONArray().put(JSONObject().put("urls", JSONArray().put("turns:turn.example.net:443?transport=tcp")).put("username", "turn-user-1").put("credential", "secret")))
        .toString()

    private companion object {
        const val ROOT = "did:key:zOurRoot0000000000"
        const val OWN = "did:key:zOurPhone000000000"
        const val PEER = "did:key:zPeerRoot000000000"
    }
}
