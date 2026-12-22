package com.nyx.nyxchat.data.control

import com.nyx.nyxchat.data.navia.NaviaManager
import com.nyx.nyxchat.data.whistle.WhistleWire
import com.nyx.nyxchat.domain.control.WireResult
import com.nyx.nyxchat.domain.pay.FundResult
import com.nyx.nyxchat.domain.pay.MarkKind
import com.nyx.nyxchat.domain.pay.PayFunding
import com.nyx.nyxchat.domain.repository.WebSocketRepository
import com.nyx.nyxchat.domain.websocket.model.MediatorNackedException
import com.nyx.nyxchat.domain.websocket.model.NackCode
import com.nyx.nyxchat.routed
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

/** A control frame the mediator wants paid for is funded and sent once more; with no token it waits, and is never dropped. */
class NaviaControlWirePaymentTest {
    private val navia: NaviaManager = mock()
    private val socket: WebSocketRepository = mock()
    private val whistles: WhistleWire = mock()

    private class Funding(private val funds: Boolean) : PayFunding {
        val asked = mutableListOf<Triple<List<String>, MarkKind, String?>>()

        override suspend fun fund(dids: Collection<String>, kind: MarkKind, ownDid: String?, group: Boolean): FundResult {
            asked += Triple(dids.toList(), kind, ownDid)
            return if (funds) FundResult(dids.toSet(), emptySet(), emptySet()) else FundResult.allWithoutToken(dids)
        }

        override suspend fun renewVia(mailbox: String) = Unit

        override suspend fun moveMarks(peer: String, oldOwn: String, via: String?) = Unit
    }

    private class Case(val name: String, val funds: Boolean, val stillRefused: Boolean, val expected: WireResult, val sends: Int)

    @Test
    fun `a nack for payment funds the recipient and resends once, and without a token the row is held`() = runTest {
        whenever(whistles.carries(any())).thenReturn(false)
        whenever(navia.packRoutedIfOpen(any(), any(), any())).thenReturn(routed("packed"))

        listOf(
            Case("funded, then accepted", funds = true, stillRefused = false, expected = WireResult.ACKED, sends = 2),
            Case("funded, but refused again", funds = true, stillRefused = true, expected = WireResult.HELD, sends = 2),
            Case("no token", funds = false, stillRefused = false, expected = WireResult.HELD, sends = 1),
        ).forEach { case ->
            val socket: WebSocketRepository = mock()
            val nack = MediatorNackedException(NackCode.PAYMENT_REQUIRED, null)
            if (case.stillRefused) {
                whenever(socket.sendRouted(any())).thenThrow(nack)
            } else {
                var calls = 0
                whenever(socket.sendRouted(any())).thenAnswer { if (calls++ == 0) throw nack }
            }
            val funding = Funding(case.funds)

            val result = NaviaControlWire(navia, socket, whistles, funding).send("{}", "did:me", "did:peer")

            assertEquals(case.name, case.expected, result)
            verify(socket, times(case.sends)).sendRouted(any())
            assertEquals(case.name, listOf(Triple(listOf("did:peer"), MarkKind.IN, "did:me")), funding.asked)
        }
    }

    @Test
    fun `a rate limit holds the frame and asks for no token`() = runTest {
        whenever(whistles.carries(any())).thenReturn(false)
        whenever(navia.packRoutedIfOpen(any(), any(), any())).thenReturn(routed("packed"))
        whenever(socket.sendRouted(any())).thenThrow(MediatorNackedException(NackCode.RATE_LIMITED, null))
        val funding = Funding(funds = true)

        assertEquals(WireResult.HELD, NaviaControlWire(navia, socket, whistles, funding).send("{}", "did:me", "did:peer"))
        assertEquals(emptyList<Any>(), funding.asked)
    }
}
