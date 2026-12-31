package com.nyx.nyxchat.data.whistle

import com.nyx.nyxchat.data.devices.NewMailboxWait
import com.nyx.nyxchat.data.local.database.entity.MailboxEntity
import com.nyx.nyxchat.data.sync.PairDials
import com.nyx.nyxchat.data.sync.PairPacing
import com.nyx.nyxchat.data.wake.WakeSlot
import com.nyx.nyxchat.data.wake.WakeState
import com.nyx.nyxchat.data.wake.WakeTagStore
import com.nyx.nyxchat.domain.storage.StorageClock
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever

class MailboxLinkDialerTest {

    private fun key(seed: Int) = java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(32) { seed.toByte() })

    @Test
    fun `a mailbox with a hit still pending owes a dial, so the sweep tries it again`() = runTest {
        val registry: MailboxRegistry = mock {
            onBlocking { owing(any(), any()) } doReturn emptySet()
            onBlocking { all() } doReturn listOf("a" to key(1), "b" to key(2)).map { (name, key) -> MailboxEntity(did = "did:mb:$name", conversation = name, wakeKey = key, state = "ACTIVE") }
        }
        val store: WakeTagStore = mock { on { read() } doReturn WakeState(pending = setOf(WakeSlot.id(key(2)))) }

        val owing = MailboxLinkDialer(mock(), registry, StorageClock { 1L }, store, mock()).mailboxes().map { it.owes }

        assertEquals(listOf(false, true), owing)
    }

    private fun row(name: String, wakeKey: String, lastAuthAt: Long = 0) = MailboxEntity(did = "did:mb:$name", wakeKey = wakeKey, state = "ACTIVE", lastAuthAt = lastAuthAt)

    @Test
    fun `a held link pair is not dialled by the app itself, and one that owes a report is`() = runTest {
        val registry: MailboxRegistry = mock {
            onBlocking { owing(any(), any()) } doReturn emptySet()
            onBlocking { all() } doReturn listOf(row("pair", key(1), lastAuthAt = 7), row("chat", key(2)))
        }
        val pacing: PairPacing = mock {
            onBlocking { pairs() } doReturn setOf("did:mb:pair")
            onBlocking { owesReport(7) } doReturn true
        }
        val dialer = MailboxLinkDialer(mock(), registry, StorageClock { 1L }, mock { on { read() } doReturn WakeState() }, mock(), pacing = dagger.Lazy { pacing })

        assertEquals(listOf("did:mb:pair" to true, "did:mb:chat" to false), dialer.mailboxes().map { it.did to it.owes })

        whenever(pacing.holdsDial()).thenReturn(true)
        assertEquals(listOf("did:mb:chat"), dialer.mailboxes().map { it.did })
    }

    @Test
    fun `a dial of the sweep marks its link-up, unless the link is up or the dial fails`() = runTest {
        val links: MailboxLinks = mock()
        val dials = PairDials()
        val dialer = MailboxLinkDialer(links, mock(), StorageClock { 1L }, mock(), mock(), dials = dials)

        whenever(links.dial("a")).thenReturn(true)
        dialer.dialForSweep("a")
        assertTrue(dials.take("a"))

        whenever(links.dial("b")).thenReturn(false)
        dialer.dialForSweep("b")
        assertFalse(dials.take("b"))

        whenever(links.isUp("c")).thenReturn(true)
        dialer.dialForSweep("c")
        dialer.dial("d")
        assertFalse(dials.take("c"))
        assertFalse(dials.take("d"))
    }

    @Test
    fun `a new mailbox whose wait is over owes a turn of the sweep`() = runTest {
        val registry: MailboxRegistry = mock {
            onBlocking { owing(any(), any()) } doReturn emptySet()
            onBlocking { all() } doReturn listOf(row("new", key(1)), row("chat", key(2)))
        }
        val waits: NewMailboxWait = mock { onBlocking { over() } doReturn setOf("did:mb:new") }
        val dialer = MailboxLinkDialer(mock(), registry, StorageClock { 1L }, mock { on { read() } doReturn WakeState() }, mock(), waits = dagger.Lazy { waits })

        assertEquals(listOf(true, false), dialer.mailboxes().map { it.owes })
    }
}
