package com.nyx.nyxchat.data.whistle

import com.nyx.nyxchat.data.navia.NaviaClosedException
import com.nyx.nyxchat.data.navia.NaviaManager
import com.nyx.nyxchat.data.wake.WakeLogScheduler
import com.nyx.nyxchat.data.wake.WakeTagStore
import com.nyx.nyxchat.domain.pay.PayFunding
import com.nyx.nyxchat.domain.tor.MaxAnonymityMode
import com.nyx.nyxchat.domain.websocket.MainSocketSettler
import com.nyx.nyxchat.domain.websocket.model.ControlResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.eq
import org.mockito.kotlin.inOrder
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

class ReceiveDidFactoryImplTest {

    private val mode: MaxAnonymityMode = mock()
    private val navia: NaviaManager = mock()
    private val registry: MailboxRegistry = mock()
    private val links: MailboxLinks = mock()
    private val wakeStore: WakeTagStore = mock()
    private val wakeScheduler: WakeLogScheduler = mock()
    private val pay: PayFunding = mock()
    private val settle: MainSocketSettler = mock()

    private val factory = ReceiveDidFactoryImpl(mode, navia, registry, links, wakeStore, wakeScheduler, pay, dagger.Lazy { settle }, Dispatchers.Unconfined).also {
        it.clock = { NOW }
    }

    @Test
    fun `a discarded mailbox is marked closing for a due time hours ahead, loses its wake key, and sends no close frame`() = runTest {
        whenever(registry.isMailbox(BOX)).thenReturn(true)
        whenever(registry.has(BOX)).thenReturn(true)
        whenever(registry.wakeKeyOf(BOX)).thenReturn("key")

        assertFalse(factory.discard(BOX))

        val due = argumentCaptor<Long>()
        verify(registry).markClosing(eq(BOX), due.capture())
        assertTrue(due.firstValue - NOW in HOUR..12 * HOUR)
        verify(wakeStore).unregister("key")
        verify(links, never()).dial(any(), any())
        verify(links, never()).request(any(), any(), any(), any(), any())
    }

    @Test
    fun `an acknowledged close deletes the keys of the mailbox before its row, and a failed removal still removes the row`() = runTest {
        whenever(registry.has(BOX)).thenReturn(true)
        whenever(registry.wakeKeyOf(BOX)).thenReturn("key")
        whenever(links.dial(eq(BOX), any())).thenReturn(true)
        whenever(links.request(eq(BOX), any(), any(), any(), any())).thenReturn(ControlReply(ControlResult.Acked, 1))

        assertTrue(factory.close(BOX))

        val order = inOrder(navia, registry)
        order.verify(navia).removeDidKeysIfOpen(BOX)
        order.verify(registry).remove(BOX)

        whenever(navia.removeDidKeysIfOpen(BOX)).thenThrow(NaviaClosedException())
        assertTrue(factory.close(BOX))
        verify(registry, times(2)).remove(BOX)
    }

    @Test
    fun `a DID that is no mailbox, or whose row is gone, has nothing to close`() = runTest {
        whenever(registry.isMailbox(BOX)).thenReturn(false)
        assertTrue(factory.discard(BOX))

        whenever(registry.isMailbox(BOX)).thenReturn(true)
        whenever(registry.has(BOX)).thenReturn(false)
        assertTrue(factory.discard(BOX))
        verify(registry, never()).markClosing(any(), any())
    }

    @Test
    fun `a mailbox made for a rebind is recorded with the DID it replaces`() = runTest {
        whenever(mode.isOn()).thenReturn(true)
        whenever(registry.mint(any(), any(), any(), any())).thenReturn(BOX)
        whenever(links.dial(BOX)).thenReturn(true)
        whenever(pay.fund(any(), any(), anyOrNull(), any())).thenReturn(com.nyx.nyxchat.domain.pay.FundResult(emptySet(), emptySet(), emptySet()))
        whenever(registry.wakeKeyOf(BOX)).thenReturn("key")
        whenever(links.request(eq(BOX), any(), any(), any(), any())).thenReturn(ControlReply(ControlResult.Acked, 1))

        // Whether the link then comes up does not matter here: the row is written with what it replaces first
        runCatching { factory.create("https://m.example", listOf("route"), "chat", replaces = "did:peer:2.old") }

        verify(registry).mint("https://m.example", listOf("route"), "chat", "did:peer:2.old")
    }

    private companion object {
        const val BOX = "did:peer:2.Ez6LSbox"
        const val NOW = 5_000_000L
        const val HOUR = 3_600_000L
    }
}
