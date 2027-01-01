package com.nyx.nyxchat.data.devices

import com.nyx.nyxchat.data.local.database.dao.DeviceDao
import com.nyx.nyxchat.data.local.database.entity.DeviceEntity
import com.nyx.nyxchat.data.local.database.entity.OwnDeviceEntity
import com.nyx.nyxchat.data.local.database.entity.SyncOutboxEntity
import com.nyx.nyxchat.domain.devices.DeviceKeys
import com.nyx.nyxchat.domain.devices.FakeCloser
import com.nyx.nyxchat.domain.devices.LinkItems
import com.nyx.nyxchat.domain.devices.SyncQueue
import com.nyx.nyxchat.domain.repository.MediatorDidRepository
import com.nyx.nyxchat.domain.sync.SyncItem
import com.nyx.nyxchat.domain.sync.SyncRules
import com.nyx.nyxchat.domain.sync.SyncWire
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class LinkedClosingsTest {

    private val queued = mutableListOf<SyncItem.Other>()
    private val outbox: SyncQueue = mock {
        onBlocking { queueQuiet(any()) } doAnswer { call -> queued += call.getArgument<SyncItem>(0) as SyncItem.Other }
    }
    private val dao: DeviceDao = mock {
        onBlocking { syncItemsOf(any()) } doReturn emptyList()
        onBlocking { thisDevices() } doReturn (0..LinkItems.MAX_CLOSINGS).map { DeviceEntity("did:peer:device-$it", "did:peer:root-$it", null, thisDevice = true) }
    }
    private val account: MediatorDidRepository = mock { onBlocking { getOwnMediatorDid() } doReturn "did:peer:account" }
    private val closings = LinkedClosings(dao, { account }, FakeCloser(), { outbox })
    private val items = LinkSyncItems({ mock() }, { mock() }, { mock() }, { mock() }, { mock() }, { mock() }, { mock() }, { mock() }, { mock() }, { closings }, { mock() })

    private fun device(main: Boolean) = OwnDeviceEntity("d", "Phone", "android", main, "did:peer:our-link", "did:peer:their-link")

    private suspend fun ask(main: Boolean) = items.take(device(main), LinkItems.bare(LinkItems.CLOSINGS_WANT))

    @Test
    fun `the main device is answered with the closing of the account, the link and every DID under a root`() = runTest {
        ask(main = true)

        val answers = queued.map { checkNotNull(LinkItems.parseClosings(it)) }
        assertEquals(listOf(LinkItems.MAX_CLOSINGS, 1), answers.map { it.rows.size })
        for (answer in answers) {
            assertEquals("did:peer:account", FakeCloser().owner(checkNotNull(answer.account)))
            assertEquals("did:peer:our-link", FakeCloser().owner(checkNotNull(answer.link)))
        }
        assertEquals((0..LinkItems.MAX_CLOSINGS).map { "did:peer:device-$it" }, answers.flatMap { it.rows }.map { FakeCloser().owner(it) })
    }

    @Test
    fun `a report that still waits without a closing is given one before the answer`() = runTest {
        val old = SyncWire.encode(LinkItems.deviceKeys(DeviceKeys("did:peer:root", "did:peer:device-0", ByteArray(32), emptyList()))).toString()
        whenever(dao.syncItemsOf("d")).thenReturn(listOf(SyncOutboxEntity(id = 7, ownDeviceId = "d", item = old, queuedAt = 0)))

        ask(main = true)

        val rewritten = argumentCaptor<String>()
        verify(dao).rewriteSyncItem(eq(7), rewritten.capture())
        val keys = LinkItems.parseDeviceKeys(SyncWire.parseItem(rewritten.firstValue) as SyncItem.Other)
        assertEquals("did:peer:device-0", FakeCloser().owner(checkNotNull(keys?.close)))
    }

    @Test
    fun `nothing is answered to a device that is not the main one`() = runTest {
        ask(main = false)

        assertTrue(queued.isEmpty())
    }

    @Test
    fun `only the main device asks for closings and only a linked one gives them`() {
        assertTrue(SyncRules.mayTravel(LinkItems.CLOSINGS_WANT, senderIsMain = true, receiverIsMain = false))
        assertFalse(SyncRules.mayTravel(LinkItems.CLOSINGS_WANT, senderIsMain = false, receiverIsMain = true))
        assertTrue(SyncRules.mayTravel(LinkItems.CLOSINGS, senderIsMain = false, receiverIsMain = true))
        assertFalse(SyncRules.mayTravel(LinkItems.CLOSINGS, senderIsMain = true, receiverIsMain = false))
    }
}
