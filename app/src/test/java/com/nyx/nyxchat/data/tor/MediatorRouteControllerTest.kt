package com.nyx.nyxchat.data.tor

import com.nyx.nyxchat.data.attachments.transfer.RoutedBlobTransfers
import com.nyx.nyxchat.data.linkpreview.LinkPreviewFetcher
import com.nyx.nyxchat.data.websocket.WebSocketManager
import com.nyx.nyxchat.domain.tor.model.PrivacyLevel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.mockito.kotlin.inOrder
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

/**
 * [MediatorRouteController]: the one place the route changes. Turning on stores the choice first (the
 * gate shuts), stops what the clearnet clients had in flight and closes their pooled connections,
 * then moves the socket; turning off
 * stores, moves the socket, and only then gives back what the main account held of Tor. An off that
 * could not be stored changes nothing.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class MediatorRouteControllerTest {

    @get:Rule
    val folder = TemporaryFolder()

    private val preferences = FakeKeyValueStore()
    private val socket: WebSocketManager = mock()
    private val client: OkHttpClient = mock()
    private val dispatcher: okhttp3.Dispatcher = mock()
    private val pool: okhttp3.ConnectionPool = mock()
    private val blobs: RoutedBlobTransfers = mock()
    private val previews: LinkPreviewFetcher = mock()

    private fun kotlinx.coroutines.test.TestScope.controller(
        hosts: OnionHosts = OnionFixtures.hosts,
        store: MediatorRouteStore = routeStore(preferences = preferences),
    ): Pair<MediatorRouteController, MainRouteFixture> {
        org.mockito.kotlin.whenever(client.dispatcher).thenReturn(dispatcher)
        org.mockito.kotlin.whenever(client.connectionPool).thenReturn(pool)
        val fixture = MainRouteFixture(folder.root, hosts = hosts, scope = CoroutineScope(StandardTestDispatcher(testScheduler)))
        val controller = MediatorRouteController(store, dagger.Lazy { socket }, fixture.route, hosts, dagger.Lazy { client }, dagger.Lazy { setOf(blobs, previews) })
        return controller to fixture
    }

    @Test
    fun `turning on stores the choice, stops every clearnet request in flight and closes the pooled connections, then moves the socket`() = runTest {
        val store = routeStore(preferences = preferences)
        val (controller, _) = controller(store = store)

        assertTrue(controller.turnOn())

        assertTrue(store.isTor)
        inOrder(dispatcher, pool, blobs, previews, socket) {
            verify(dispatcher).cancelAll()
            verify(pool).evictAll()
            verify(blobs).cancelInFlight()
            verify(previews).cancelInFlight()
            verify(socket).onRouteChanged()
        }
    }

    @Test
    fun `a build with no onion address cannot turn it on, and stores nothing`() = runTest {
        val store = routeStore(preferences = preferences)
        val (controller, _) = controller(hosts = OnionHosts.NONE, store = store)

        assertFalse(controller.isAvailable)
        assertFalse(controller.turnOn())

        assertFalse(store.isTor)
        verify(socket, never()).onRouteChanged()
    }

    @Test
    fun `turning on with the write failing is still on, since on is the safe side, and says it was not stored`() = runTest {
        val store = routeStore(preferences = preferences)
        val (controller, _) = controller(store = store)
        preferences.commitFails = true

        assertFalse(controller.turnOn())

        assertTrue(store.isTor)
        verify(socket).onRouteChanged()
    }

    @Test
    fun `turning off stores it, moves the socket, and gives back the keys and the hold`() = runTest {
        val store = routeStore(torForAll = true, preferences = preferences)
        val (controller, fixture) = controller(store = store)
        val ready = async { fixture.route.awaitReady(30_000) }
        runCurrent()
        fixture.engine.emit(TorStatus.Ready)
        runCurrent()
        ready.await()
        fixture.route.socketClient()
        fixture.route.blobClient()

        assertTrue(controller.turnOff())

        assertFalse(store.isTor)
        assertEquals(setOf(MainOnionRoute.KEY_SOCKET, MainOnionRoute.KEY_BLOB), fixture.ports.closed.toSet())
        assertEquals(listOf("stop"), fixture.calls("stop"))
        inOrder(socket) { verify(socket).onRouteChanged() }
    }

    @Test
    fun `an off that could not be stored changes nothing and gives nothing back`() = runTest {
        val store = routeStore(torForAll = true, preferences = preferences)
        val (controller, fixture) = controller(store = store)
        fixture.route.blobClient()
        preferences.commitFails = true

        assertFalse(controller.turnOff())

        assertTrue("Tor stays on", store.isTor)
        verify(socket, never()).onRouteChanged()
        assertEquals(emptyList<String>(), fixture.ports.closed.toList())
    }

    @Test
    fun `turning on at Maximum stores that level, and turning off from it goes back to the clearnet`() = runTest {
        val store = routeStore(preferences = preferences)
        val (controller, _) = controller(store = store)

        assertTrue(controller.turnOn(PrivacyLevel.MAXIMUM))
        assertEquals(PrivacyLevel.MAXIMUM, store.level.value)

        assertTrue(controller.turnOff())
        assertEquals(PrivacyLevel.STANDARD, store.level.value)
        verify(socket, times(2)).onRouteChanged()
    }

    @Test
    fun `moving between Tor and Maximum stores the level and leaves the socket alone`() = runTest {
        val store = routeStore(torForAll = true, preferences = preferences)
        val (controller, _) = controller(store = store)

        assertTrue(controller.changeTorLevel(PrivacyLevel.MAXIMUM))
        assertEquals(PrivacyLevel.MAXIMUM, store.level.value)
        verify(socket, never()).onRouteChanged()
    }
}
