package com.nyx.nyxchat.data.pay

import com.nyx.nyxchat.data.attachments.transfer.InMemoryAutoDownloadPreferences
import com.nyx.nyxchat.data.network.security.ClearnetGate
import com.nyx.nyxchat.data.tor.FakeTorEngine
import com.nyx.nyxchat.data.tor.OnionFixtures
import com.nyx.nyxchat.data.tor.TorBridgeChoice
import com.nyx.nyxchat.data.tor.TorBridgeSetting
import com.nyx.nyxchat.data.tor.TorBridgeStore
import com.nyx.nyxchat.data.tor.TorController
import com.nyx.nyxchat.data.tor.TorDirectories
import com.nyx.nyxchat.data.tor.TorHold
import com.nyx.nyxchat.data.tor.TorHttp
import com.nyx.nyxchat.data.tor.TorStatus
import com.nyx.nyxchat.data.tor.torControllerOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** What a payment request asks of Tor: one start with the person's choice, and a hold that outlives it only when a bridge was needed. */
class TorPayRouteTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val engine = FakeTorEngine()
    private val request = PayRequest(OnionFixtures.hosts.hosts, "/pay/v1/issue", null, "{}")
    private val store = TorBridgeStore(InMemoryAutoDownloadPreferences())

    private fun route(controller: TorController, scope: CoroutineScope) = TorPayRoute(controller, TorHttp(controller, OnionFixtures.hosts), store, OnionFixtures.hosts, scope, { 0L }, TorFailureMemory(InMemoryAutoDownloadPreferences()) { true }, readyWaitMs = 1_000)

    @Test
    fun `a request starts Tor once with the saved choice, and lets it go when it did not bootstrap`() = runTest {
        store.save(TorBridgeChoice(webtunnel = TorBridgeSetting.Webtunnel.parse(OnionFixtures.WEBTUNNEL_LINE)))
        val controller = torControllerOf(engine, TorDirectories.under(folder.root), store = store)

        assertNull(route(controller, backgroundScope).send(request))

        assertEquals(1, engine.started.size)
        assertEquals("saved lines are the only route", listOf(OnionFixtures.WEBTUNNEL_LINE), engine.started.single().bridgeLines)
        assertEquals(TorStatus.Off, controller.status.value)
    }

    @Test
    fun `a Tor that did not come up is remembered for a day, and only where the plain network is allowed`() = runTest {
        val controller = torControllerOf(engine, TorDirectories.under(folder.root), store = store)
        val preferences = InMemoryAutoDownloadPreferences()
        var now = 1_000_000L
        var plainAllowed = true
        val route = TorPayRoute(controller, TorHttp(controller, OnionFixtures.hosts), store, OnionFixtures.hosts, backgroundScope, { now }, TorFailureMemory(preferences) { plainAllowed })
        val batch = PayRequest(OnionFixtures.hosts.hosts, "/pay/v1/issue", "https://issuer.example/v1/issue", "{}")
        suspend fun waitOf(request: PayRequest): Long {
            val before = testScheduler.currentTime
            assertNull(route.send(request))
            return testScheduler.currentTime - before
        }

        assertEquals("the keys document leaves no note", TorPayRoute.READY_WAIT_MS, waitOf(PayRequest(batch.onionHosts, "/pay/keys", batch.clearnetUrl, null)))

        // The app is closed after half a minute, long before the full wait ends
        val short = launch { route.send(batch) }
        advanceTimeBy(TorPayRoute.FIRST_WAIT_MS + 1)
        short.cancelAndJoin()

        assertEquals(TorPayRoute.FIRST_WAIT_MS, waitOf(batch))
        plainAllowed = false
        assertEquals("with every chat over Tor the wait stays whole", TorPayRoute.READY_WAIT_MS, waitOf(batch))
        plainAllowed = true
        now += TorFailureMemory.KEEP_MS
        assertEquals(TorPayRoute.READY_WAIT_MS, waitOf(batch))
        assertEquals(TorPayRoute.FIRST_WAIT_MS, waitOf(batch))
    }

    @Test
    fun `with every chat over Tor a failed Tor leaves no note and nothing goes to the plain network`() = runTest {
        val controller = torControllerOf(engine, TorDirectories.under(folder.root), store = store)
        val preferences = InMemoryAutoDownloadPreferences()
        val memory = TorFailureMemory(preferences) { false }.apply { failed(0L) }
        MockWebServer().use { issuer ->
            issuer.start()
            val plain = ClearnetPayRoute(OkHttpClient.Builder().addInterceptor(ClearnetGate(torRoute = { true })).build())
            val tor = TorPayRoute(controller, TorHttp(controller, OnionFixtures.hosts), store, OnionFixtures.hosts, backgroundScope, { 1L }, memory)
            val http = PayHttp { listOf(tor, plain) }

            assertNull(http.send(PayRequest(OnionFixtures.hosts.hosts, "/pay/v1/issue", issuer.url("/v1/issue").toString(), "{}")))

            assertEquals(TorPayRoute.READY_WAIT_MS, testScheduler.currentTime)
            assertEquals(0, issuer.requestCount)
        }
    }

    @Test
    fun `a request that needed a bridge keeps its hold for the window, then Tor stops`() = runTest {
        store.save(TorBridgeChoice(webtunnel = TorBridgeSetting.Webtunnel.parse(OnionFixtures.WEBTUNNEL_LINE)))
        store.rememberBridgeNeeded(true)
        val controller = torControllerOf(engine, TorDirectories.under(folder.root), store = store)
        // The first start of a run goes direct whatever is remembered; a request after it goes to the bridge
        controller.start({ TorBridgeChoice() }, TorHold.MAILBOXES)
        controller.release(TorHold.MAILBOXES)
        // The window's clock is its own: the request's network call is real time, and must not run the window out
        val window = TestScope()
        val route = route(controller, window.backgroundScope)
        controller.hold(TorHold.WHISTLES)

        val sent = async { route.send(request) }
        runCurrent()
        engine.emit(TorStatus.Ready)
        runCurrent()
        sent.await()
        controller.release(TorHold.WHISTLES)

        assertEquals(TorStatus.Ready, controller.status.value)
        window.testScheduler.advanceTimeBy(TorPayRoute.WINDOW_MS + 1)
        window.testScheduler.runCurrent()
        assertEquals(TorStatus.Off, controller.status.value)
    }
}
