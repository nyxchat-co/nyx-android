package com.nyx.nyxchat.data.tor

import com.nyx.nyxchat.data.attachments.transfer.InMemoryAutoDownloadPreferences
import com.nyx.nyxchat.domain.tor.model.InvalidTorBridgesException
import com.nyx.nyxchat.domain.tor.model.TorBridgeConfig
import com.nyx.nyxchat.domain.tor.model.TorFailure
import com.nyx.nyxchat.domain.tor.model.TorScreen
import com.nyx.nyxchat.domain.tor.model.TorState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.eq
import org.mockito.kotlin.inOrder
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

/** [TorRepositoryImpl]: Tor's status as the settings screen reads it, and the bridge choice between the screen and the controller. */
class TorRepositoryImplTest {

    private val status = MutableStateFlow<TorStatus>(TorStatus.Off)
    private val route = MutableStateFlow(TorRoute.NONE)
    private val controller: TorController = mock()
    private val preferences = InMemoryAutoDownloadPreferences()
    private val store = TorBridgeStore(preferences)

    private fun repository(): TorRepositoryImpl {
        whenever(controller.status).thenReturn(status)
        whenever(controller.route).thenReturn(route)
        return TorRepositoryImpl(controller, store, FakeTorNetwork())
    }

    private val screen = TorScreen()

    private val line = "webtunnel 192.0.2.1:443 ${"A".repeat(40)} url=https://example.test/x"

    // status

    @Test
    fun `every status of the controller reads as a state of the screen`() = runTest {
        val repository = repository()

        suspend fun stateOf(value: TorStatus): TorState {
            status.value = value
            return repository.state.first()
        }

        assertEquals(TorState.Off, stateOf(TorStatus.Off))
        assertEquals(TorState.Connecting(0), stateOf(TorStatus.Bootstrapping(0)))
        assertEquals(TorState.Connecting(42), stateOf(TorStatus.Bootstrapping(42)))
        assertEquals(TorState.Connected, stateOf(TorStatus.Ready))
        assertEquals(TorState.Failed(TorFailure.OTHER), stateOf(TorStatus.Failed("something_new")))
    }

    @Test
    fun `every failure code of the client has a reason a person can act on`() = runTest {
        val repository = repository()
        val expected = mapOf(
            "offline" to TorFailure.BLOCKED,
            "filtered" to TorFailure.BLOCKED,
            "cant_reach_tor" to TorFailure.BLOCKED,
            "cant_bootstrap" to TorFailure.BLOCKED,
            "blocked" to TorFailure.BLOCKED,
            "bootstrap_failed" to TorFailure.BLOCKED,
            "clock_skewed" to TorFailure.CLOCK_SKEWED,
            "invalid_bridge_line" to TorFailure.BRIDGE,
            "pt_start_failed" to TorFailure.BRIDGE,
            "unsupported_transport" to TorFailure.BRIDGE,
            "listen_failed" to TorFailure.BRIDGE,
            "no_onion_hosts" to TorFailure.UNAVAILABLE,
            "library_unavailable" to TorFailure.UNAVAILABLE,
            "client_init" to TorFailure.UNAVAILABLE,
        )

        expected.forEach { (code, failure) ->
            status.value = TorStatus.Failed(code)
            assertEquals(code, TorState.Failed(failure), repository.state.first())
        }
    }

    @Test
    fun `offline from the client is offline only while the phone is, else a network that drops Tor`() = runTest {
        val repository = repository()
        status.value = TorStatus.Failed("offline")

        route.value = TorRoute(TorBridgeSetting.None, offline = true, unreachable = false)
        assertEquals(TorState.Failed(TorFailure.OFFLINE), repository.state.first())

        route.value = TorRoute(TorBridgeSetting.None, offline = false, unreachable = false)
        assertEquals(TorState.Failed(TorFailure.BLOCKED), repository.state.first())
    }

    // bridges

    @Test
    fun `applying saves the choice, the lines as the text the person pasted, and moves a running client to it`() = runTest {
        val repository = repository()

        repository.applyBridges(TorBridgeConfig(webtunnelLines = "  $line  \n\n"))

        assertEquals(TorBridgeConfig(line), repository.bridges())
        val choice = TorBridgeChoice(webtunnel = TorBridgeSetting.Webtunnel.parse(line))
        assertEquals(choice, store.choice())
        verify(controller).reroute(choice)

        repository.applyBridges(TorBridgeConfig())
        assertEquals(TorBridgeConfig(), repository.bridges())
    }

    @Test
    fun `a line that is not a webtunnel line saves nothing and restarts nothing`() = runTest {
        val repository = repository()
        repository.applyBridges(TorBridgeConfig())

        listOf("obfs4 192.0.2.1:443 ${"A".repeat(40)}", "not a bridge line at all", "webtunnel 192.0.2.1:443\u0007", "webtunnel", "Bridge webtunnel", "webtunnel 192.0.2.1:443", "webtunnel [2001:db8::1]:443").forEach { text ->
            assertThrows(text, InvalidTorBridgesException::class.java) { runBlocking { repository.applyBridges(TorBridgeConfig(text)) } }
        }

        assertEquals(TorBridgeChoice(), store.choice())
        verify(controller, times(1)).reroute(any())
    }

    // start and reset

    @Test
    fun `start gives the controller the saved bridges`() = runTest {
        val repository = repository()
        repository.applyBridges(TorBridgeConfig(webtunnelLines = line))

        repository.start(screen)

        verify(controller).start(yields(TorBridgeChoice(webtunnel = TorBridgeSetting.Webtunnel.parse(line))), eq(TorHold.SETTINGS))
    }

    @Test
    fun `start wakes the client before it starts one, so a flag left by the background does not sleep it`() = runTest {
        val repository = repository()

        repository.start(screen)

        inOrder(controller) {
            verify(controller).setDormant(false)
            verify(controller).start(yields(TorBridgeChoice()), eq(TorHold.SETTINGS))
        }
    }

    @Test
    fun `start holds Tor for the screen as it starts one, and release ends that hold only`() = runTest {
        val repository = repository()

        repository.start(screen)
        repository.release(screen)

        inOrder(controller) {
            verify(controller).start(yields(TorBridgeChoice()), eq(TorHold.SETTINGS))
            verify(controller).release(TorHold.SETTINGS)
        }
        verify(controller, never()).stop()
        verify(controller, never()).wipe()
    }

    @Test
    fun `a late release of a screen left does not end the hold of the screen that opened after it`() = runTest {
        val repository = repository()
        val next = TorScreen()
        repository.start(screen)
        repository.start(next)

        repository.release(screen)
        verify(controller, never()).release(TorHold.SETTINGS)

        repository.release(next)
        verify(controller).release(TorHold.SETTINGS)
    }

    @Test
    fun `a release of a screen that never started leaves the hold of the one that did`() = runTest {
        val repository = repository()
        repository.start(screen)

        repository.release(TorScreen())
        verify(controller, never()).release(TorHold.SETTINGS)

        repository.release(screen)
        verify(controller).release(TorHold.SETTINGS)
    }

    @Test
    fun `reset wipes the controller and leaves the saved bridges`() = runTest {
        val repository = repository()
        repository.applyBridges(TorBridgeConfig())

        repository.reset()

        verify(controller).wipe()
        assertEquals(TorBridgeChoice(), store.choice())
    }
}
