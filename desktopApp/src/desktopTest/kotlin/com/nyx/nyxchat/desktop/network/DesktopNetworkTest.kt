package com.nyx.nyxchat.desktop.network

import com.nyx.nyxchat.domain.model.NetworkStatus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicReference
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DesktopNetworkTest {
    private val addresses = AtomicReference(setOf("en0192.0.2.1"))
    private val session = MutableStateFlow(false)
    private val reported = CopyOnWriteArrayList<Long?>()
    private val scope = CoroutineScope(Dispatchers.Default)

    private fun network() = DesktopNetwork(scope, addresses::get, session, reported::add, pollMs = 20).also(DesktopNetwork::start)

    private fun waitFor(condition: () -> Boolean) {
        val deadline = System.nanoTime() + 5_000_000_000
        while (!condition()) {
            check(System.nanoTime() < deadline) { "Timed out" }
            Thread.sleep(10)
        }
    }

    @Test
    fun `an open session reports the network and every change of it`() {
        val network = network()
        assertEquals(NetworkStatus.CONNECTED, network.networkStatus.value)
        session.value = true
        waitFor { reported.size == 1 }

        addresses.set(setOf("en0192.0.2.9"))
        waitFor { reported.size == 2 }

        assertTrue(reported[0] != reported[1])
        scope.cancel()
    }

    @Test
    fun `no address at all is offline and reported as no network`() {
        val network = network()
        session.value = true
        waitFor { reported.size == 1 }

        addresses.set(emptySet())
        waitFor { network.networkStatus.value == NetworkStatus.NO_CONNECTION }
        waitFor { reported.size == 2 }

        assertNull(reported.last())
        assertTrue(!network.isConnected.value)
        scope.cancel()
    }

    @Test
    fun `a closed session reports nothing though the network changes`() = runBlocking {
        network()
        addresses.set(setOf("en0192.0.2.9"))
        Thread.sleep(200)

        assertTrue(reported.isEmpty())
        scope.cancel()
    }
}
