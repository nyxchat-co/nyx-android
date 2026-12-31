package com.nyx.nyxchat.domain.devices

import com.nyx.nyxchat.domain.control.WireResult
import com.nyx.nyxchat.domain.sync.SyncWire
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
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class OwedUnlinksTest {

    private class Book(val rows: MutableMap<String, OwnDevice> = mutableMapOf(), val debts: MutableMap<String, OwnDevice> = mutableMapOf(), inner: DeviceBook = mock()) : DeviceBook by inner {
        override suspend fun isMain() = true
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
    private val queue: SyncQueue = mock()

    private suspend fun unlink(reached: Boolean): UnlinkDeviceUseCase.Outcome {
        whenever(queue.nothingOwedTo(device.id)).thenReturn(reached)
        return UnlinkDeviceUseCase(book, DeviceWithdrawal { emptyList() }, queue, transport)(device.id)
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
            DeviceWithdrawal {
                withdrawn += it
                emptyList()
            },
            queue,
            transport,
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
        owed.run()
        owed.run()
        assertEquals(1, book.debts.size)
        verify(transport, never()).retire(any(), any())

        owed.run()

        assertTrue(book.debts.isEmpty())
        verify(transport).retire(device.linkOurDid, device.linkPeerDid)
        verify(transport, org.mockito.kotlin.times(3)).send(eq(SyncWire.TYPE), any(), eq(device.linkOurDid), eq(device.linkPeerDid))
    }
}
