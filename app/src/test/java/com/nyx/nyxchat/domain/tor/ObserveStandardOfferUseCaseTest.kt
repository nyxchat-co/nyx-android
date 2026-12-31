package com.nyx.nyxchat.domain.tor

import com.nyx.nyxchat.domain.devices.AccountDevice
import com.nyx.nyxchat.domain.devices.LinkedDevices
import com.nyx.nyxchat.domain.message.AppVisibility
import com.nyx.nyxchat.domain.model.NetworkStatus
import com.nyx.nyxchat.domain.repository.WebSocketRepository
import com.nyx.nyxchat.domain.tor.model.PrivacyLevel
import com.nyx.nyxchat.domain.tor.model.StandardOffer
import com.nyx.nyxchat.domain.tor.model.TorFailure
import com.nyx.nyxchat.domain.tor.model.TorRouteState
import com.nyx.nyxchat.domain.tor.model.TorState
import com.nyx.nyxchat.domain.tor.usecase.ObserveStandardOfferUseCase
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever

/**
 * [ObserveStandardOfferUseCase]: when Standard is offered to a person whose chats wait for Tor: after
 * 3 minutes without the socket once a round of routes has failed, after 5 otherwise, with the app in
 * front, unlocked, online and the clock not known to be wrong. "Keep waiting" holds it back until the
 * socket has authenticated once. It only offers: the level never moves.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ObserveStandardOfferUseCaseTest {

    private class Visibility : AppVisibility {
        var visible = true
        override fun isVisible() = visible
        override val starts = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
        override val stops: Flow<Unit> get() = stopped
        val stopped = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    }

    /** It starts unlocked, at Medium on the main device, with a dial under way, a network, the app in front and no round failed. */
    private class Rig {
        val routes = FakeMediatorRouteRepository().also { it.startAt(PrivacyLevel.TOR) }
        val tor = FakeTorRepository()
        val session = MutableStateFlow(true)
        val connected = MutableStateFlow(false)
        val dialling = MutableStateFlow(true)
        val network = MutableStateFlow(NetworkStatus.CONNECTED)
        val clockFault = MutableStateFlow(false)
        val visibility = Visibility()
        var main = true
        lateinit var useCase: ObserveStandardOfferUseCase

        fun roundFails(failed: Boolean = true) {
            tor.currentRoute.value = TorRouteState(unreachable = failed)
        }

        fun background() {
            visibility.visible = false
            visibility.stopped.tryEmit(Unit)
        }

        fun foreground() {
            visibility.visible = true
            visibility.starts.tryEmit(Unit)
        }

        fun lock() {
            session.value = false
            dialling.value = false
        }

        fun unlock() {
            session.value = true
            dialling.value = true
        }
    }

    private class Step(val afterMs: Long, val expected: StandardOffer?, val change: Rig.() -> Unit = {})

    private fun TestScope.offer(rig: Rig): StateFlow<StandardOffer?> {
        val connection: WebSocketRepository = mock()
        whenever(connection.isConnected).thenReturn(rig.connected)
        whenever(connection.isDialling).thenReturn(rig.dialling)
        val devices = object : LinkedDevices {
            override fun observe() = emptyFlow<List<AccountDevice>>()

            override suspend fun isMain() = rig.main
        }
        rig.useCase = ObserveStandardOfferUseCase(rig.routes, connection, rig.tor, rig.session, rig.network, rig.visibility, rig.clockFault, { devices }, backgroundScope) { testScheduler.currentTime }
        val flow = rig.useCase()
        backgroundScope.launch { flow.collect {} }
        runCurrent()
        return flow
    }

    private val medium = StandardOffer(PrivacyLevel.TOR, linked = false)

    private val cases: Map<String, List<Step>> = mapOf(
        "5 minutes while no round of routes has failed" to listOf(
            Step(299_999, null),
            Step(1, medium),
        ),
        "3 minutes once one has" to listOf(
            Step(60_000, null) { roundFails() },
            Step(119_999, null),
            Step(1, medium),
        ),
        "at once when a round fails after the 3 minutes" to listOf(
            Step(200_000, null),
            Step(0, medium) { roundFails() },
        ),
        "it stays while the same wait goes on, whatever the routes do next" to listOf(
            Step(0, null) { roundFails() },
            Step(180_000, medium),
            Step(1_000, medium) { roundFails(false) },
        ),
        "with Tor connected and the server silent for an hour there is no offer, and what Tor was not connected for adds up" to listOf(
            Step(200_000, null) { tor.current.value = TorState.Connecting(10) },
            Step(3_600_000, null) { tor.current.value = TorState.Connected },
            Step(99_999, null) { tor.current.value = TorState.Connecting(10) },
            Step(1, medium),
            // What is due stays, so the sheet does not close under a finger
            Step(3_600_000, medium) { tor.current.value = TorState.Connected },
        ),
        "a level without Tor offers nothing" to listOf(
            Step(0, null) { routes.startAt(PrivacyLevel.STANDARD) },
            Step(600_000, null),
        ),
        "Maximum is offered without a switch" to listOf(
            Step(0, null) { routes.startAt(PrivacyLevel.MAXIMUM) },
            Step(300_000, StandardOffer(PrivacyLevel.MAXIMUM, linked = false)),
        ),
        "a linked device is offered without a switch" to listOf(
            Step(0, null) { main = false },
            Step(300_000, StandardOffer(PrivacyLevel.TOR, linked = true)),
        ),
        "a lock takes it away and starts the wait over" to listOf(
            Step(300_000, medium),
            Step(0, null) { lock() },
            Step(600_000, null),
            Step(299_999, null) { unlock() },
            Step(1, medium),
        ),
        "the background hides it, and counts nothing" to listOf(
            Step(200_000, null),
            Step(600_000, null) { background() },
            Step(99_999, null) { foreground() },
            Step(1, medium),
            Step(0, null) { background() },
            Step(0, medium) { foreground() },
        ),
        "the background keeps the wait however long it lasts, its socket closed, and only a lock starts it over" to listOf(
            Step(200_000, null),
            Step(6 * 60 * 60_000L, null) {
                background()
                dialling.value = false
            },
            Step(99_999, null) {
                foreground()
                dialling.value = true
            },
            Step(1, medium),
        ),
        "no network hides it, and counts nothing" to listOf(
            Step(200_000, null),
            Step(600_000, null) { network.value = NetworkStatus.NO_CONNECTION },
            Step(99_999, null) { network.value = NetworkStatus.CONNECTED },
            Step(1, medium),
            Step(0, null) { network.value = NetworkStatus.NO_CONNECTION },
        ),
        "a network that only leads to a sign-in page hides it, and counts nothing" to listOf(
            Step(200_000, null),
            Step(600_000, null) { tor.currentRoute.value = TorRouteState(offline = true) },
            Step(99_999, null) { tor.currentRoute.value = TorRouteState() },
            Step(1, medium),
            Step(0, null) { tor.currentRoute.value = TorRouteState(offline = true) },
        ),
        "a dial that is paused offers nothing" to listOf(
            Step(200_000, null),
            Step(600_000, null) { dialling.value = false },
            Step(99_999, null) { dialling.value = true },
            Step(1, medium),
        ),
        "a clock Tor calls wrong offers nothing, while it tries again too" to listOf(
            Step(0, null) { tor.current.value = TorState.Failed(TorFailure.CLOCK_SKEWED) },
            Step(1_000, null) { tor.current.value = TorState.Connecting(10) },
            Step(600_000, null),
            Step(0, medium) { tor.current.value = TorState.Failed(TorFailure.BLOCKED) },
        ),
        "a clock the server's frames call wrong offers nothing" to listOf(
            Step(0, null) { clockFault.value = true },
            Step(600_000, null),
            Step(0, medium) { clockFault.value = false },
        ),
        "connecting takes it away, and the next wait is counted from nothing" to listOf(
            Step(300_000, medium),
            Step(0, null) { connected.value = true },
            Step(299_999, null) { connected.value = false },
            Step(1, medium),
        ),
        "a connection that comes up between drops is no wait of minutes" to listOf(
            Step(200_000, null),
            Step(1_000, null) { connected.value = true },
            Step(200_000, null) { connected.value = false },
        ),
    )

    @Test
    fun `the offer follows the wait for the socket`() = cases.forEach { (name, steps) ->
        runTest {
            val rig = Rig()
            val offer = offer(rig)
            steps.forEachIndexed { index, step ->
                step.change(rig)
                runCurrent()
                advanceTimeBy(step.afterMs)
                runCurrent()
                assertEquals("$name, step $index", step.expected, offer.value)
            }
        }
    }

    @Test
    fun `after Keep waiting nothing is offered, across a lock, until the socket has connected once`() = runTest {
        val rig = Rig()
        val offer = offer(rig)
        fun pass(ms: Long) {
            runCurrent()
            advanceTimeBy(ms)
            runCurrent()
        }
        pass(300_000)

        // Two taps on one sheet are one "Keep waiting"
        rig.useCase.keepWaiting()
        runCurrent()
        rig.useCase.keepWaiting()
        pass(600_000)
        assertEquals(null, offer.value)
        rig.lock()
        pass(1_000)
        rig.unlock()
        pass(600_000)
        assertEquals(null, offer.value)

        rig.connected.value = true
        pass(1_000)
        rig.connected.value = false
        pass(300_000)
        assertEquals(medium, offer.value)
    }

    @Test
    fun `after the second Keep waiting nothing is offered any more`() = runTest {
        val rig = Rig()
        val offer = offer(rig)
        fun pass(ms: Long) {
            runCurrent()
            advanceTimeBy(ms)
            runCurrent()
        }
        repeat(2) {
            pass(300_000)
            assertEquals("offer $it", medium, offer.value)
            rig.useCase.keepWaiting()
            rig.connected.value = true
            pass(1_000)
            rig.connected.value = false
        }

        pass(6 * 60 * 60_000L)

        assertEquals(null, offer.value)
    }

    @Test
    fun `hours of waiting never move the level`() = runTest {
        val rig = Rig()
        val offer = offer(rig)
        rig.roundFails()

        advanceTimeBy(6 * 60 * 60_000L)
        runCurrent()

        assertEquals(medium, offer.value)
        assertEquals(PrivacyLevel.TOR, rig.routes.privacyLevel.value)
        assertEquals(emptyList<PrivacyLevel>(), rig.routes.calls)
    }
}
