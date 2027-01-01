package com.nyx.nyxchat.domain.devices

import com.nyx.nyxchat.domain.control.WireResult
import com.nyx.nyxchat.domain.sync.SyncWire
import com.nyx.nyxchat.domain.whistle.MailboxHold
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class OwedUnlinksTest {

    private class Book(val rows: MutableMap<String, OwnDevice> = mutableMapOf(), val debts: MutableMap<String, OwnDevice> = mutableMapOf(), inner: DeviceBook = mock()) : DeviceBook by inner {
        override suspend fun isMain() = true
        override suspend fun ownDevices() = rows.values.toList()
        override suspend fun ownDeviceById(id: String) = rows[id]
        override suspend fun deleteOwnDevice(id: String) {
            rows.remove(id)
        }
        override suspend fun owedUnlinks() = debts.values.toList()
        override suspend fun oweUnlink(device: OwnDevice) {
            debts[device.id] = device
        }
        override suspend fun settleUnlink(device: OwnDevice) {
            debts.remove(device.id)
        }
    }

    private val device = OwnDevice("d1", "Desk", "desktop", main = false, linkOurDid = "did:peer:ours", linkPeerDid = "did:peer:desk")
    private val book = Book().also { it.rows[device.id] = device }
    private val transport: LinkTransport = mock { onBlocking { send(any(), any(), any(), any()) } doReturn WireResult.ACKED }
    private val mainLevel: MainDeviceLevel = mock()
    private val closes: OwedCloses = mock()
    private val scope = CoroutineScope(Dispatchers.Unconfined)

    private fun unlinking() = UnlinkDeviceUseCase(book, DeviceWithdrawal { _, _ -> emptyList() }, OwedUnlinks(book, transport), transport, mainLevel, closes, scope) { mock() }

    @Test
    fun `a raise still owed to a linked device goes with the last one, unlinked or gone of its own`() = runTest {
        val other = OwnDevice("d2", "Laptop", "desktop", main = false, linkOurDid = "did:peer:ours2", linkPeerDid = "did:peer:lap")
        // Scanned and never answered: it has asked for nothing
        val pending = OwnDevice("d3", "", "", main = false, linkOurDid = "did:peer:ours3", linkPeerDid = "did:peer:new")
        for (row in listOf(other, pending)) book.rows[row.id] = row

        unlinking().left(other.id)
        verifyNoInteractions(mainLevel)

        unlink(reached = true)
        verify(mainLevel).untaken = null
    }

    private suspend fun unlink(reached: Boolean): UnlinkDeviceUseCase.Outcome {
        whenever(transport.send(any(), any(), any(), any())).thenReturn(if (reached) WireResult.ACKED else WireResult.HELD)
        return unlinking()(device.id)
    }

    @Test
    fun `a removed device that was not reached keeps its unlink owed and its pair open`() = runTest {
        assertEquals(UnlinkDeviceUseCase.Outcome.RemovedUnreached, unlink(reached = false))

        assertEquals(listOf(device), book.debts.values.toList())
        assertTrue(book.rows.isEmpty())
        verify(transport, never()).retire(any(), any())
    }

    @Test
    fun `a linked device that says it left is taken off the lists and its pair is retired, with nothing sent to it`() = runTest {
        val withdrawn = mutableListOf<String>()

        UnlinkDeviceUseCase(
            book,
            DeviceWithdrawal { id, _ ->
                withdrawn += id
                emptyList()
            },
            OwedUnlinks(book, transport),
            transport,
            mainLevel,
            closes,
            scope,
            { mock() },
        ).left(device.id)

        assertEquals(listOf(device.id), withdrawn)
        assertTrue(book.rows.isEmpty())
        assertTrue(book.debts.isEmpty())
        verify(transport).retire(device.linkOurDid, device.linkPeerDid)
        verify(transport, never()).send(any(), any(), any(), any())
    }

    @Test
    fun `a removed device that was reached owes nothing and its pair is retired`() = runTest {
        assertEquals(UnlinkDeviceUseCase.Outcome.Removed, unlink(reached = true))

        assertTrue(book.debts.isEmpty())
        verify(transport).retire(device.linkOurDid, device.linkPeerDid)
    }

    @Test
    fun `the unlink is sent again at each connect until the mediator takes it, then the debt is dropped and the pair retired`() = runTest {
        unlink(reached = false)
        val owed = OwedUnlinks(book, transport)

        whenever(transport.send(any(), any(), any(), any())).thenReturn(WireResult.NO_SESSION, WireResult.UNCONFIRMED, WireResult.ACKED)
        owed.run(null)
        owed.run(null)
        assertEquals(1, book.debts.size)
        verify(transport, never()).retire(any(), any())

        owed.run(null)

        assertTrue(book.debts.isEmpty())
        verify(transport).retire(device.linkOurDid, device.linkPeerDid)
        // One more: the send of the removal itself
        verify(transport, org.mockito.kotlin.times(4)).send(eq(SyncWire.TYPE), any(), eq(device.linkOurDid), eq(device.linkPeerDid))
    }

    @Test
    fun `a pair that is a mailbox is told on its own link only, and never by the main connection or another pair's link`() = runTest {
        val first = OwnDevice("d1", "Desk", "desktop", main = false, linkOurDid = "did:mb:one", linkPeerDid = "did:peer:desk")
        val second = OwnDevice("d2", "Laptop", "desktop", main = false, linkOurDid = "did:mb:two", linkPeerDid = "did:peer:lap")
        val normal = OwnDevice("d3", "Old", "desktop", main = false, linkOurDid = "did:peer:ours-old", linkPeerDid = "did:peer:old")
        for (owedDevice in listOf(first, second, normal)) book.oweUnlink(owedDevice)
        val owed = OwedUnlinks(book, transport, MailboxHold { it.startsWith("did:mb:") })

        owed.run("did:mb:one")

        verify(transport).send(eq(SyncWire.TYPE), any(), eq("did:mb:one"), eq("did:peer:desk"))
        verify(transport, org.mockito.kotlin.times(1)).send(any(), any(), any(), any())

        owed.run(null)

        verify(transport).send(eq(SyncWire.TYPE), any(), eq("did:peer:ours-old"), eq("did:peer:old"))
        verify(transport, org.mockito.kotlin.times(2)).send(any(), any(), any(), any())
        assertEquals(listOf(second), book.debts.values.toList())
    }
}
