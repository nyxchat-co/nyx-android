package com.nyx.nyxchat.data.pay

import com.nyx.nyxchat.data.attachments.transfer.InMemoryAutoDownloadPreferences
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
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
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

    private fun route(controller: TorController, scope: CoroutineScope) = TorPayRoute(controller, TorHttp(controller, OnionFixtures.hosts), store, OnionFixtures.hosts, scope, { 0L }, readyWaitMs = 1_000)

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
