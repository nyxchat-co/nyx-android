package com.nyx.nyxchat.data.call

import com.nyx.nyxchat.CallTokenKat
import com.nyx.nyxchat.data.navia.NaviaManager
import com.nyx.nyxchat.data.websocket.control.MediatorControlClient
import com.nyx.nyxchat.data.websocket.control.MediatorDirectFrame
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
import kotlinx.coroutines.test.runTest
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.mock
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The frames of the mediator's own fixtures (`resources/calls`), against what this app builds and reads. */
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class MediatorCallFixtureTest {

    private val control: MediatorControlClient = mock()
    private val links: MailboxLinks = mock()

    private fun fixture(name: String): JSONObject =
        JSONObject(checkNotNull(javaClass.getResourceAsStream("/calls/$name.json")).use { String(it.readBytes(), Charsets.UTF_8) })

    /** The body of a fixture's frame without `session`, which the control client adds. */
    private fun members(name: String): Map<*, *> = (plain(fixture(name).getJSONObject("body")) as Map<*, *>) - "session"

    private fun plain(value: Any): Any = when (value) {
        is JSONObject -> value.keys().asSequence().associateWith { plain(value.get(it)) }
        is JSONArray -> (0 until value.length()).map { plain(value.get(it)) }
        else -> value
    }

    private suspend fun relayed(signal: CallSignal): Map<*, *> {
        val relay = fixture("call-relay-ring").getJSONObject("body")
        whenever(control.request(any(), any(), any(), any(), anyOrNull(), any())).thenReturn(ControlResult.Acked)
        whenever(links.owns(any())).thenReturn(false)
        val navia: NaviaManager = mock()
        whenever(navia.packDirectIfOpen(any(), any(), any())).thenReturn(relay.getJSONObject("json").toString())
        whenever(navia.callTokenIfOpen(any(), any())).thenReturn(CallTokenKat.aliceRingsBob.token)
        val peer = CallPeer("c1", "did:peer:2.Ez6LSours", relay.getString("next"))

        CallSignalSender(control, navia, CallSignalCodec(), PayFunding.None, dagger.Lazy { links }, FakeUiState()).send(peer, signal)

        val members = argumentCaptor<JSONObject>()
        verify(control).request(any(), any(), members.capture(), any(), anyOrNull(), any())
        return plain(members.firstValue) as Map<*, *>
    }

    @Test
    fun `an offer's relay has the members and the ring wake of call-relay-ring`() = runTest {
        assertEquals(members("call-relay-ring"), relayed(CallSignal.Offer(CALL, seq = 1, media = CallMedia.AUDIO, sdp = "v=0")))
    }

    @Test
    fun `a relay that wakes nobody has the members of call-relay-plain`() = runTest {
        val sent = relayed(CallSignal.End(CALL, seq = 3, reason = CallEndReason.HANGUP))

        val expected = members("call-relay-plain")
        assertEquals(expected.keys, sent.keys)
        // Each signal has its own ttl_s
        assertEquals(expected - "ttl_s", sent - "ttl_s")
    }

    @Test
    fun `the ice-servers request and release are the mediator's, and its reply is a grant`() = runTest {
        val reply = fixture("ice-servers-reply")
        whenever(control.request(any(), any(), any(), any(), anyOrNull(), any()))
            .thenReturn(ControlResult.Replied(reply.getString("type"), reply.getJSONObject("body").toString()), ControlResult.Acked)
        val client = IceServersClient(control, dagger.Lazy { links })

        val grant = (client.request() as GrantResult.Granted).grant
        client.release(grant.usernames.single())

        assertEquals(600L, grant.ttlSeconds)
        assertEquals(4, grant.servers.single().urls.size)
        val types = argumentCaptor<String>()
        val sent = argumentCaptor<JSONObject>()
        verify(control, times(2)).request(types.capture(), any(), sent.capture(), any(), anyOrNull(), any())
        assertEquals(listOf("ice-servers-request", "ice-servers-release").map { fixture(it).getString("type") }, types.allValues)
        assertEquals(listOf(members("ice-servers-request"), members("ice-servers-release")), sent.allValues.map { plain(it) })
    }

    @Test
    fun `the nacks read as the failures the screens word`() = runTest {
        val words = mapOf("nack-not-callable" to CallFailure.NOT_CALLABLE, "nack-rate-limited" to CallFailure.RATE_LIMITED, "nack-unavailable" to CallFailure.UNAVAILABLE)
        for ((name, failure) in words) {
            val nack = MediatorDirectFrame.nackOf(fixture(name).getJSONObject("body").toString())
            whenever(control.request(any(), any(), any(), any(), anyOrNull(), any())).thenReturn(ControlResult.Nacked(nack.code, nack.retryAfterSeconds))

            val result = IceServersClient(control, dagger.Lazy { links }).request()

            assertEquals(name, failure, (result as GrantResult.Refused).failure)
        }
        assertEquals(42L, MediatorDirectFrame.nackOf(fixture("nack-rate-limited").getJSONObject("body").toString()).retryAfterSeconds)
    }

    private companion object {
        val CALL = requireNotNull(CallId.parse("6f1c2b0e-8d3a-4e55-9a7b-0123456789ab"))
    }
}
