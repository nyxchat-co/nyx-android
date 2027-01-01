package com.nyx.nyxchat.data.call

import com.nyx.nyxchat.data.devices.CallerListRelease
import com.nyx.nyxchat.data.navia.NaviaClosedException
import com.nyx.nyxchat.data.navia.NaviaManager
import com.nyx.nyxchat.data.websocket.InboundOrigin
import com.nyx.nyxchat.domain.call.CallConstants
import com.nyx.nyxchat.domain.call.CallEvent
import com.nyx.nyxchat.domain.call.model.CallDirection
import com.nyx.nyxchat.domain.call.model.CallId
import com.nyx.nyxchat.domain.call.model.CallMedia
import com.nyx.nyxchat.domain.call.model.CallPeer
import com.nyx.nyxchat.domain.call.model.CallPhase
import com.nyx.nyxchat.domain.call.model.CallPresentation
import com.nyx.nyxchat.domain.call.model.CallState
import com.nyx.nyxchat.domain.call.model.CallView
import com.nyx.nyxchat.domain.gcall.GroupCallAnnouncer
import com.nyx.nyxchat.domain.gcall.GroupRingFrame
import com.nyx.nyxchat.domain.model.DidCommTypes
import com.nyx.nyxchat.unpackedOf
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.clearInvocations
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import javax.inject.Provider

/** The call lane's decode path (`docs/protocols/calls.md`, "On the device"): what is ACKed, what is left for redelivery, and what never reaches the runtime. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class CallFrameHandlerTest {

    private val navia: NaviaManager = mock()
    private val peers: CallPeerResolver = mock()
    private val runtime: CallRuntime = mock()
    private val announcer: GroupCallAnnouncer = mock()
    private val callerLists: CallerListRelease = mock()
    private val handler = CallFrameHandler(navia, CallSignalCodec(), peers, Provider { runtime }, Provider { announcer }, Provider { callerLists })
    private val acked = mutableListOf<String>()
    private companion object {
        const val BOX = "did:peer:2.EzBox"
        const val OTHER = "did:peer:2.EzOther"
    }

    private val frame = """{"delivery_id":"d1","lane":"call","age_ms":1840,"json":{"protected":"x"}}"""

    private val ringing = frame.replace("\"json\"", "\"ring_id\":\"00000000000000ff\",\"json\"")

    @Test
    fun `should leave a frame unacked while navia is closed`() = runTest {
        whenever(navia.unpackIfOpen(any())).thenThrow(NaviaClosedException())

        handler.onCallFrame(frame, null) { acked += it }

        assertEquals(emptyList<String>(), acked)
    }

    @Test
    fun `should ack a frame that is no call message and pass it no further`() = runTest {
        whenever(navia.unpackIfOpen(any())).thenReturn(unpackedOf("m1", "https://didcomm.org/basicmessage/2.0/message"))

        handler.onCallFrame(frame, null) { acked += it }

        assertEquals(listOf("d1"), acked)
        verify(peers, never()).inbound(any(), any())
        verifyNoInteractions(runtime, announcer)
    }

    @Test
    fun `should ack a group ring and hand it to the group call's announcer with its queue age, and never to the one-to-one call`() = runTest {
        val callId = "6f1c2a7e-3b9d-4c51-9a0e-1d2f3b4c5d6e"
        val link = LinkOrigin(BOX, isMailbox = true)
        for ((case, body, origin, handed) in listOf(
            Ring("whole", """{"group_id":"g1","call_id":"$callId"}""", null, handed = true),
            Ring("no call id", """{"group_id":"g1"}""", null, handed = false),
            Ring("no group id", """{"call_id":"$callId"}""", null, handed = false),
            Ring("on a mailbox link", """{"group_id":"g1","call_id":"$callId"}""", link, handed = false),
        )) {
            acked.clear()
            clearInvocations(announcer)
            whenever(navia.unpackIfOpen(any())).thenReturn(unpackedOf("m1", DidCommTypes.GCALL_RING, body = body))

            handler.onCallFrame(frame.replace("\"json\"", "\"ring_id\":\"00000000000000ff\",\"json\""), origin) { acked += it }

            assertEquals(case, listOf("d1"), acked)
            val rings = argumentCaptor<GroupRingFrame>()
            verify(announcer, times(if (handed) 1 else 0)).rang(rings.capture())
            if (handed) assertEquals(case, listOf("g1", callId, 1840L, 255L), rings.firstValue.let { listOf(it.groupId, it.callId, it.ageMs, it.ringId) })
        }
        verifyNoInteractions(runtime)
    }

    private data class Ring(val case: String, val body: String, val origin: InboundOrigin?, val handed: Boolean)

    private class LinkOrigin(override val whistleDid: String, override val isMailbox: Boolean) : InboundOrigin {
        override fun isRetired() = false
        override fun ack(target: String) = Unit
    }

    @Test
    fun `should ack and hand over nothing for a signal that is on the wrong socket or addressed to another account`() = runTest {
        data class Case(val name: String, val origin: InboundOrigin?, val to: List<String>, val mailboxOnMain: Boolean)
        val cases = listOf(
            Case("whistle link", LinkOrigin(BOX, isMailbox = false), listOf(BOX), false),
            Case("mailbox link, other recipient", LinkOrigin(BOX, isMailbox = true), listOf(OTHER), false),
            Case("mailbox link, two recipients", LinkOrigin(BOX, isMailbox = true), listOf(BOX, OTHER), false),
            Case("main socket, mailbox recipient", null, listOf(BOX), true),
        )
        for (case in cases) {
            acked.clear()
            whenever(navia.unpackIfOpen(any())).thenReturn(unpackedOf("m1", CallSignalCodec.TYPE_END, to = case.to))
            whenever(navia.isMailboxDidIfOpen(any())).thenReturn(case.mailboxOnMain)

            handler.onCallFrame(frame, case.origin) { acked += it }

            assertEquals(case.name, listOf("d1"), acked)
        }
        verify(peers, never()).inbound(any(), any())
    }

    @Test
    fun `should ack a frame navia cannot unpack`() = runTest {
        whenever(navia.unpackIfOpen(any())).thenThrow(IllegalArgumentException("bad"))

        handler.onCallFrame(frame, null) { acked += it }

        assertEquals(listOf("d1"), acked)
    }

    private suspend fun handOver(frame: String, body: String) {
        whenever(navia.unpackIfOpen(any())).thenReturn(unpackedOf("m1", CallSignalCodec.TYPE_END, body = body))
        whenever(navia.isMailboxDidIfOpen(any())).thenReturn(false)
        whenever(peers.inbound(any(), any())).thenReturn(CallPeer("c1", "did:peer:2.EzOwnDid", "did:peer:2.EzPeerDid"))
        handler.onCallFrame(frame, null) { acked += it }
    }

    @Test
    fun `should hand a frame its age and treat a missing or unreadable age_ms as too old to ring`() = runTest {
        val body = """{"call_id":"6f1c2a7e-3b9d-4c51-9a0e-1d2f3b4c5d6e","seq":1}"""
        val cases = mapOf(
            frame to 1840L,
            """{"delivery_id":"d1","lane":"call","json":{"protected":"x"}}""" to CallConstants.CALLER_RING_TIMEOUT_MS,
            """{"delivery_id":"d1","lane":"call","age_ms":"soon","json":{"protected":"x"}}""" to CallConstants.CALLER_RING_TIMEOUT_MS,
        )
        for ((raw, expected) in cases) {
            handOver(raw, body)
            verify(runtime).onSignal(any(), any(), eq(expected), anyOrNull())
            clearInvocations(runtime)
        }
    }

    @Test
    fun `should take a ring_id only as 16 lowercase hex, not zero, from a frame of the main socket`() = runTest {
        fun framed(member: String) = """{"delivery_id":"d1","lane":"call","age_ms":1840,$member"json":{"protected":"x"}}"""
        val body = """{"call_id":"6f1c2a7e-3b9d-4c51-9a0e-1d2f3b4c5d6e","seq":1}"""
        val cases = mapOf(
            framed(""""ring_id":"00000000000000ff",""") to 255L,
            framed(""""ring_id":"ffffffffffffffff",""") to -1L,
            framed("") to null,
            framed(""""ring_id":"0000000000000000",""") to null,
            framed(""""ring_id":"00000000000000FF",""") to null,
            framed(""""ring_id":"ff",""") to null,
            framed(""""ring_id":"+0000000000000ff",""") to null,
            framed(""""ring_id":1234567812345678,""") to null,
        )
        for ((raw, expected) in cases) {
            handOver(raw, body)
            val ids = argumentCaptor<Long>()
            verify(runtime).onSignal(any(), any(), any(), ids.capture())
            assertEquals(raw, expected, ids.allValues.single())
            clearInvocations(runtime)
        }

        whenever(navia.unpackIfOpen(any())).thenReturn(unpackedOf("m1", CallSignalCodec.TYPE_END, body = body, to = listOf(BOX)))
        handler.onCallFrame(framed(""""ring_id":"00000000000000ff","""), LinkOrigin(BOX, isMailbox = true)) { acked += it }
        verify(runtime).onSignal(any(), any(), any(), eq(null))
    }

    @Test
    fun `should drop an unreadable signal after its ACK`() = runTest {
        handOver(frame, """{"call_id":"6f1c2a7e-3b9d-4c51-9a0e-1d2f3b4c5d6e","seq":1,"pad":""" + "[".repeat(100_000))

        assertEquals(listOf("d1"), acked)
        verify(runtime, never()).onSignal(any(), any(), any(), anyOrNull())
    }

    @Test
    fun `should count the body in UTF-8 bytes against the 48 KiB cap`() = runTest {
        // 30 000 two-byte characters: under the cap in UTF-16 units, over it in bytes
        val wide = """{"call_id":"6f1c2a7e-3b9d-4c51-9a0e-1d2f3b4c5d6e","seq":1,"pad":"${"é".repeat(30_000)}"}"""
        assertTrue(wide.length < CallConstants.MAX_INNER_MESSAGE_BYTES)
        assertTrue(wide.toByteArray(Charsets.UTF_8).size >= CallConstants.MAX_INNER_MESSAGE_BYTES)

        handOver(frame, wide)

        verify(runtime, never()).onSignal(any(), any(), any(), anyOrNull())
    }

    @Test
    fun `should end the ring of a frame dropped before the call, quietly for a blocked contact only`() = runTest {
        data class Case(val name: String, val body: String, val told: Boolean?, val chat: Boolean = true, val blocked: Boolean = false, val from: List<String> = listOf("did:peer:2.EzPhone"), val link: Boolean = false, val named: Boolean = true, val refused: Boolean = false)
        whenever(runtime.state).thenReturn(MutableStateFlow(CallState()))
        whenever(navia.isMailboxDidIfOpen(any())).thenReturn(false)
        for (case in listOf(
            Case("no chat for the pair", callBody, told = true, chat = false),
            Case("a blocked contact", callBody, told = false, chat = false, blocked = true),
            Case("a DID no call is taken from, which the main device takes", callBody, told = false, chat = false, refused = true),
            Case("another device has the call", callBody, told = true, from = listOf("did:peer:2.EzPhone", "did:peer:2.EzTablet")),
            Case("unreadable signal", "[]", told = true),
            Case("handed to the call", callBody, told = null),
            Case("no ring id", "[]", told = null, named = false),
            Case("on a mailbox link", "[]", told = null, link = true),
        )) {
            clearInvocations(runtime)
            val handler = CallFrameHandler(navia, CallSignalCodec(), peers, Provider { runtime }, Provider { announcer }, Provider { callerLists })
            whenever(peers.inbound(any(), any())).thenReturn(CallPeer("c1", "did:peer:2.EzOwnDid", "did:peer:2.EzPeerDid").takeIf { case.chat })
            whenever(peers.blocked(any(), any())).thenReturn(case.blocked)
            whenever(peers.refuses(any())).thenReturn(case.refused)
            val raw = if (case.named) ringing else frame

            for (from in case.from) {
                whenever(navia.unpackIfOpen(any())).thenReturn(unpackedOf("m1", CallSignalCodec.TYPE_ANSWER, body = case.body, from = from, to = listOf(BOX)))
                handler.onCallFrame(raw, LinkOrigin(BOX, isMailbox = true).takeIf { case.link }) { acked += it }
            }

            val events = argumentCaptor<CallEvent>()
            verify(runtime, times(if (case.told == null) 0 else 1)).handle(events.capture())
            assertEquals(case.name, listOfNotNull(case.told?.let { CallEvent.RingRead(255, missed = it) }), events.allValues)
        }
    }

    @Test
    fun `should end the ring of a frame that cannot be unpacked`() = runTest {
        whenever(navia.unpackIfOpen(any())).thenThrow(IllegalArgumentException("bad"))

        handler.onCallFrame(ringing, null) { acked += it }

        assertEquals(listOf("d1"), acked)
        verify(runtime).handle(CallEvent.RingRead(255, missed = true))
    }

    private val callBody = """{"call_id":"6f1c2a7e-3b9d-4c51-9a0e-1d2f3b4c5d6e","seq":1,"rev":1,"sdp":"v=0","media":["audio"]}"""

    private suspend fun answerFrom(device: String, type: String = CallSignalCodec.TYPE_ANSWER, body: String = callBody) {
        whenever(navia.unpackIfOpen(any())).thenReturn(unpackedOf("m1", type, body = body, from = device))
        whenever(navia.isMailboxDidIfOpen(any())).thenReturn(false)
        whenever(peers.inbound(any(), any())).thenReturn(CallPeer("c1", "did:peer:2.EzOwnDid", "did:peer:2.EzPeerDid"))
        handler.onCallFrame(frame, null) { acked += it }
    }

    @Test
    fun `should release the caller's list only for a call that rings`() = runTest {
        val callId = checkNotNull(CallId.parse("6f1c2a7e-3b9d-4c51-9a0e-1d2f3b4c5d6e"))
        val call = CallView(callId, CallDirection.INCOMING, CallPresentation.NAMED, "c1", CallMedia.AUDIO, null, null, null, false)
        // Case, whether the runtime took the signal, what it shows then, how often the caller is released
        val cases = listOf(
            Offered("rings", true, CallState(CallPhase.RINGING, call), 1),
            Offered("waits beside a call", true, CallState(CallPhase.ACTIVE, waiting = call), 1),
            Offered("filed with no ring", true, CallState(), 0),
            Offered("the call that is on already", true, CallState(CallPhase.ACTIVE, call), 0),
            Offered("not taken", false, CallState(CallPhase.RINGING, call), 0),
        )
        for ((case, taken, state, released) in cases) {
            whenever(runtime.onSignal(any(), any(), any(), anyOrNull())).thenReturn(taken)
            whenever(runtime.state).thenReturn(MutableStateFlow(state))
            clearInvocations(callerLists)

            handOver(frame, """{"call_id":"${callId.value}","seq":1}""")

            verify(callerLists, times(released).description(case)).heard(eq("c1"), eq("did:peer:2.EzPeerDid"), any(), eq(1840L))
        }
    }

    private data class Offered(val case: String, val taken: Boolean, val state: CallState, val released: Int)

    @Test
    fun `should take no signal from a second device of the peer once the first has settled the call`() = runTest {
        whenever(runtime.onSignal(any(), any(), any(), anyOrNull())).thenReturn(true)

        answerFrom("did:peer:2.EzPhone")
        answerFrom("did:peer:2.EzTablet")

        verify(runtime, times(1)).onSignal(any(), any(), any(), anyOrNull())
    }

    @Test
    fun `should tell the other devices of the callee when one answers a call we placed, and when we placed none say nothing`() = runTest {
        whenever(runtime.onSignal(any(), any(), any(), anyOrNull())).thenReturn(true)
        val callId = requireNotNull(CallId.parse("6f1c2a7e-3b9d-4c51-9a0e-1d2f3b4c5d6e"))

        answerFrom("did:peer:2.EzPhone")
        verify(runtime, never()).releaseOtherDevices(any(), any())
        clearInvocations(runtime)

        val routes = CallRoutes().also { it.placed(callId) }
        val placing = CallFrameHandler(navia, CallSignalCodec(), peers, Provider { runtime }, Provider { announcer }, Provider { callerLists }, routes)
        placing.onCallFrame(frame, null) { acked += it }

        verify(runtime).releaseOtherDevices(any(), eq(callId))
    }

    @Test
    fun `should not release the other devices for an answer the call did not take`() = runTest {
        whenever(runtime.onSignal(any(), any(), any(), anyOrNull())).thenReturn(false)
        val callId = requireNotNull(CallId.parse("6f1c2a7e-3b9d-4c51-9a0e-1d2f3b4c5d6e"))
        val placing = CallFrameHandler(navia, CallSignalCodec(), peers, Provider { runtime }, Provider { announcer }, Provider { callerLists }, CallRoutes().also { it.placed(callId) })
        answerFrom("did:peer:2.EzPhone")

        placing.onCallFrame(frame, null) { acked += it }

        verify(runtime, never()).releaseOtherDevices(any(), any())
    }
}
