package com.nyx.nyxchat.data.gcall

import com.nyx.nyxchat.data.websocket.control.MediatorControlClient
import com.nyx.nyxchat.data.whistle.ControlReply
import com.nyx.nyxchat.data.whistle.MailboxLinks
import com.nyx.nyxchat.domain.gcall.GroupCallFailure
import com.nyx.nyxchat.domain.gcall.GroupCallOpenResult
import com.nyx.nyxchat.domain.pay.FundResult
import com.nyx.nyxchat.domain.pay.MarkKind
import com.nyx.nyxchat.domain.pay.PayFunding
import com.nyx.nyxchat.domain.websocket.model.ControlResult
import com.nyx.nyxchat.domain.websocket.model.NackCode
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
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
    private val control: MediatorControlClient = mock()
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
    fun `a room on the root's DID is refused to a linked device before anything is funded`() = runTest {
        // Given the root's queue belongs to the main device's account, so the mediator answers `forbidden`
        whenever(mailbox.owns(did)).thenReturn(false)
        whenever(control.request(any(), any(), any(), any(), anyOrNull(), any())).thenReturn(ControlResult.Nacked(NackCode.FORBIDDEN, null))

        // When
        val result = gate.open(did, "room", "auth")

        // Then
        assertEquals(GroupCallOpenResult.Failed(GroupCallFailure.REFUSED), result)
        verifyNoInteractions(pay)
    }
}
