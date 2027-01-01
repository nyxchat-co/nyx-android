package com.nyx.nyxchat.data.call

import com.nyx.nyxchat.CallTokenKat
import com.nyx.nyxchat.data.devices.Introductions
import com.nyx.nyxchat.data.devices.NewMailboxWait
import com.nyx.nyxchat.data.gcall.GroupRingSender
import com.nyx.nyxchat.data.navia.NaviaManager
import com.nyx.nyxchat.data.navia.WhistleDidOnMainSocketException
import com.nyx.nyxchat.data.websocket.control.MediatorControlClient
import com.nyx.nyxchat.data.whistle.ControlReply
import com.nyx.nyxchat.data.whistle.MailboxLinks
import com.nyx.nyxchat.data.whistle.PeerDirectPacked
import com.nyx.nyxchat.domain.call.model.CallEndReason
import com.nyx.nyxchat.domain.call.model.CallFailure
import com.nyx.nyxchat.domain.call.model.CallId
import com.nyx.nyxchat.domain.call.model.CallMedia
import com.nyx.nyxchat.domain.call.model.CallPeer
import com.nyx.nyxchat.domain.call.model.CallSignal
import com.nyx.nyxchat.domain.devices.LinkItems
import com.nyx.nyxchat.domain.devices.RootRequests
import com.nyx.nyxchat.domain.pay.FakeUiState
import com.nyx.nyxchat.domain.pay.FundResult
import com.nyx.nyxchat.domain.pay.MarkKind
import com.nyx.nyxchat.domain.pay.MemoryWallet
import com.nyx.nyxchat.domain.pay.PayFunding
import com.nyx.nyxchat.domain.pay.PayUiState
import com.nyx.nyxchat.domain.pay.ScriptedFunds
import com.nyx.nyxchat.domain.pay.engineOf
import com.nyx.nyxchat.domain.websocket.model.ControlResult
import com.nyx.nyxchat.domain.websocket.model.NackCode
import com.nyx.nyxchat.utils.Base64Url
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** What a `call-relay` comes to for each answer of the mediator (`docs/protocols/calls.md`, "Mediator control plane"). */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class CallSignalSenderTest {

    private val peer = CallPeer("c1", "did:peer:2.EzOur", "did:peer:2.EzPeer")
    private val signal = CallSignal.End(requireNotNull(CallId.parse("6f1c2b0e-8d3a-4e55-9a7b-0123456789ab")), seq = 3, reason = CallEndReason.HANGUP)

    private val links: MailboxLinks = mock()

    private val offer = CallSignal.Offer(requireNotNull(CallId.parse("6f1c2b0e-8d3a-4e55-9a7b-0123456789ab")), seq = 1, media = CallMedia.AUDIO, sdp = "v=0")

    private suspend fun outcomeOf(vararg answers: ControlResult, pay: PayFunding = PayFunding.None, ui: PayUiState = FakeUiState()): Pair<RelayOutcome, Int> {
        val control: MediatorControlClient = mock()
        whenever(control.request(any(), any(), any(), any(), anyOrNull(), any())).thenReturn(answers.first(), *answers.drop(1).toTypedArray())
        whenever(links.owns(any())).thenReturn(false)
        val navia: NaviaManager = mock()
        whenever(navia.packDirectIfOpen(any(), any(), any())).thenReturn("""{"protected":"x"}""")
        whenever(navia.callTokenIfOpen(any(), any())).thenReturn(CallTokenKat.aliceRingsBob.token)
        val outcome = CallSignalSender(control, navia, CallSignalCodec(), pay, dagger.Lazy { links }, ui).send(peer, offer)
        verify(control, times(answers.size.coerceAtMost(3))).request(any(), any(), any(), any(), anyOrNull(), any())
        return outcome to answers.size
    }

    @Test
    fun `a call from a mailbox did sends its signal on the mailbox link and never on the main socket`() = runTest {
        val control: MediatorControlClient = mock()
        val navia: NaviaManager = mock()
        // Navia refuses a main-socket pack from a mailbox DID exactly as the real one does
        whenever(navia.packDirectIfOpen(any(), eq(peer.ourDid), any())).thenAnswer { throw WhistleDidOnMainSocketException() }
        whenever(navia.packPeerDirectIfOpen(any(), eq(peer.ourDid), any())).thenReturn(PeerDirectPacked(peer.ourDid, """{"protected":"x"}"""))
        whenever(navia.callTokenIfOpen(any(), any())).thenReturn(CallTokenKat.aliceRingsBob.token)
        whenever(links.owns(peer.ourDid)).thenReturn(true)
        whenever(links.dial(peer.ourDid)).thenReturn(true)
        whenever(links.request(eq(peer.ourDid), any(), any(), any(), any())).thenReturn(ControlReply(ControlResult.Acked, 1))

        val outcome = CallSignalSender(control, navia, CallSignalCodec(), PayFunding.None, dagger.Lazy { links }, FakeUiState()).send(peer, signal)

        assertEquals(RelayOutcome.Acked, outcome)
        verify(links).request(eq(peer.ourDid), eq("https://didcomm.org/navia/1.0/call-relay"), any(), any(), any())
        verify(control, never()).request(any(), any(), any(), any(), anyOrNull(), any())
    }

    @Test
    fun `a relay carries the ring token of the known-answer vector as auth and no sender`() = runTest {
        val control: MediatorControlClient = mock()
        whenever(control.request(any(), any(), any(), any(), anyOrNull(), any())).thenReturn(ControlResult.Acked)
        whenever(links.owns(any())).thenReturn(false)
        val navia: NaviaManager = mock()
        whenever(navia.packDirectIfOpen(any(), any(), any())).thenReturn("""{"protected":"x"}""")
        val ring = CallTokenKat.aliceRingsBob
        whenever(navia.callTokenIfOpen(ring.caller, ring.callee)).thenReturn(ring.token)
        val aliceCallsBob = CallPeer("c1", ring.caller, ring.callee)

        CallSignalSender(control, navia, CallSignalCodec(), PayFunding.None, dagger.Lazy { links }, FakeUiState()).send(aliceCallsBob, signal)

        val members = argumentCaptor<JSONObject>()
        verify(control).request(eq("https://didcomm.org/navia/1.0/call-relay"), any(), members.capture(), any(), anyOrNull(), any())
        assertEquals(ring.tokenB64Url, members.firstValue.getString("auth"))
        assertEquals(ring.callee, members.firstValue.getString("next"))
        assertFalse(members.firstValue.has("sender"))
    }

    @Test
    fun `a call whose token cannot be derived is not sent`() = runTest {
        val control: MediatorControlClient = mock()
        whenever(links.owns(any())).thenReturn(false)
        val navia: NaviaManager = mock()
        whenever(navia.packDirectIfOpen(any(), any(), any())).thenReturn("""{"protected":"x"}""")
        whenever(navia.callTokenIfOpen(any(), any())).thenThrow(IllegalStateException("no key"))

        val outcome = CallSignalSender(control, navia, CallSignalCodec(), PayFunding.None, dagger.Lazy { links }, FakeUiState()).send(peer, signal)

        assertEquals(RelayOutcome.Failed(CallFailure.UNAVAILABLE, false), outcome)
        verify(control, never()).request(any(), any(), any(), any(), anyOrNull(), any())
    }

    @Test
    fun `nothing of a call leaves from a new mailbox that writes nothing yet`() = runTest {
        for (sent in listOf(offer, signal)) {
            val control: MediatorControlClient = mock()
            val navia: NaviaManager = mock()
            val pay: PayFunding = mock()
            whenever(links.owns(any())).thenReturn(false)
            val waits: NewMailboxWait = mock { onBlocking { holdsSealing(peer.ourDid) } doReturn true }

            val outcome = CallSignalSender(control, navia, CallSignalCodec(), pay, dagger.Lazy { links }, FakeUiState(), waits = dagger.Lazy { waits }).send(peer, sent)

            assertEquals(RelayOutcome.Failed(CallFailure.UNAVAILABLE, false), outcome)
            verifyNoInteractions(control, navia, pay)
        }
    }

    /** A linked device's sender, whose contact [silent] has not been heard from and whose phone does not answer. */
    private fun introducing(silent: Boolean, control: MediatorControlClient, navia: NaviaManager, requests: RootRequests, mailbox: Boolean = false) = CallSignalSender(
        control,
        navia,
        CallSignalCodec(),
        PayFunding.None,
        dagger.Lazy { links },
        FakeUiState(),
        introductions = dagger.Lazy { Introductions({ false }, { it }, { it }, { _, _ -> !silent }, { _, _ -> "c1" }, { requests }, { false }, {}, TestScope(), offMain = { mailbox }) },
    )

    @Test
    fun `an offer to a contact that cannot know this device fails with a silent phone and relays nothing, and a heard one asks nobody`() = runTest {
        whenever(links.owns(any())).thenReturn(false)
        val silentControl: MediatorControlClient = mock()
        val silentNavia: NaviaManager = mock()
        val silentPhone: RootRequests = mock { onBlocking { askOnce(any(), any(), any(), any(), anyOrNull()) } doReturn RootRequests.Reply.TimedOut }

        val refused = introducing(silent = true, silentControl, silentNavia, silentPhone).send(peer, offer)

        assertEquals(RelayOutcome.Failed(CallFailure.UNAVAILABLE, false), refused)
        verifyNoInteractions(silentControl, silentNavia)
        verify(silentPhone).askOnce(eq(LinkItems.OP_ANNOUNCE), any(), eq(3_000L), any(), anyOrNull())

        // From a chat that is still on a mailbox nobody is asked
        val unasked: RootRequests = mock()
        assertEquals(refused, introducing(silent = true, silentControl, silentNavia, unasked, mailbox = true).send(peer, offer))
        verifyNoInteractions(silentControl, silentNavia, unasked)

        val control: MediatorControlClient = mock()
        whenever(control.request(any(), any(), any(), any(), anyOrNull(), any())).thenReturn(ControlResult.Acked)
        val navia: NaviaManager = mock()
        whenever(navia.packDirectIfOpen(any(), any(), any())).thenReturn("""{"protected":"x"}""")
        whenever(navia.callTokenIfOpen(any(), any())).thenReturn(CallTokenKat.aliceRingsBob.token)
        val phone: RootRequests = mock()

        assertEquals(RelayOutcome.Acked, introducing(silent = false, control, navia, phone).send(peer, offer))
        verifyNoInteractions(phone)
    }

    @Test
    fun `the pack check reads the registries and packs nothing`() = runTest {
        val navia: NaviaManager = mock()
        whenever(navia.isMailboxDidIfOpen(peer.ourDid)).thenReturn(true)
        whenever(links.owns(peer.ourDid)).thenReturn(true)
        val sender = CallSignalSender(mock(), navia, CallSignalCodec(), PayFunding.None, dagger.Lazy { links }, FakeUiState())

        assertEquals(true, sender.canPack(peer))

        whenever(links.owns(peer.ourDid)).thenReturn(false)
        assertEquals(false, sender.canPack(peer))
        verify(navia, never()).packPeerDirectIfOpen(any(), any(), any())
        verify(navia, never()).packDirectIfOpen(any(), any(), any())
    }

    @Test
    fun `should say a signal may be with the relay from before its request is written until it is known not to be`() = runTest {
        val offline = ControlResult.NotSent(ControlResult.NotSent.Reason.FEATURE_NOT_LISTED)
        val refused = ControlResult.Nacked(NackCode.RATE_LIMITED, null)
        class Case(val name: String, val answers: List<ControlResult>, val mayBeOut: Boolean)
        for (case in listOf(
            Case("taken", listOf(ControlResult.Acked), mayBeOut = true),
            Case("never left", listOf(offline), mayBeOut = false),
            Case("refused", listOf(refused), mayBeOut = false),
            Case("no answer, then no way to send", listOf(ControlResult.TimedOut, offline), mayBeOut = true),
            Case("no answer, then refused", listOf(ControlResult.ConnectionLost, refused), mayBeOut = true),
        )) {
            val control: MediatorControlClient = mock { on { connection } doReturn MutableStateFlow(null) }
            val answers = ArrayDeque(case.answers)
            val said = mutableListOf<Boolean>()
            val whileWritten = mutableListOf<Boolean?>()
            whenever(control.request(any(), any(), any(), any(), anyOrNull(), any())).thenAnswer {
                whileWritten += said.lastOrNull()
                answers.removeFirst()
            }
            whenever(links.owns(any())).thenReturn(false)
            val navia: NaviaManager = mock()
            whenever(navia.packDirectIfOpen(any(), any(), any())).thenReturn("""{"protected":"x"}""")
            whenever(navia.callTokenIfOpen(any(), any())).thenReturn(CallTokenKat.aliceRingsBob.token)

            CallSignalSender(control, navia, CallSignalCodec(), PayFunding.None, dagger.Lazy { links }, FakeUiState()).send(peer, signal) { said += it }

            assertEquals(case.name, List(case.answers.size) { true }, whileWritten)
            assertEquals(case.name, case.mayBeOut, said.last())
        }
    }

    @Test
    fun `should settle each answer of the mediator as the design says`() = runTest {
        assertEquals(RelayOutcome.Acked, outcomeOf(ControlResult.Acked).first)
        assertEquals("replayed means the first attempt went through", RelayOutcome.Acked, outcomeOf(ControlResult.Nacked(NackCode.REPLAYED, null)).first)
        assertEquals(RelayOutcome.Failed(CallFailure.NOT_CALLABLE, false), outcomeOf(ControlResult.Nacked(NackCode.NOT_CALLABLE, null)).first)
        assertEquals(RelayOutcome.Failed(CallFailure.RATE_LIMITED, false), outcomeOf(ControlResult.Nacked(NackCode.RATE_LIMITED, null)).first)
    }

    @Test
    fun `should send once more under a fresh id after a stale session, and only once`() = runTest {
        assertEquals(RelayOutcome.Acked, outcomeOf(ControlResult.Nacked(NackCode.STALE_SESSION, null), ControlResult.Acked).first)
        assertEquals(
            RelayOutcome.Failed(CallFailure.UNAVAILABLE, false),
            outcomeOf(ControlResult.Nacked(NackCode.STALE_SESSION, null), ControlResult.Nacked(NackCode.STALE_SESSION, null)).first,
        )
    }

    @Test
    fun `should fund the callee with a ring mark and send once more when the mediator wants payment`() = runTest {
        val wallet = MemoryWallet().apply { give("2026-12", 2) }
        val funds = ScriptedFunds()
        val pay = engineOf(wallet = wallet, funds = funds)

        val outcome = outcomeOf(ControlResult.Nacked(NackCode.PAYMENT_REQUIRED, null), ControlResult.Acked, pay = pay)

        assertEquals(RelayOutcome.Acked, outcome.first)
        assertEquals(listOf(listOf(peer.ourDid to MarkKind.IN), listOf(peer.peerDid to MarkKind.RING)), funds.frames.map { frame -> frame.map { it.did to it.kind } })
        assertEquals(2, wallet.spentCount("2026-12"))
    }

    @Test
    fun `should mark the own did for answers on the first call only`() = runTest {
        val wallet = MemoryWallet().apply { give("2026-12", 3) }
        val funds = ScriptedFunds()
        val pay = engineOf(wallet = wallet, funds = funds)

        outcomeOf(ControlResult.Acked, pay = pay)
        outcomeOf(ControlResult.Acked, pay = pay)

        assertEquals(listOf(listOf(peer.ourDid to MarkKind.IN)), funds.frames.map { frame -> frame.map { it.did to it.kind } })
        assertEquals(1, wallet.spentCount("2026-12"))
    }

    @Test
    fun `should mark the own did before the offer only, never for another signal`() = runTest {
        val asked = ArrayList<MarkKind>()
        val pay = object : PayFunding by PayFunding.None {
            override suspend fun fund(dids: Collection<String>, kind: MarkKind, ownDid: String?, group: Boolean): FundResult {
                asked += kind
                return FundResult(emptySet(), emptySet(), emptySet())
            }
        }
        val control: MediatorControlClient = mock()
        whenever(control.request(any(), any(), any(), any(), anyOrNull(), any())).thenReturn(ControlResult.Acked)
        whenever(links.owns(any())).thenReturn(false)
        val navia: NaviaManager = mock()
        whenever(navia.packDirectIfOpen(any(), any(), any())).thenReturn("""{"protected":"x"}""")
        whenever(navia.callTokenIfOpen(any(), any())).thenReturn(CallTokenKat.aliceRingsBob.token)
        val sender = CallSignalSender(control, navia, CallSignalCodec(), pay, dagger.Lazy { links }, FakeUiState())

        sender.send(peer, signal)
        assertEquals(emptyList<MarkKind>(), asked)

        sender.send(peer, offer)
        assertEquals(listOf(MarkKind.IN), asked)
    }

    @Test
    fun `should not end the send loop when the own mark throws`() = runTest {
        val pay = object : PayFunding by PayFunding.None {
            override suspend fun fund(dids: Collection<String>, kind: MarkKind, ownDid: String?, group: Boolean): FundResult = throw IllegalStateException("gate closed")
        }

        val outcome = outcomeOf(ControlResult.Acked, pay = pay)

        assertEquals(RelayOutcome.Acked, outcome.first)
    }

    @Test
    fun `should fail before ringing when the own mark is missing and enforcement is on`() = runTest {
        val control: MediatorControlClient = mock()
        whenever(links.owns(any())).thenReturn(false)
        val navia: NaviaManager = mock()
        whenever(navia.packDirectIfOpen(any(), any(), any())).thenReturn("""{"protected":"x"}""")
        whenever(navia.callTokenIfOpen(any(), any())).thenReturn(CallTokenKat.aliceRingsBob.token)
        val sender = CallSignalSender(control, navia, CallSignalCodec(), PayFunding.None, dagger.Lazy { links }, FakeUiState(enforcedNow = true))

        assertEquals(RelayOutcome.Failed(CallFailure.NEEDS_SUBSCRIPTION, false), sender.send(peer, offer))
        verify(control, never()).request(any(), any(), any(), any(), anyOrNull(), any())
    }

    @Test
    fun `should say the call needs a subscription when there is no token, and refuse it when the callee is still unpaid after funding`() = runTest {
        val refused = RelayOutcome.Failed(CallFailure.REFUSED, false)
        assertEquals(RelayOutcome.Failed(CallFailure.NEEDS_SUBSCRIPTION, false), outcomeOf(ControlResult.Nacked(NackCode.PAYMENT_REQUIRED, null), pay = engineOf()).first)

        val wallet = MemoryWallet().apply { give("2026-12", 3) }
        val twice = outcomeOf(ControlResult.Nacked(NackCode.PAYMENT_REQUIRED, null), ControlResult.Nacked(NackCode.PAYMENT_REQUIRED, null), pay = engineOf(wallet = wallet))
        assertEquals(refused, twice.first)
        assertEquals(2, wallet.spentCount("2026-12"))
    }

    @Test
    fun `a group ring and its cancel go to the member with its ring token, each with its wake, and not_callable ends them`() = runTest {
        val member = "did:peer:2.EzMemberGroupDid"
        val control: MediatorControlClient = mock()
        whenever(control.request(any(), any(), any(), any(), anyOrNull(), any())).thenReturn(ControlResult.Nacked(NackCode.NOT_CALLABLE, null))
        whenever(links.owns(any())).thenReturn(false)
        val navia: NaviaManager = mock()
        val inner = argumentCaptor<String>()
        whenever(navia.packDirectIfOpen(inner.capture(), eq(peer.ourDid), eq(member))).thenReturn("""{"protected":"x"}""")

        val sender = CallSignalSender(control, navia, CallSignalCodec(), PayFunding.None, dagger.Lazy { links }, FakeUiState())
        val groupRing = GroupRingSender.Ring("8C5D2F7A-3B1E-4C9D-A6F0-1E2D3C4B5A69", "6f1c2b3a-0d4e-4f5a-8b6c-7d8e9f0a1b2c", peer.ourDid, member, Base64Url.decode("1xM_C_XqsiFMQC7YqobxFeIkcZb03Fg2e-a9n9Aa94I")!!)

        assertFalse(sender.ringGroup(groupRing, ttlS = 31))
        sender.cancelGroupRing(groupRing) { true }

        val members = argumentCaptor<JSONObject>()
        verify(control, times(2)).request(eq("https://didcomm.org/navia/1.0/call-relay"), any(), members.capture(), any(), anyOrNull(), any())
        for (relay in members.allValues) {
            assertEquals(member, relay.getString("next"))
            assertEquals("1xM_C_XqsiFMQC7YqobxFeIkcZb03Fg2e-a9n9Aa94I", relay.getString("auth"))
        }
        assertEquals(listOf("ring" to 31, "cancel" to 60), members.allValues.map { it.getJSONObject("wake").getString("kind") to it.getInt("ttl_s") })
        val frames = inner.allValues.map(::JSONObject)
        assertEquals(listOf("gcall-ring", "gcall-end"), frames.map { it.getString("type").removePrefix("https://didcomm.org/navia/1.0/") })
        for (frame in frames) assertEquals("6f1c2b3a-0d4e-4f5a-8b6c-7d8e9f0a1b2c", frame.getJSONObject("body").getString("call_id"))
    }

    @Test
    fun `a linked device sends its group ring and cancel from its own DID, and rings nobody from a mailbox`() = runTest {
        val device = "did:peer:2.EzOurDesktop"
        val member = "did:peer:2.EzMemberGroupDid"
        val ring = GroupRingSender.Ring("g", "c", peer.ourDid, member, ByteArray(32))
        val devices = object : CallDevices by CallDevices.None {
            override suspend fun ownDevice(ourRoot: String): String = device
        }
        for (mailbox in listOf(false, true)) {
            val control: MediatorControlClient = mock()
            whenever(control.request(any(), any(), any(), any(), anyOrNull(), any())).thenReturn(ControlResult.Acked)
            whenever(links.owns(any())).thenAnswer { mailbox && it.getArgument<String>(0) == device }
            val navia: NaviaManager = mock()
            // It holds no key of the root, so a pack from it fails as the real one does
            whenever(navia.packDirectIfOpen(any(), eq(peer.ourDid), any())).thenThrow(IllegalStateException("no key"))
            whenever(navia.packDirectIfOpen(any(), eq(device), eq(member))).thenReturn("""{"protected":"x"}""")
            val sender = CallSignalSender(control, navia, CallSignalCodec(), PayFunding.None, dagger.Lazy { links }, FakeUiState(), dagger.Lazy { devices })

            assertEquals("mailbox=$mailbox", !mailbox, sender.ringGroup(ring, ttlS = 31))
            sender.cancelGroupRing(ring) { true }

            verify(control, times(if (mailbox) 0 else 2)).request(any(), any(), any(), any(), anyOrNull(), any())
        }
    }

    @Test
    fun `a group ring's cancel goes again as the same frame while it is wanted and nobody answers`() = runTest {
        val lost = ControlResult.ConnectionLost
        val offline = ControlResult.NotSent(ControlResult.NotSent.Reason.NOT_CONNECTED)
        val refused = ControlResult.Nacked(NackCode.NOT_CALLABLE, null)
        val stale = ControlResult.Nacked(NackCode.STALE_SESSION, null)
        class Case(val name: String, val answers: List<ControlResult>, val sent: Int, val ids: Int = 1, val wanted: Int = Int.MAX_VALUE)
        listOf(
            Case("taken", listOf(ControlResult.Acked), sent = 1),
            Case("lost, offline, no answer, then taken", listOf(lost, offline, ControlResult.TimedOut, ControlResult.Acked), sent = 4),
            Case("refused", listOf(refused), sent = 1),
            Case("refused after a loss", listOf(lost, refused), sent = 2),
            Case("a stale session, once under a new id", listOf(stale, stale), sent = 2, ids = 2),
            Case("wanted for two attempts", listOf(lost), sent = 2, wanted = 3),
            Case("not wanted", listOf(lost), sent = 0, wanted = 0),
        ).forEach { case ->
            val control: MediatorControlClient = mock { on { connection } doReturn MutableStateFlow(null) }
            val answers = ArrayDeque(case.answers)
            val frames = mutableListOf<Pair<String, String>>()
            whenever(control.request(any(), any(), any(), any(), anyOrNull(), any())).thenAnswer {
                frames += it.getArgument<String>(3) to it.getArgument<JSONObject>(2).toString()
                if (answers.size > 1) answers.removeFirst() else answers.first()
            }
            whenever(links.owns(any())).thenReturn(false)
            val navia: NaviaManager = mock()
            whenever(navia.packDirectIfOpen(any(), any(), any())).thenReturn("""{"protected":"x"}""")
            val sender = CallSignalSender(control, navia, CallSignalCodec(), PayFunding.None, dagger.Lazy { links }, FakeUiState())
            val ring = GroupRingSender.Ring("g", "c", peer.ourDid, "did:peer:2.EzMemberGroupDid", ByteArray(32))

            var asked = 0
            sender.cancelGroupRing(ring) { asked++ < case.wanted }

            assertEquals(case.name, case.sent, frames.size)
            assertEquals(case.name, minOf(case.ids, case.sent), frames.map { it.first }.distinct().size)
            assertEquals(case.name, minOf(1, case.sent), frames.map { it.second }.distinct().size)
        }
    }

    @Test
    fun `a group ring counts as taken unless the mediator refused it or it never left`() = runTest {
        val results = mapOf(
            ControlResult.Acked to true,
            ControlResult.TimedOut to true,
            ControlResult.ConnectionLost to true,
            ControlResult.NotSent(ControlResult.NotSent.Reason.NOT_CONNECTED) to false,
            ControlResult.Nacked(NackCode.NOT_CALLABLE, null) to false,
        )
        for ((result, taken) in results) {
            val control: MediatorControlClient = mock()
            whenever(control.request(any(), any(), any(), any(), anyOrNull(), any())).thenReturn(result)
            whenever(links.owns(any())).thenReturn(false)
            val navia: NaviaManager = mock()
            whenever(navia.packDirectIfOpen(any(), any(), any())).thenReturn("""{"protected":"x"}""")
            val sender = CallSignalSender(control, navia, CallSignalCodec(), PayFunding.None, dagger.Lazy { links }, FakeUiState())

            assertEquals("$result", taken, sender.ringGroup(GroupRingSender.Ring("g", "c", peer.ourDid, "did:peer:2.EzMemberGroupDid", ByteArray(32)), ttlS = 31))
        }
    }
}
