package com.nyx.nyxchat.data.prekey

import com.nyx.nyxchat.TestNyxChatApplication
import com.nyx.nyxchat.data.websocket.control.MediatorControlClient
import com.nyx.nyxchat.data.whistle.ControlReply
import com.nyx.nyxchat.data.whistle.MailboxLinks
import com.nyx.nyxchat.data.whistle.NoMailboxDids
import com.nyx.nyxchat.domain.websocket.model.ControlResult
import com.nyx.nyxchat.domain.websocket.model.NackCode
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The slot frames against the fixtures the mediator's own tests read (`tests/fixtures/slot` of navia-server), and the answers a put, take and drop turn into. */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class)
class MediatorInviteSlotsTest {
    private val client: MediatorControlClient = mock()
    private val slots = MediatorInviteSlots(client, mock<MailboxLinks>(), NoMailboxDids)
    private val did = "did:peer:2.EzInvite"

    private fun fixture(name: String): JSONObject = JSONObject(javaClass.classLoader!!.getResourceAsStream("slot/$name.json")!!.use { String(it.readBytes()) })

    private val put = fixture("slot-put").getJSONObject("body")
    private val take = fixture("slot-take").getJSONObject("body")
    private val id = put.getString("id")
    private val blob = put.getString("blob")
    private val claim = ByteArray(16) { (0x64 + it).toByte() }

    private fun slotReply() = ControlResult.Replied(SlotCodec.TYPE_SLOT, fixture("slot-take-reply").getJSONObject("body").toString())

    private suspend fun answers(first: ControlResult, vararg more: ControlResult) {
        whenever(client.request(any(), any(), any(), any(), anyOrNull(), any())).thenReturn(first, *more)
    }

    @Test
    fun `a put sends the fixture's members and a take hands over the blob`() = runTest {
        assertEquals(put.getString("blob"), SlotCodec.putMembers(id, blob, 86400)!!.getString("blob"))
        assertEquals(put.getLong("ttl_s"), SlotCodec.putMembers(id, blob, 86400)!!.getLong("ttl_s"))
        assertEquals(take.getString("claim"), SlotCodec.takeMembers(id, take.getString("claim").let(com.nyx.nyxchat.utils.Base64Url::decode)!!)!!.getString("claim"))

        answers(slotReply())
        assertEquals(SlotResult.Ok(Unit), slots.put(did, id, blob, open = false, ttlMs = 86_400_000))
        assertEquals(SlotResult.Ok(blob), slots.take(id, claim, did))
    }

    @Test
    fun `an open put and a get send the fixture's members and a get hands over the blob`() = runTest {
        val openPut = fixture("slot-put-open").getJSONObject("body")
        val get = fixture("slot-get").getJSONObject("body")
        val openId = openPut.getString("id")
        val openBlob = openPut.getString("blob")

        assertEquals(true, SlotCodec.putMembers(openId, openBlob, 86400, open = true)!!.getBoolean("open"))
        assertEquals(openPut.toString().length, SlotCodec.putMembers(openId, openBlob, 86400, open = true)!!.put("session", openPut.getString("session")).toString().length)
        assertEquals(false, SlotCodec.putMembers(openId, openBlob, 86400)!!.has("open"))
        assertEquals(get.getString("id"), SlotCodec.getMembers(get.getString("id"))!!.getString("id"))

        val reply = fixture("slot-get-reply").getJSONObject("body")
        answers(ControlResult.Replied(SlotCodec.TYPE_SLOT, reply.toString()))
        assertEquals(SlotResult.Ok(reply.getString("blob")), slots.get(reply.getString("id"), did))
        answers(ControlResult.Nacked(NackCode.GONE, null))
        assertEquals(SlotResult.Gone, slots.get(reply.getString("id"), did))
    }

    @Test
    fun `a gone slot is a failed put, a gone take, and a done drop`() = runTest {
        answers(ControlResult.Nacked(NackCode.GONE, null))

        assertEquals(SlotResult.Failed(permanent = true), slots.put(did, id, blob, open = false, ttlMs = 86_400_000))
        assertEquals(SlotResult.Gone, slots.take(id, claim, did))
        assertEquals(SlotResult.Ok(Unit), slots.drop(did, id))
    }

    @Test
    fun `a rate limit carries its wait, and an answer for another slot or a short blob is refused`() = runTest {
        answers(ControlResult.Nacked(NackCode.RATE_LIMITED, 30))
        assertEquals(SlotResult.RateLimited(30), slots.take(id, claim, did))

        answers(ControlResult.Replied(SlotCodec.TYPE_SLOT, JSONObject().put("id", "AAAAAAAAAAAAAAAAAAAAAA").put("blob", blob).toString()))
        assertEquals(SlotResult.Failed(permanent = true), slots.take(id, claim, did))
        answers(ControlResult.Replied(SlotCodec.TYPE_SLOT, JSONObject().put("id", id).put("blob", blob.dropLast(1)).toString()))
        assertEquals(SlotResult.Failed(permanent = true), slots.take(id, claim, did))
        assertNull(SlotCodec.takeMembers(id, ByteArray(15)))
    }

    @Test
    fun `a take asked again after a timeout reuses its claim with a fresh frame id`() = runTest {
        answers(ControlResult.TimedOut, slotReply())

        assertEquals(SlotResult.Ok(blob), slots.take(id, claim, did))

        val members = argumentCaptor<JSONObject>()
        verify(client, times(2)).request(any(), any(), members.capture(), any(), anyOrNull(), any())
        assertEquals(members.firstValue.toString(), members.secondValue.toString())
    }

    @Test
    fun `a mailbox DID's slot frames go on its own link and never on the main socket`() = runTest {
        val links: MailboxLinks = mock()
        whenever(links.request(any(), any(), any(), any(), any())).thenReturn(ControlReply(slotReply(), 1))
        val mailboxSlots = MediatorInviteSlots(
            client,
            links,
            object : com.nyx.nyxchat.domain.whistle.MailboxDids {
                override suspend fun isMailbox(did: String) = true

                override suspend fun withoutMailboxes(dids: List<String>) = emptyList<String>()

                override suspend fun hasAny() = true
            },
        )

        mailboxSlots.put(did, id, blob, open = false, ttlMs = 86_400_000)
        mailboxSlots.take(id, claim, did)
        mailboxSlots.drop(did, id)

        verify(links, times(3)).request(eq(did), any(), any(), any(), any())
        verifyNoInteractions(client)
    }
}
