package com.nyx.nyxchat.data.control

import com.nyx.nyxchat.data.navia.NaviaManager
import com.nyx.nyxchat.data.ratchet.RatchetNoSessionException
import com.nyx.nyxchat.data.whistle.WhistleWire
import com.nyx.nyxchat.domain.control.WireResult
import com.nyx.nyxchat.domain.pay.PayFunding
import com.nyx.nyxchat.domain.repository.WebSocketRepository
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever

/** A control frame to a linked device with no session holds its row. */
class NaviaControlWireDevicesTest {
    private val navia: NaviaManager = mock()
    private val socket: WebSocketRepository = mock()
    private val whistles: WhistleWire = mock()
    private val wire = NaviaControlWire(navia, socket, whistles, PayFunding.None)

    @Test
    fun `a device with no session holds the row`() = runTest {
        whenever(whistles.carries(any())).thenReturn(false)
        whenever(navia.packRoutedIfOpen(any(), any(), any())).thenAnswer { throw RatchetNoSessionException() }

        assertEquals(WireResult.NO_SESSION, wire.send("{}", "did:me", "did:peer-device"))
    }
}
