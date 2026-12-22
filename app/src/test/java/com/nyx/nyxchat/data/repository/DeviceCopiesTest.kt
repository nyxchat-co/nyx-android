package com.nyx.nyxchat.data.repository

import com.nyx.nyxchat.data.navia.NaviaManager
import com.nyx.nyxchat.domain.devices.PeerDevices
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
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** A group frame that went to a member's root follows to each linked device of that member that has a session. */
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class DeviceCopiesTest {

    private val navia: NaviaManager = mock()
    private val socket: WebSocketRepository = mock()
    private val devices = object : PeerDevices {
        override suspend fun fanOut(roots: List<String>): Map<String, String> = roots.associateWith { it }

        override suspend fun linkedOf(root: String): List<String> = listOf("phone", "tablet", "desktop")

        override suspend fun rootOf(did: String): String = did
    }

    @Test
    fun `each linked device with a session is sent the frame, and one with none is not asked for a session`() = runTest {
        whenever(navia.awaitsRatchetSession(any(), any())).thenReturn(false)
        whenever(navia.awaitsRatchetSession("us", "tablet")).thenReturn(true)
        whenever(navia.packRouted(any(), eq("us"), any())).thenAnswer { routed("for-${it.arguments[2]}") }

        sendToDevices(devices, navia, socket, PayFunding.None, "{}", "us", "bob")

        verify(socket).sendRouted(routed("for-phone"))
        verify(socket).sendRouted(routed("for-desktop"))
        verify(navia, never()).packRouted(any(), any(), eq("tablet"))
    }

    @Test
    fun `a device with no session is owed its copy until the session exists`() = runTest {
        whenever(navia.awaitsRatchetSession(any(), any())).thenReturn(false)
        whenever(navia.awaitsRatchetSession("us", "tablet")).thenReturn(true)
        whenever(navia.packRouted(any(), eq("us"), any())).thenAnswer { routed("for-${it.arguments[2]}") }
        val owed = mutableListOf<String>()

        sendToDevices(devices, navia, socket, PayFunding.None, "{}", "us", "bob") { owed += it }

        assertEquals(listOf("tablet"), owed)
    }

    @Test
    fun `a copy that fails leaves the others going`() = runTest {
        whenever(navia.awaitsRatchetSession(any(), any())).thenReturn(false)
        whenever(navia.packRouted(any(), any(), eq("phone"))).thenThrow(IllegalStateException("unknown did"))
        whenever(navia.packRouted(any(), any(), eq("tablet"))).thenReturn(routed("for-tablet"))
        whenever(navia.packRouted(any(), any(), eq("desktop"))).thenReturn(routed("for-desktop"))
        whenever(socket.sendRouted(routed("for-tablet"))).thenThrow(IllegalStateException("socket closed"))

        sendToDevices(devices, navia, socket, PayFunding.None, "{}", "us", "bob")

        verify(socket).sendRouted(routed("for-desktop"))
    }

    @Test
    fun `a copy refused for payment goes again once its mark is paid for`() = runTest {
        val pay: PayFunding = mock()
        whenever(navia.awaitsRatchetSession(any(), any())).thenReturn(false)
        whenever(navia.packRouted(any(), any(), any())).thenAnswer { routed("for-${it.arguments[2]}") }
        whenever(socket.sendRouted(any())).thenThrow(MediatorNackedException(NackCode.PAYMENT_REQUIRED, null)).thenAnswer { }
        whenever(pay.fund(listOf("phone"), MarkKind.IN, "us", group = true)).thenReturn(FundResult(setOf("phone"), emptySet(), emptySet()))

        sendToDevices(devices, navia, socket, pay, "{}", "us", "bob")

        verify(socket, times(2)).sendRouted(routed("for-phone"))
        verify(socket).sendRouted(routed("for-tablet"))
    }
}
