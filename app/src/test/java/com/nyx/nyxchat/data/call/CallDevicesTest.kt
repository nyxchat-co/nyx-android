package com.nyx.nyxchat.data.call

import com.nyx.nyxchat.data.navia.NaviaManager
import com.nyx.nyxchat.data.websocket.control.MediatorControlClient
import com.nyx.nyxchat.data.whistle.MailboxLinks
import com.nyx.nyxchat.domain.call.model.CallEndReason
import com.nyx.nyxchat.domain.call.model.CallFailure
import com.nyx.nyxchat.domain.call.model.CallId
import com.nyx.nyxchat.domain.call.model.CallMedia
import com.nyx.nyxchat.domain.call.model.CallPeer
import com.nyx.nyxchat.domain.call.model.CallSignal
import com.nyx.nyxchat.domain.pay.FakeUiState
import com.nyx.nyxchat.domain.pay.PayFunding
import com.nyx.nyxchat.domain.websocket.model.ControlResult
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** A call between accounts of several devices (protocol 10.4): who a signal is sent to, as whom, and with which ring token. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class CallDevicesTest {

    private val callId = requireNotNull(CallId.parse("6f1c2b0e-8d3a-4e55-9a7b-0123456789ab"))
    private val peer = CallPeer("c1", "did:peer:2.EzOurRoot", "did:peer:2.EzPeerRoot")
    private val tablet = "did:peer:2.EzPeerTablet"
    private val offer = CallSignal.Offer(callId, seq = 1, media = CallMedia.AUDIO, sdp = "v=0")

    private val control: MediatorControlClient = mock()
    private val navia: NaviaManager = mock()
    private val links: MailboxLinks = mock()
    private val routes = CallRoutes()

    private class Devices(val callees: List<String>, val own: String, val given: Map<String, ByteArray> = emptyMap()) : CallDevices {
        override suspend fun calleeDevices(peerRoot: String) = callees

        override suspend fun ownDevice(ourRoot: String) = own

        override suspend fun rootOf(did: String) = did

        override suspend fun givenToken(callee: String) = given[callee]
    }

    private suspend fun senderOf(devices: CallDevices): CallSignalSender {
        whenever(control.request(any(), any(), any(), any(), anyOrNull(), any())).thenReturn(ControlResult.Acked)
        whenever(links.owns(any())).thenReturn(false)
        whenever(navia.packDirectIfOpen(any(), any(), any())).thenReturn("""{"protected":"x"}""")
        whenever(navia.callTokenIfOpen(any(), any())).thenAnswer { (it.getArgument<String>(1)).toByteArray().copyOf(32) }
        return CallSignalSender(control, navia, CallSignalCodec(), PayFunding.None, dagger.Lazy { links }, FakeUiState(), dagger.Lazy { devices }, routes)
    }

    private suspend fun relays(times: Int): List<JSONObject> {
        val members = argumentCaptor<JSONObject>()
        verify(control, times(times)).request(eq("https://didcomm.org/navia/1.0/call-relay"), any(), members.capture(), any(), anyOrNull(), any())
        return members.allValues
    }

    @Test
    fun `an offer rings every device of the callee, one relay each, with the token for that device`() = runTest {
        val sender = senderOf(Devices(listOf(peer.peerDid, tablet), peer.ourDid))

        assertEquals(RelayOutcome.Acked, sender.send(peer, offer))

        val sent = relays(2)
        assertEquals(setOf(peer.peerDid, tablet), sent.map { it.getString("next") }.toSet())
        assertTrue(sent.all { it.getJSONObject("wake").getString("kind") == "ring" })
        assertEquals(2, sent.map { it.getString("auth") }.toSet().size)
    }

    @Test
    fun `a signal after one device answered goes to that device only, and end elsewhere to the others`() = runTest {
        val sender = senderOf(Devices(listOf(peer.peerDid, tablet), peer.ourDid))
        sender.send(peer, offer)
        routes.settle(callId, tablet)

        sender.send(peer, CallSignal.End(callId, seq = 2, reason = CallEndReason.HANGUP))
        sender.send(peer, CallSignal.End(callId, seq = 3, reason = CallEndReason.ELSEWHERE))

        val sent = relays(4).map { it.getString("next") }
        assertEquals(listOf(tablet, peer.peerDid), sent.drop(2))
    }

    @Test
    fun `an end of a call we placed carries the cancel wake to every device not settled with`() = runTest {
        val sender = senderOf(Devices(listOf(peer.peerDid, tablet), peer.ourDid))
        sender.send(peer, offer)

        sender.send(peer, CallSignal.End(callId, seq = 2, reason = CallEndReason.TIMEOUT))
        routes.settle(callId, tablet)
        sender.send(peer, CallSignal.End(callId, seq = 3, reason = CallEndReason.HANGUP))
        sender.send(peer, CallSignal.End(callId, seq = 4, reason = CallEndReason.ELSEWHERE))

        val wakes = relays(6).drop(2).map { it.optJSONObject("wake")?.getString("kind") }
        assertEquals(listOf("cancel", "cancel", null, "cancel"), wakes)
    }

    @Test
    fun `an end of a call we were called into carries no wake`() = runTest {
        val sender = senderOf(Devices(listOf(peer.peerDid), peer.ourDid))

        sender.send(peer, CallSignal.End(callId, seq = 2, reason = CallEndReason.DECLINED))

        assertFalse(relays(1).single().has("wake"))
    }

    @Test
    fun `a linked device rings with the tokens the main device gave it and sends as its own device`() = runTest {
        val given = mapOf(peer.peerDid to ByteArray(32) { 1 }, tablet to ByteArray(32) { 2 })
        val sender = senderOf(Devices(listOf(peer.peerDid, tablet), own = "did:peer:2.EzOurPhone", given = given))

        assertEquals(RelayOutcome.Acked, sender.send(peer, offer))

        verify(navia).packDirectIfOpen(any(), eq("did:peer:2.EzOurPhone"), eq(tablet))
        verify(navia).packDirectIfOpen(any(), eq("did:peer:2.EzOurPhone"), eq(peer.peerDid))
        verify(navia, times(0)).callTokenIfOpen(any(), any())
        assertEquals(setOf(com.nyx.nyxchat.utils.Base64Url.encode(given.getValue(peer.peerDid)), com.nyx.nyxchat.utils.Base64Url.encode(given.getValue(tablet))), relays(2).map { it.getString("auth") }.toSet())
    }

    @Test
    fun `a linked device with no token for a callee device does not ring it and rings the rest`() = runTest {
        val sender = senderOf(Devices(listOf(peer.peerDid, tablet), own = "did:peer:2.EzOurPhone", given = mapOf(tablet to ByteArray(32) { 2 })))

        val outcome = sender.send(peer, offer)

        assertEquals(RelayOutcome.Acked, outcome)
        assertEquals(listOf(tablet), relays(1).map { it.getString("next") })
    }

    @Test
    fun `a call no device of the callee takes fails with the first device's failure`() = runTest {
        val sender = senderOf(Devices(listOf(peer.peerDid), own = "did:peer:2.EzOurPhone"))

        assertEquals(RelayOutcome.Failed(CallFailure.UNAVAILABLE, mayHaveBeenQueued = false), sender.send(peer, offer))
    }
}
