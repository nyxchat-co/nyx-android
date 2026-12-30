package com.nyx.nyxchat.domain.network.usecase

import com.nyx.nyxchat.domain.auth.AuthenticationStateManager
import com.nyx.nyxchat.domain.model.ConnectionIndicator
import com.nyx.nyxchat.domain.model.NetworkStatus
import com.nyx.nyxchat.domain.repository.AccountSupersededRepository
import com.nyx.nyxchat.domain.repository.NetworkConnectivityRepository
import com.nyx.nyxchat.domain.repository.WebSocketRepository
import com.nyx.nyxchat.domain.tor.model.MainTorNotice
import com.nyx.nyxchat.domain.tor.usecase.ObserveMainTorNoticeUseCase
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock

/**
 * [ObserveConnectionIndicatorUseCase]: the socket decides, the system's network status only picks
 * the wording, a short outage never shows, and nothing shows without an open session.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ObserveConnectionIndicatorUseCaseTest {

    private val socket = MutableStateFlow(true)
    private val network = MutableStateFlow(NetworkStatus.CONNECTED)
    private val sessionOpen = MutableStateFlow(true)

    private val dialling = MutableStateFlow(true)
    private val webSocketRepository: WebSocketRepository = mock {
        on { isConnected } doReturn socket
        on { isDialling } doReturn dialling
    }
    private val networkRepository: NetworkConnectivityRepository = mock { on { networkStatus } doReturn network }
    private val authStateManager: AuthenticationStateManager = mock { on { isAuthenticated } doReturn sessionOpen }
    private val superseded = MutableStateFlow(false)
    private val supersededRepository: AccountSupersededRepository = mock { on { isSuperseded } doReturn superseded }
    private val torNotice = MutableStateFlow<MainTorNotice?>(null)
    private val observeMainTorNoticeUseCase: ObserveMainTorNoticeUseCase = mock { on { invoke() } doReturn torNotice }
    private val useCase = ObserveConnectionIndicatorUseCase(webSocketRepository, networkRepository, authStateManager, supersededRepository, observeMainTorNoticeUseCase)

    private companion object {
        const val DELAY_MS = 3_000L
    }

    /** Collects the strip's wording into a list, starting a collector the test's scope runs. */
    private fun kotlinx.coroutines.test.TestScope.collected(): List<ConnectionIndicator> {
        val seen = mutableListOf<ConnectionIndicator>()
        backgroundScope.launch { useCase(DELAY_MS).collect { seen += it } }
        runCurrent()
        return seen
    }

    @Test
    fun `should show nothing while the socket is authenticated, whatever the system says`() = runTest {
        network.value = NetworkStatus.NO_CONNECTION
        val seen = collected()

        advanceTimeBy(10 * DELAY_MS)

        assertEquals(listOf(ConnectionIndicator.HIDDEN), seen)
    }

    @Test
    fun `should show nothing on a phone whose account moved, since no connection is coming`() = runTest {
        socket.value = false
        superseded.value = true
        val seen = collected()

        advanceTimeBy(10 * DELAY_MS)

        assertEquals(listOf(ConnectionIndicator.HIDDEN), seen)
    }

    @Test
    fun `should not flash the strip for a drop shorter than the delay`() = runTest {
        val seen = collected()

        socket.value = false
        runCurrent()
        advanceTimeBy(DELAY_MS - 1)
        socket.value = true
        runCurrent()
        advanceTimeBy(10 * DELAY_MS)

        assertEquals(listOf(ConnectionIndicator.HIDDEN), seen)
    }

    @Test
    fun `should say Connecting after an unbroken outage while the system reports a network`() = runTest {
        val seen = collected()

        socket.value = false
        runCurrent()
        advanceTimeBy(DELAY_MS - 1)
        assertEquals(listOf(ConnectionIndicator.HIDDEN), seen)
        advanceTimeBy(1)
        runCurrent()

        assertEquals(listOf(ConnectionIndicator.HIDDEN, ConnectionIndicator.CONNECTING), seen)
    }

    @Test
    fun `should say Waiting for network when the system reports none, and drop to Connecting without a second delay`() = runTest {
        network.value = NetworkStatus.NO_CONNECTION
        val seen = collected()

        socket.value = false
        runCurrent()
        advanceTimeBy(DELAY_MS)
        runCurrent()
        assertEquals(ConnectionIndicator.WAITING_FOR_NETWORK, seen.last())

        // The network comes back but the socket does not yet: the wording changes at once
        network.value = NetworkStatus.CONNECTED
        runCurrent()

        assertEquals(
            listOf(ConnectionIndicator.HIDDEN, ConnectionIndicator.WAITING_FOR_NETWORK, ConnectionIndicator.CONNECTING),
            seen,
        )
    }

    @Test
    fun `should hide the strip the moment the socket authenticates`() = runTest {
        val seen = collected()
        socket.value = false
        runCurrent()
        advanceTimeBy(DELAY_MS)
        runCurrent()
        assertEquals(ConnectionIndicator.CONNECTING, seen.last())

        socket.value = true
        runCurrent()

        assertEquals(ConnectionIndicator.HIDDEN, seen.last())
    }

    @Test
    fun `should show nothing without an open session, the socket being down on purpose`() = runTest {
        sessionOpen.value = false
        socket.value = false
        val seen = collected()

        advanceTimeBy(10 * DELAY_MS)

        assertEquals(listOf(ConnectionIndicator.HIDDEN), seen)
    }

    @Test
    fun `should count the delay again for an outage that follows a recovery`() = runTest {
        val seen = collected()
        socket.value = false
        runCurrent()
        advanceTimeBy(DELAY_MS)
        runCurrent()
        socket.value = true
        runCurrent()

        socket.value = false
        runCurrent()
        advanceTimeBy(DELAY_MS - 1)

        assertEquals(ConnectionIndicator.HIDDEN, seen.last())
    }

    @Test
    fun `should show a wait for Tor at once, the notice having waited, and nothing while it is quiet`() = runTest {
        torNotice.value = MainTorNotice.QUIET
        val seen = collected()
        socket.value = false
        runCurrent()
        advanceTimeBy(10 * DELAY_MS)
        assertEquals(listOf(ConnectionIndicator.HIDDEN), seen)

        torNotice.value = MainTorNotice.CONNECTING
        runCurrent()

        assertEquals(listOf(ConnectionIndicator.HIDDEN, ConnectionIndicator.CONNECTING_THROUGH_TOR), seen)
    }

    private data class Reading(
        val socketUp: Boolean,
        val dialling: Boolean,
        val network: NetworkStatus,
        val sessionOpen: Boolean,
        val superseded: Boolean,
        val notice: MainTorNotice?,
        val expected: ConnectionIndicator,
    )

    @Test
    fun `should pick the strip's wording from the socket, the network, the session and the Tor notice`() {
        val connected = NetworkStatus.CONNECTED
        val offline = NetworkStatus.NO_CONNECTION
        val table = listOf(
            Reading(false, true, connected, true, false, null, ConnectionIndicator.CONNECTING),
            Reading(false, true, connected, true, false, MainTorNotice.QUIET, ConnectionIndicator.HIDDEN),
            Reading(false, true, offline, true, false, MainTorNotice.QUIET, ConnectionIndicator.WAITING_FOR_NETWORK),
            Reading(false, true, connected, true, false, MainTorNotice.CONNECTING, ConnectionIndicator.CONNECTING_THROUGH_TOR),
            Reading(false, true, connected, true, false, MainTorNotice.STALLED, ConnectionIndicator.TOR_STALLED),
            Reading(false, true, offline, true, false, MainTorNotice.STALLED, ConnectionIndicator.WAITING_FOR_NETWORK),
            Reading(false, true, offline, true, false, null, ConnectionIndicator.WAITING_FOR_NETWORK),
            Reading(false, false, connected, true, false, null, ConnectionIndicator.HIDDEN),
            Reading(false, false, connected, true, false, MainTorNotice.STALLED, ConnectionIndicator.HIDDEN),
            Reading(false, false, offline, true, false, null, ConnectionIndicator.WAITING_FOR_NETWORK),
            Reading(true, true, connected, true, false, MainTorNotice.CONNECTING, ConnectionIndicator.HIDDEN),
            Reading(false, true, connected, false, false, MainTorNotice.CONNECTING, ConnectionIndicator.HIDDEN),
            Reading(false, true, connected, true, true, MainTorNotice.STALLED, ConnectionIndicator.HIDDEN),
        )

        table.forEach { r ->
            assertEquals(
                r.toString(),
                r.expected,
                ObserveConnectionIndicatorUseCase.indicatorFor(r.socketUp to r.dialling, r.network, r.sessionOpen, r.superseded, r.notice),
            )
        }
    }
}
