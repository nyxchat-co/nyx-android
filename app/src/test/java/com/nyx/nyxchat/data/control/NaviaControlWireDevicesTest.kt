package com.nyx.nyxchat.data.control

import com.nyx.nyxchat.data.navia.NaviaManager
import com.nyx.nyxchat.data.ratchet.RatchetNoSessionException
import com.nyx.nyxchat.data.whistle.WhistleWire
import com.nyx.nyxchat.domain.control.WireResult
import com.nyx.nyxchat.domain.devices.PeerDevices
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
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

/** A control frame to a linked device: with no session it holds its row, and a `gone` that says the device is closed is noted. */
class NaviaControlWireDevicesTest {
    private val navia: NaviaManager = mock()
    private val socket: WebSocketRepository = mock()
    private val whistles: WhistleWire = mock()
    private val devices: PeerDevices = mock()
    private val wire = NaviaControlWire(navia, socket, whistles, PayFunding.None, devices)

    @Test
    fun `a device with no session holds the row`() = runTest {
        whenever(whistles.carries(any())).thenReturn(false)
        whenever(navia.packRoutedIfOpen(any(), any(), any())).thenAnswer { throw RatchetNoSessionException() }

        assertEquals(WireResult.NO_SESSION, wire.send("{}", "did:me", "did:peer-device"))
    }

    @Test
    fun `only a gone that says closed marks the device the frame was for`() = runTest {
        whenever(whistles.carries(any())).thenReturn(false)
        whenever(navia.packRoutedIfOpen(any(), any(), any())).thenReturn(routed("frame"))
        var closed = false
        whenever(socket.sendRouted(any())).thenAnswer { throw MediatorNackedException(NackCode.GONE, null, closed) }

        assertEquals(WireResult.REFUSED, wire.send("{}", "did:me", "did:peer-device"))
        verify(devices, never()).closed(any())

        closed = true
        assertEquals(WireResult.REFUSED, wire.send("{}", "did:me", "did:peer-device"))
        verify(devices).closed("did:peer-device")
    }
}
