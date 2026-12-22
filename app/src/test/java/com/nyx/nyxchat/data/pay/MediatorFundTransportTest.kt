package com.nyx.nyxchat.data.pay

import com.nyx.nyxchat.data.websocket.control.MediatorControlClient
import com.nyx.nyxchat.data.whistle.ControlReply
import com.nyx.nyxchat.data.whistle.MailboxLinks
import com.nyx.nyxchat.domain.pay.FundItem
import com.nyx.nyxchat.domain.pay.FundReply
import com.nyx.nyxchat.domain.pay.MarkKind
import com.nyx.nyxchat.domain.websocket.model.ControlResult
import com.nyx.nyxchat.domain.whistle.MailboxDids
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

    private companion object {
        const val MAILBOX = "did:peer:2.Ez6LSmailbox"
        const val PEER = "did:peer:2.Ez6LSpeer"
    }
}
