package com.nyx.nyxchat.data.prekey

import com.nyx.nyxchat.TestNyxChatApplication
import com.nyx.nyxchat.data.websocket.control.MediatorControlClient
import com.nyx.nyxchat.data.whistle.MailboxLinks
import com.nyx.nyxchat.data.whistle.NoMailboxDids
import com.nyx.nyxchat.domain.websocket.model.ControlResult
import com.nyx.nyxchat.domain.websocket.model.ControlResult.NotSent.Reason
import com.nyx.nyxchat.domain.websocket.model.NackCode
import com.nyx.nyxchat.utils.Base64Url
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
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

@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class)
class MediatorInviteKeysTest {

    private val client: MediatorControlClient = mock()
    private val mailboxes: MailboxLinks = mock()
    private val mailboxDids = NoMailboxDids
    private val keys = MediatorInviteKeys(client, mailboxes, mailboxDids)
    private val did = "did:peer:2.EzInvite"
    private val kem = ByteArray(1184) { 3 }

    private suspend fun answers(first: ControlResult, vararg more: ControlResult) {
        whenever(client.request(any(), any(), any(), any(), anyOrNull(), any())).thenReturn(first, *more)
    }

    private fun reply(vararg members: Pair<String, Any>) = ControlResult.Replied("https://didcomm.org/navia/1.0/prekey", org.json.JSONObject(members.toMap()).toString())

    private val stored get() = reply("request_id" to "r", "did" to did)

    private fun withKem(key: String) = reply("request_id" to "r", "did" to did, "kem" to key)

    @Test
    fun `a put is stored only on the prekey reply for its did`() = runTest {
        answers(stored)
        assertEquals(KeyResult.Ok(Unit), keys.publish(did, kem))
    }

    @Test
    fun `a put that is not stored fails for good unless the cause may pass`() = runTest {
        val permanent = listOf(
            ControlResult.Acked,
            ControlResult.NotSent(Reason.FEATURE_NOT_LISTED),
            ControlResult.Nacked(NackCode.FORBIDDEN, null),
            reply("request_id" to "r", "did" to "did:peer:2.EzOther"),
        )
        val transient = listOf(
            ControlResult.Nacked(NackCode.RATE_LIMITED, 42),
            ControlResult.Nacked(NackCode.UNAVAILABLE, null),
            ControlResult.NotSent(Reason.NOT_CONNECTED),
            ControlResult.ConnectionLost,
        )
        for (result in permanent) {
            answers(result)
            assertEquals("$result", KeyResult.Failed(permanent = true), keys.publish(did, kem))
        }
        for (result in transient) {
            answers(result)
            assertEquals("$result", KeyResult.Failed(permanent = false), keys.publish(did, kem))
        }
    }

    @Test
    fun `a fetch hands over the stored key`() = runTest {
        answers(withKem(Base64Url.encode(kem)))
        val got = keys.fetch(did)
        assertArrayEquals(kem, (got as KeyResult.Ok).value)
    }

    @Test
    fun `a fetch fails for good on gone, a bare ACK, another did and a key that is not 1184 canonical bytes`() = runTest {
        val permanent = listOf(
            ControlResult.Nacked(NackCode.GONE, null),
            ControlResult.Acked,
            reply("request_id" to "r", "did" to "did:peer:2.EzOther", "kem" to Base64Url.encode(kem)),
            withKem(Base64Url.encode(kem.copyOf(1183))),
            withKem(java.util.Base64.getUrlEncoder().encodeToString(kem)),
        )
        for (result in permanent) {
            answers(result)
            assertEquals("$result", KeyResult.Failed(permanent = true), keys.fetch(did))
        }
    }

    @Test
    fun `a fetch asked again after a timeout carries a fresh id, and one after a lost connection is not asked again`() = runTest {
        answers(ControlResult.TimedOut, withKem(Base64Url.encode(kem)))
        keys.fetch(did)
        val ids = argumentCaptor<String>()
        verify(client, times(2)).request(any(), any(), any(), ids.capture(), anyOrNull(), any())
        assertNotEquals(ids.firstValue, ids.secondValue)

        val lost: MediatorControlClient = mock()
        whenever(lost.request(any(), any(), any(), any(), anyOrNull(), any())).thenReturn(ControlResult.ConnectionLost)
        assertEquals(KeyResult.Failed(permanent = false), MediatorInviteKeys(lost, mailboxes, mailboxDids).fetch(did))
        verify(lost, times(1)).request(any(), any(), any(), any(), anyOrNull(), any())
    }
}
