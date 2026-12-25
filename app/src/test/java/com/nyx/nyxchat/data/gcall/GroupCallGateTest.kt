package com.nyx.nyxchat.data.gcall

import com.nyx.nyxchat.data.websocket.control.MediatorControlClient
import com.nyx.nyxchat.data.websocket.control.MediatorConnection
import com.nyx.nyxchat.data.whistle.ControlReply
import com.nyx.nyxchat.data.whistle.MailboxLinks
import com.nyx.nyxchat.domain.gcall.GroupCallFailure
import com.nyx.nyxchat.domain.gcall.GroupCallOpenResult
import com.nyx.nyxchat.domain.pay.FundResult
import com.nyx.nyxchat.domain.pay.MarkKind
import com.nyx.nyxchat.domain.pay.PayFunding
import com.nyx.nyxchat.domain.websocket.model.ControlResult
import com.nyx.nyxchat.domain.websocket.model.MediatorFeature
import com.nyx.nyxchat.domain.websocket.model.NackCode
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The mediator side of opening a room: who pays for the mark, on which link. */
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class GroupCallGateTest {
    private val did = "did:peer:2.ours"
    private val listing: MediatorConnection = mock { on { lists(MediatorFeature.GCALL) } doReturn true }
    private val control: MediatorControlClient = mock { on { connection } doReturn MutableStateFlow(listing) }
    private val mailbox: MailboxLinks = mock()
    private val pay: PayFunding = mock()
    private val gate = GroupCallGate(control, { mailbox }, pay, mock())

    private val paymentRequired = ControlResult.Nacked(NackCode.PAYMENT_REQUIRED, null)

    @Test
    fun `should fund our own DID too when the room is opened on a mailbox link`() = runTest {
        // Given
        whenever(mailbox.owns(did)).thenReturn(true)
        whenever(mailbox.request(any(), any(), any(), any(), any())).thenReturn(ControlReply(paymentRequired, 1), ControlReply(ControlResult.Acked, 1))
        whenever(pay.fund(any(), any(), any(), any())).thenReturn(FundResult(setOf(did), emptySet(), emptySet()))

        // When
        val result = gate.open(did, "room", "auth")

        // Then
        assertEquals(GroupCallOpenResult.Opened, result)
        verify(pay).fund(eq(listOf(did)), eq(MarkKind.ROOM), eq(did), eq(false))
    }

    @Test
    fun `should fund only the room on the main socket`() = runTest {
        // Given
        whenever(mailbox.owns(did)).thenReturn(false)
        whenever(control.request(any(), any(), any(), any(), anyOrNull(), any())).thenReturn(paymentRequired, ControlResult.Acked)
        whenever(pay.fund(any(), any(), anyOrNull(), any())).thenReturn(FundResult(setOf(did), emptySet(), emptySet()))

        // When
        val result = gate.open(did, "room", "auth")

        // Then
        assertEquals(GroupCallOpenResult.Opened, result)
        verify(pay).fund(eq(listOf(did)), eq(MarkKind.ROOM), eq(null), eq(false))
    }

    @Test
    fun `a room on the root's DID is not available to a linked device, and nothing is funded`() = runTest {
        // Given the root's queue belongs to the main device's account, so the mediator answers `forbidden`
        whenever(mailbox.owns(did)).thenReturn(false)
        whenever(control.request(any(), any(), any(), any(), anyOrNull(), any())).thenReturn(ControlResult.Nacked(NackCode.FORBIDDEN, null))

        // When
        val result = gate.open(did, "room", "auth")

        // Then
        assertEquals(GroupCallOpenResult.Failed(GroupCallFailure.UNAVAILABLE), result)
        verifyNoInteractions(pay)
    }

    @Test
    fun `an open whose answer did not come is sent again under its id, and the mediator's limit has a reason of its own`() = runTest {
        whenever(mailbox.owns(did)).thenReturn(false)
        val limited = ControlResult.Nacked(NackCode.RATE_LIMITED, 60)
        listOf(
            listOf(limited) to GroupCallOpenResult.Failed(GroupCallFailure.RATE_LIMITED),
            listOf(ControlResult.TimedOut, ControlResult.Acked) to GroupCallOpenResult.Opened,
            listOf(ControlResult.ConnectionLost, ControlResult.Nacked(NackCode.REPLAYED, null)) to GroupCallOpenResult.Opened,
            listOf(ControlResult.TimedOut, ControlResult.TimedOut, ControlResult.TimedOut) to GroupCallOpenResult.Failed(GroupCallFailure.UNAVAILABLE),
        ).forEach { (answers, expected) ->
            val left = ArrayDeque(answers)
            val ids = mutableSetOf<String>()
            whenever(control.request(any(), any(), any(), any(), anyOrNull(), any())).doAnswer {
                ids += it.getArgument<String>(3)
                left.removeFirst()
            }

            assertEquals("$answers", expected, gate.open(did, "room", "auth"))
            assertEquals("$answers", emptyList<ControlResult>(), left.toList())
            assertEquals("$answers", 1, ids.size)
        }
    }

    @Test
    fun `an open waits for a session that lists group calls, and gives up after ten seconds`() = runTest {
        whenever(mailbox.owns(did)).thenReturn(false)
        whenever(control.request(any(), any(), any(), any(), anyOrNull(), any())).thenReturn(ControlResult.Acked)
        listOf(4_000L to GroupCallOpenResult.Opened, 11_000L to GroupCallOpenResult.Failed(GroupCallFailure.UNAVAILABLE)).forEach { (after, expected) ->
            val connection = MutableStateFlow<MediatorConnection?>(null)
            whenever(control.connection).thenReturn(connection)
            val result = async { gate.open(did, "room", "auth") }

            advanceTimeBy(after)
            connection.value = listing

            assertEquals("the session came after $after ms", expected, result.await())
        }
    }
}
