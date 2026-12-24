package com.nyx.nyxchat.data.pay

import com.nyx.nyxchat.data.websocket.control.MediatorConnection
import com.nyx.nyxchat.data.websocket.control.MediatorControlClient
import com.nyx.nyxchat.data.websocket.control.MediatorPay
import com.nyx.nyxchat.data.websocket.control.MediatorSession
import com.nyx.nyxchat.data.whistle.ControlReply
import com.nyx.nyxchat.data.whistle.MailboxLinks
import com.nyx.nyxchat.domain.pay.FundItem
import com.nyx.nyxchat.domain.pay.FundReply
import com.nyx.nyxchat.domain.pay.MarkKind
import com.nyx.nyxchat.domain.pay.PayEpoch
import com.nyx.nyxchat.domain.websocket.model.ControlResult
import com.nyx.nyxchat.domain.websocket.model.NackCode
import com.nyx.nyxchat.domain.whistle.MailboxDids
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class MediatorFundTransportTest {

    private val control: MediatorControlClient = mock()
    private val links: MailboxLinks = mock()
    private val dids: MailboxDids = mock()
    private val transport = MediatorFundTransport(control, links, dids)

    private fun item(did: String) = FundItem(did, MarkKind.IN, ByteArray(32))

    private fun funded(count: Int) = ControlReply(
        ControlResult.Replied("https://didcomm.org/navia/1.0/funded", """{"results":[${List(count) { "\"ok\"" }.joinToString(",")}]}"""),
        0,
    )

    @Test
    fun `a fund from a mailbox goes on its own link and carries only the dids given for that chat`() = runTest {
        whenever(dids.isMailboxOrUnknown(MAILBOX)).thenReturn(true)
        whenever(links.isUp(MAILBOX)).thenReturn(true)
        whenever(links.request(eq(MAILBOX), any(), any(), any(), any())).thenReturn(funded(2))

        val reply = transport.fund(listOf(item(MAILBOX), item(PEER)), via = MAILBOX)

        assertEquals(listOf("ok", "ok"), (reply as FundReply.Results).words)
        val members = argumentCaptor<JSONObject>()
        verify(links).request(eq(MAILBOX), any(), any(), members.capture(), any())
        val sent = members.firstValue.getJSONArray("items")
        assertEquals(setOf(MAILBOX, PEER), (0 until sent.length()).map { sent.getJSONObject(it).getString("did") }.toSet())
        verify(control, never()).request(any(), any(), any(), any(), anyOrNull(), any())
    }

    @Test
    fun `a mailbox whose link is down is not dialled for a fund`() = runTest {
        whenever(links.isUp(MAILBOX)).thenReturn(false)

        assertEquals(FundReply.NotSent, transport.fund(listOf(item(PEER)), via = MAILBOX))

        // A request for a link that is down wakes it
        verify(links, never()).request(any(), any(), any(), any(), any())
    }

    @Test
    fun `a mailbox did never goes on the main socket and is answered gone there`() = runTest {
        whenever(dids.isMailboxOrUnknown(any())).thenReturn(false)
        whenever(dids.withoutMailboxes(any())).thenReturn(listOf(PEER))
        whenever(control.request(any(), any(), any(), any(), anyOrNull(), any())).thenReturn(ControlResult.Replied("https://didcomm.org/navia/1.0/funded", """{"results":["ok"]}"""))

        val reply = transport.fund(listOf(item(MAILBOX), item(PEER)), via = null)

        assertEquals(listOf("gone", "ok"), (reply as FundReply.Results).words)
        val members = argumentCaptor<JSONObject>()
        verify(control).request(any(), any(), members.capture(), any(), anyOrNull(), any())
        assertEquals(1, members.firstValue.getJSONArray("items").length())
    }

    @Test
    fun `the month is the one of the mediator's clock on the link that asks, whatever this phone's clock says`() {
        val january = PayEpoch.startMillis("2027-01")
        val minute = 60_000L
        listOf(
            Triple(0L, january, "2027-01"),
            Triple(0L, january - 1, "2026-12"),
            Triple(5 * minute, january + minute, "2026-12"),
            Triple(5 * minute, january + 5 * minute, "2027-01"),
            Triple(-5 * minute, january - 5 * minute, "2027-01"),
            Triple(null, january, "2026-12"),
            Triple(0L, PayEpoch.startMillis("2031-05"), "2026-12"),
        ).forEach { (aheadMs, now, expected) ->
            val session = MediatorSession(nonce = "", features = emptySet(), pay = MediatorPay(enforce = true, epoch = "2026-12", aheadMs = aheadMs))
            whenever(control.connection).thenReturn(MutableStateFlow(MediatorConnection(1, session)))
            whenever(links.session(MAILBOX)).thenReturn(session)
            val transport = MediatorFundTransport(control, links, dids) { now }

            assertEquals("$aheadMs at $now", listOf(expected, expected, null), listOf(null, MAILBOX, PEER).map { transport.sessionEpoch(it) })
        }
    }

    @Test
    fun `a frame that was not written, one over the rate limit and one with no answer are told apart`() = runTest {
        whenever(dids.withoutMailboxes(any())).thenReturn(listOf(PEER))
        listOf(
            ControlResult.NotSent(ControlResult.NotSent.Reason.entries.first()) to FundReply.NotSent,
            ControlResult.Nacked(NackCode.RATE_LIMITED, null) to FundReply.RateLimited,
            ControlResult.Nacked(NackCode.UNAVAILABLE, null) to FundReply.Unavailable,
            ControlResult.TimedOut to FundReply.Unavailable,
            ControlResult.ConnectionLost to FundReply.Unavailable,
        ).forEach { (result, expected) ->
            whenever(control.request(any(), any(), any(), any(), anyOrNull(), any())).thenReturn(result)

            assertEquals(expected, transport.fund(listOf(item(PEER)), via = null))
        }
    }

    private companion object {
        const val MAILBOX = "did:peer:2.Ez6LSmailbox"
        const val PEER = "did:peer:2.Ez6LSpeer"
    }
}
