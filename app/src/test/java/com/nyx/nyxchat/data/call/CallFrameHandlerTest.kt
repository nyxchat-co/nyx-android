package com.nyx.nyxchat.data.call

import com.nyx.nyxchat.data.navia.NaviaClosedException
import com.nyx.nyxchat.data.navia.NaviaManager
import com.nyx.nyxchat.data.websocket.InboundOrigin
import com.nyx.nyxchat.domain.call.CallConstants
import com.nyx.nyxchat.domain.call.model.CallId
import com.nyx.nyxchat.domain.call.model.CallPeer
import com.nyx.nyxchat.domain.model.DidCommTypes
import com.nyx.nyxchat.unpackedOf
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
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
    private val handler = CallFrameHandler(navia, CallSignalCodec(), peers, Provider { runtime })
    private val acked = mutableListOf<String>()
    private companion object {
        const val BOX = "did:peer:2.EzBox"
        const val OTHER = "did:peer:2.EzOther"
    }

    private val frame = """{"delivery_id":"d1","lane":"call","age_ms":1840,"json":{"protected":"x"}}"""

    @Test
    fun `should leave a frame unacked while navia is closed`() = runTest {
        whenever(navia.unpackIfOpen(any())).thenThrow(NaviaClosedException())

        handler.onCallFrame(frame, null) { acked += it }

        assertEquals(emptyList<String>(), acked)
    }

    @Test
    fun `should ack a frame that is no call message, a group ring included, and pass it no further`() = runTest {
        // Android rings a group call from its start; a gcall-ring on the call lane must not raise a second, one-to-one ring
        for (type in listOf("https://didcomm.org/basicmessage/2.0/message", DidCommTypes.GCALL_RING)) {
            acked.clear()
            whenever(navia.unpackIfOpen(any())).thenReturn(unpackedOf("m1", type))

            handler.onCallFrame(frame, null) { acked += it }

            assertEquals(type, listOf("d1"), acked)
        }
        verify(peers, never()).inbound(any(), any())
        verifyNoInteractions(runtime)
    }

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
            """{"delivery_id":"d1","lane":"call","json":{"protected":"x"}}""" to CallConstants.ANSWERABLE_OFFER_AGE_MS,
            """{"delivery_id":"d1","lane":"call","age_ms":"soon","json":{"protected":"x"}}""" to CallConstants.ANSWERABLE_OFFER_AGE_MS,
        )
        for ((raw, expected) in cases) {
            handOver(raw, body)
            verify(runtime).onSignal(any(), any(), eq(expected))
            clearInvocations(runtime)
        }
    }

    @Test
    fun `should drop an unreadable signal after its ACK`() = runTest {
        handOver(frame, """{"call_id":"6f1c2a7e-3b9d-4c51-9a0e-1d2f3b4c5d6e","seq":1,"pad":""" + "[".repeat(100_000))

        assertEquals(listOf("d1"), acked)
        verify(runtime, never()).onSignal(any(), any(), any())
    }

    @Test
    fun `should count the body in UTF-8 bytes against the 48 KiB cap`() = runTest {
        // 30 000 two-byte characters: under the cap in UTF-16 units, over it in bytes
        val wide = """{"call_id":"6f1c2a7e-3b9d-4c51-9a0e-1d2f3b4c5d6e","seq":1,"pad":"${"é".repeat(30_000)}"}"""
        assertTrue(wide.length < CallConstants.MAX_INNER_MESSAGE_BYTES)
        assertTrue(wide.toByteArray(Charsets.UTF_8).size >= CallConstants.MAX_INNER_MESSAGE_BYTES)

        handOver(frame, wide)

        verify(runtime, never()).onSignal(any(), any(), any())
    }

    private val callBody = """{"call_id":"6f1c2a7e-3b9d-4c51-9a0e-1d2f3b4c5d6e","seq":1,"rev":1,"sdp":"v=0","media":["audio"]}"""

    private suspend fun answerFrom(device: String, type: String = CallSignalCodec.TYPE_ANSWER, body: String = callBody) {
        whenever(navia.unpackIfOpen(any())).thenReturn(unpackedOf("m1", type, body = body, from = device))
        whenever(navia.isMailboxDidIfOpen(any())).thenReturn(false)
        whenever(peers.inbound(any(), any())).thenReturn(CallPeer("c1", "did:peer:2.EzOwnDid", "did:peer:2.EzPeerDid"))
        handler.onCallFrame(frame, null) { acked += it }
    }

    @Test
    fun `should take no signal from a second device of the peer once the first has settled the call`() = runTest {
        whenever(runtime.onSignal(any(), any(), any())).thenReturn(true)

        answerFrom("did:peer:2.EzPhone")
        answerFrom("did:peer:2.EzTablet")

        verify(runtime, times(1)).onSignal(any(), any(), any())
    }

    @Test
    fun `should tell the other devices of the callee when one answers a call we placed, and when we placed none say nothing`() = runTest {
        whenever(runtime.onSignal(any(), any(), any())).thenReturn(true)
        val callId = requireNotNull(CallId.parse("6f1c2a7e-3b9d-4c51-9a0e-1d2f3b4c5d6e"))

        answerFrom("did:peer:2.EzPhone")
        verify(runtime, never()).releaseOtherDevices(any(), any())
        clearInvocations(runtime)

        val routes = CallRoutes().also { it.placed(callId) }
        val placing = CallFrameHandler(navia, CallSignalCodec(), peers, Provider { runtime }, routes)
        placing.onCallFrame(frame, null) { acked += it }

        verify(runtime).releaseOtherDevices(any(), eq(callId))
    }

    @Test
    fun `should not release the other devices for an answer the call did not take`() = runTest {
        whenever(runtime.onSignal(any(), any(), any())).thenReturn(false)
        val callId = requireNotNull(CallId.parse("6f1c2a7e-3b9d-4c51-9a0e-1d2f3b4c5d6e"))
        val placing = CallFrameHandler(navia, CallSignalCodec(), peers, Provider { runtime }, CallRoutes().also { it.placed(callId) })
        answerFrom("did:peer:2.EzPhone")

        placing.onCallFrame(frame, null) { acked += it }

        verify(runtime, never()).releaseOtherDevices(any(), any())
    }
}
