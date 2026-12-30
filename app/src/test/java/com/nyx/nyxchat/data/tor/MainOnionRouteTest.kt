package com.nyx.nyxchat.data.tor

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.concurrent.TimeUnit

/**
 * [MainOnionRoute]: what the main account holds of Tor while "Use Tor for all chats" is on. It holds
 * [TorHold.MAIN] before it starts the client, waits for ready and never falls back, hands out the
 * client of the socket and of a blob call on two keys of their own, and gives all of it back when
 * the session ends or the person turns the route off.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class MainOnionRouteTest {

    @get:Rule
    val folder = TemporaryFolder()

    private fun kotlinx.coroutines.test.TestScope.fixture(hosts: OnionHosts = OnionFixtures.hosts) = MainRouteFixture(folder.root, hosts = hosts, scope = CoroutineScope(StandardTestDispatcher(testScheduler)))

    // waiting for Tor

    @Test
    fun `a dial holds Tor for the main account, starts it, and waits until it is ready`() = runTest {
        val f = fixture()

        val ready = async { f.route.awaitReady(30_000) }
        runCurrent()

        assertTrue("Tor was asked to start", "start" in f.engine.calls)
        assertFalse("not ready yet, so the dial is still waiting", ready.isCompleted)
        f.engine.emit(TorStatus.Ready)
        runCurrent()
        assertTrue(ready.await())
        // The hold is visible as a client that the background cannot put to sleep
        f.controller.setDormant(true)
        assertEquals(listOf("dormant:false"), f.calls("dormant"))
    }

    @Test
    fun `Tor that is not ready in time gives no dial, and keeps the hold for the next try`() = runTest {
        val f = fixture()

        val ready = async { f.route.awaitReady(30_000) }
        runCurrent()
        advanceTimeBy(30_001)

        assertFalse(ready.await())
        f.controller.setDormant(true)
        assertEquals("the main account still holds it", listOf("dormant:false"), f.calls("dormant"))
    }

    @Test
    fun `a build with no onion address starts nothing and is never ready`() = runTest {
        val f = fixture(OnionHosts.NONE)

        assertFalse(f.route.awaitReady(30_000))

        assertEquals(emptyList<String>(), f.engine.calls)
    }

    // the two keys

    @Test
    fun `the socket's client is on the main socket key, with no read timeout and a ping`() = runTest {
        val f = fixture()
        f.engine.emit(TorStatus.Ready)

        val client = f.route.socketClient()

        assertEquals(listOf(MainOnionRoute.KEY_SOCKET), f.ports.opened.toList())
        assertEquals("nyx-main-socket", MainOnionRoute.KEY_SOCKET)
        assertEquals(0, client.readTimeoutMillis)
        assertEquals(TimeUnit.SECONDS.toMillis(30).toInt(), client.pingIntervalMillis)
    }

    @Test
    fun `the open of the socket has a deadline, since its upgrade has no read timeout`() = runTest {
        val f = fixture()

        assertEquals(90_000, f.route.socketClient().callTimeoutMillis)
    }

    @Test
    fun `after two dials that did not authenticate the next one opens the port anew`() = runTest {
        val f = fixture()

        f.route.socketClient()
        f.route.socketClient()
        assertEquals("the first two share a circuit", emptyList<String>(), f.ports.closed.toList())
        f.route.socketClient()

        assertEquals(listOf(MainOnionRoute.KEY_SOCKET), f.ports.closed.toList())
        assertEquals(3, f.ports.opened.size)

        // One that authenticates starts the count again
        f.route.socketAuthenticated()
        f.route.socketClient()
        f.route.socketClient()
        assertEquals(1, f.ports.closed.size)
    }

    @Test
    fun `a blob call's client is on the main blob key, with no call timeout`() = runTest {
        val f = fixture()

        val client = f.route.blobClient()

        assertEquals(listOf(MainOnionRoute.KEY_BLOB), f.ports.opened.toList())
        assertEquals("nyx-main-blob", MainOnionRoute.KEY_BLOB)
        assertEquals(0, client.callTimeoutMillis)
    }

    @Test
    fun `the client of an earlier dial is shut down when the next one is made`() = runTest {
        val f = fixture()

        val first = f.route.socketClient()
        val second = f.route.socketClient()

        assertTrue(first.dispatcher.executorService.isShutdown)
        assertFalse(second.dispatcher.executorService.isShutdown)
    }

    @Test
    fun `neither main key is a whistle's DID or the directory's key`() {
        val keys = setOf(MainOnionRoute.KEY_SOCKET, MainOnionRoute.KEY_BLOB)

        assertEquals(2, keys.size)
        assertFalse(keys.any { it.startsWith("did:") })
        assertNull("the directory's key is another", keys.firstOrNull { it == "nyx-directory" })
    }

    // giving it back

    @Test
    fun `turning the route off gives back both keys and the hold, and stops a client nothing else needs`() = runTest {
        val f = fixture()
        val ready = async { f.route.awaitReady(30_000) }
        runCurrent()
        f.engine.emit(TorStatus.Ready)
        runCurrent()
        ready.await()
        f.route.socketClient()
        f.route.blobClient()

        f.route.release()

        assertEquals(setOf(MainOnionRoute.KEY_SOCKET, MainOnionRoute.KEY_BLOB), f.ports.closed.toSet())
        assertEquals("the last hold ended, so the client stopped", listOf("stop"), f.calls("stop"))
    }

    @Test
    fun `turning the route off leaves a client a whistle still holds running`() = runTest {
        val f = fixture()
        f.controller.hold(TorHold.WHISTLES)
        val ready = async { f.route.awaitReady(30_000) }
        runCurrent()
        f.engine.emit(TorStatus.Ready)
        runCurrent()
        ready.await()

        f.route.release()

        assertEquals(emptyList<String>(), f.calls("stop"))
    }

    @Test
    fun `a session that ends gives it all back after the call in flight`() = runTest {
        val f = fixture()
        val ready = async { f.route.awaitReady(30_000) }
        runCurrent()
        f.engine.emit(TorStatus.Ready)
        runCurrent()
        ready.await()
        f.route.socketClient()

        f.route.endSession()
        advanceUntilIdle()

        assertTrue(MainOnionRoute.KEY_SOCKET in f.ports.closed)
        assertEquals(listOf("stop"), f.calls("stop"))
    }

    @Test
    fun `a dial that began after the session ended keeps the hold`() = runTest {
        val f = fixture()
        val first = async { f.route.awaitReady(30_000) }
        runCurrent()
        f.engine.emit(TorStatus.Ready)
        runCurrent()
        first.await()

        f.route.endSession()
        // The next session's dial takes the hold up before the ending runs
        val second = async(start = CoroutineStart.UNDISPATCHED) { f.route.awaitReady(30_000) }
        advanceUntilIdle()
        second.await()

        assertEquals("the ending found a newer dial and did nothing", emptyList<String>(), f.calls("stop"))
    }

    @Test
    fun `ending a session that never held Tor does nothing`() = runTest {
        val f = fixture()

        f.route.endSession()
        f.route.release()
        advanceUntilIdle()

        assertEquals(emptyList<String>(), f.engine.calls)
        assertEquals(emptyList<String>(), f.ports.closed.toList())
    }
}
