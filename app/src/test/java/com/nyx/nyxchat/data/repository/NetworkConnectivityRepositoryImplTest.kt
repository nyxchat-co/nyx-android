package com.nyx.nyxchat.data.repository

import android.content.Context
import android.content.ContextWrapper
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.ProcessLifecycleOwner
import com.nyx.nyxchat.data.directory.MediatorOriginConfig
import com.nyx.nyxchat.data.network.MediatorHealthProbe
import com.nyx.nyxchat.data.tor.routeStore
import com.nyx.nyxchat.domain.model.NetworkStatus
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowNetwork
import org.robolectric.shadows.ShadowNetworkCapabilities

/**
 * Unit tests for [NetworkConnectivityRepositoryImpl]: a network the system blocks for this app in
 * the background is not "no internet", a block that holds in the foreground past the grace is, and
 * the status is derived again as the process returns to the foreground.
 *
 * The ConnectivityManager is a stub whose active network each test sets, as the system reports it
 * to this app: null while the default network is blocked for it. The network callback and the
 * process lifecycle observer are called directly, as [com.nyx.nyxchat.data.websocket.WebSocketLivenessMonitorTest]
 * does, and every test that depends on the process state sets it through the observer. Every
 * network here is validated, so no check falls back to the HTTP reachability test.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class NetworkConnectivityRepositoryImplTest {

    private val connectivityManager: ConnectivityManager = mock()
    private val wifi: Network = ShadowNetwork.newInstance(101)
    private val vpn: Network = ShadowNetwork.newInstance(102)

    /** Repositories a test built. ProcessLifecycleOwner outlives the test, so their observers are removed from it. */
    private val built = mutableListOf<NetworkConnectivityRepositoryImpl>()

    @After
    fun tearDown() {
        built.forEach { ProcessLifecycleOwner.get().lifecycle.removeObserver(it.processLifecycleObserver) }
    }

    private fun TestScope.repository(): NetworkConnectivityRepositoryImpl {
        val context = object : ContextWrapper(RuntimeEnvironment.getApplication()) {
            override fun getSystemService(name: String): Any? = if (name == Context.CONNECTIVITY_SERVICE) connectivityManager else super.getSystemService(name)
        }
        return NetworkConnectivityRepositoryImpl(context, StandardTestDispatcher(testScheduler), MediatorHealthProbe(dagger.Lazy { OkHttpClient() }, MediatorOriginConfig(null), routeStore())).also { built += it }
    }

    private fun validatedWifi(): NetworkCapabilities = ShadowNetworkCapabilities.newInstance().also {
        shadowOf(it).addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
        shadowOf(it).addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        shadowOf(it).addCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
    }

    /**
     * A validated VPN that runs over Wi-Fi. The platform lists the transports of the networks a
     * VPN runs over among the VPN's own, next to TRANSPORT_VPN.
     */
    private fun validatedVpn(): NetworkCapabilities = ShadowNetworkCapabilities.newInstance().also {
        shadowOf(it).addTransportType(NetworkCapabilities.TRANSPORT_VPN)
        shadowOf(it).addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
        shadowOf(it).addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        shadowOf(it).addCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
    }

    /** From now on the system reports validated Wi-Fi as this app's active network. */
    private fun online() {
        whenever(connectivityManager.activeNetwork).thenReturn(wifi)
        whenever(connectivityManager.getNetworkCapabilities(wifi)).thenReturn(validatedWifi())
    }

    /** From now on the system reports a validated VPN over Wi-Fi as this app's active network. */
    private fun onlineThroughVpn() {
        whenever(connectivityManager.activeNetwork).thenReturn(vpn)
        whenever(connectivityManager.getNetworkCapabilities(vpn)).thenReturn(validatedVpn())
    }

    /** From now on the system reports no active network to this app: offline, or the default network blocked for it. */
    private fun noActiveNetwork() {
        whenever(connectivityManager.activeNetwork).thenReturn(null)
    }

    private fun NetworkConnectivityRepositoryImpl.assertStatus(expected: NetworkStatus) {
        assertEquals(expected, networkStatus.value)
        assertEquals(expected == NetworkStatus.CONNECTED, isConnected.value)
    }

    private fun processObserverCount() = (ProcessLifecycleOwner.get().lifecycle as LifecycleRegistry).observerCount

    /** The process returns to the foreground. */
    private fun NetworkConnectivityRepositoryImpl.foreground() = processLifecycleObserver.onStart(mock<LifecycleOwner>())

    /** The process leaves the foreground. */
    private fun NetworkConnectivityRepositoryImpl.background() = processLifecycleObserver.onStop(mock<LifecycleOwner>())

    /** Every status the repository reports from now on, the current one first. */
    private fun TestScope.recordStatuses(repository: NetworkConnectivityRepositoryImpl): List<NetworkStatus> {
        val statuses = mutableListOf<NetworkStatus>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { repository.networkStatus.collect { statuses += it } }
        return statuses
    }

    @Test
    fun `the repository observes the process lifecycle`() = runTest {
        // Given
        online()
        val observersBefore = processObserverCount()

        // When - built on the main thread, as Robolectric runs the test
        repository()

        // Then
        assertEquals(observersBefore + 1, processObserverCount())
    }

    @Test
    fun `a check while the system blocks the backgrounded app leaves the status instead of reporting no connection`() = runTest {
        // Given - online on validated Wi-Fi, and the app in the background
        online()
        val repository = repository()
        repository.background()
        advanceUntilIdle()
        repository.assertStatus(NetworkStatus.CONNECTED)

        // When - API 37 blocks the backgrounded app: its active network reads null from now on,
        // and a capability change of the network checks the status again
        noActiveNetwork()
        repository.networkCallback.onBlockedStatusChanged(wifi, true)
        repository.networkCallback.onCapabilitiesChanged(wifi, validatedWifi())
        advanceUntilIdle()

        // Then - the device is online, only not for this app right now
        repository.assertStatus(NetworkStatus.CONNECTED)
    }

    @Test
    fun `losing a network that was blocked for the app reports no connection`() = runTest {
        // Given - online, then blocked in the background
        online()
        val repository = repository()
        repository.background()
        advanceUntilIdle()
        noActiveNetwork()
        repository.networkCallback.onBlockedStatusChanged(wifi, true)
        advanceUntilIdle()
        repository.assertStatus(NetworkStatus.CONNECTED)

        // When - the network itself goes away
        repository.networkCallback.onLost(wifi)
        advanceUntilIdle()

        // Then
        repository.assertStatus(NetworkStatus.NO_CONNECTION)
    }

    @Test
    fun `no active network with nothing blocked still reports no connection`() = runTest {
        // Given
        noActiveNetwork()

        // When
        val repository = repository()
        advanceUntilIdle()

        // Then
        repository.assertStatus(NetworkStatus.NO_CONNECTION)
    }

    @Test
    fun `the return to the foreground derives the status at once`() = runTest {
        // Given - a status of no connection, derived while the app was away, and a network that
        // has become usable since without a callback that checks again
        noActiveNetwork()
        val repository = repository()
        advanceUntilIdle()
        repository.assertStatus(NetworkStatus.NO_CONNECTION)
        online()

        // When - the process returns to the foreground
        val returnedAt = testScheduler.currentTime
        repository.foreground()
        runCurrent()

        // Then - the banner's status is right with no debounce
        assertEquals(returnedAt, testScheduler.currentTime)
        repository.assertStatus(NetworkStatus.CONNECTED)
    }

    @Test
    fun `a status of no connection derived just before the block is corrected when the block lifts`() = runTest {
        // Given - a check that ran in the background as the block started, before its report
        // arrived, derived no connection; the report then came, and the check it asked for left
        // that status alone
        noActiveNetwork()
        val repository = repository()
        repository.background()
        advanceUntilIdle()
        repository.networkCallback.onBlockedStatusChanged(wifi, true)
        advanceUntilIdle()
        repository.assertStatus(NetworkStatus.NO_CONNECTION)

        // When - the process returns to the foreground a moment before the block lifts
        repository.foreground()
        runCurrent()

        // Then - still blocked, and within the grace, so the status is left alone
        repository.assertStatus(NetworkStatus.NO_CONNECTION)

        // When - the block lifts
        online()
        repository.networkCallback.onBlockedStatusChanged(wifi, false)
        advanceUntilIdle()

        // Then
        repository.assertStatus(NetworkStatus.CONNECTED)
    }

    @Test
    fun `a block that holds in the foreground reports no connection once the grace ends`() = runTest {
        // Given - online and in the foreground
        online()
        val repository = repository()
        repository.foreground()
        advanceUntilIdle()
        repository.assertStatus(NetworkStatus.CONNECTED)

        // When - the system blocks the app while the user looks on, as an always-on VPN that is
        // down with connections without VPN blocked does, and the block holds
        noActiveNetwork()
        repository.networkCallback.onBlockedStatusChanged(wifi, true)

        // Then - through the 1 s debounce and the 3 s grace the status is left alone
        advanceTimeBy(3_999)
        runCurrent()
        repository.assertStatus(NetworkStatus.CONNECTED)

        // ...and once the grace ends the banner's status is no connection
        advanceTimeBy(2)
        runCurrent()
        repository.assertStatus(NetworkStatus.NO_CONNECTION)
    }

    @Test
    fun `a block that holds in the foreground reports no connection once the grace ends however often the networks report`() = runTest {
        // Given - online and in the foreground, with every status change recorded with its time
        online()
        val repository = repository()
        repository.foreground()
        advanceUntilIdle()
        repository.assertStatus(NetworkStatus.CONNECTED)
        val changes = mutableListOf<Pair<Long, NetworkStatus>>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            repository.networkStatus.collect { changes += testScheduler.currentTime to it }
        }

        // When - the system blocks the app and the block holds, while Wi-Fi reports a capability
        // change every 2 s for 20 s, as its RSSI and link-bandwidth updates do with the screen on
        noActiveNetwork()
        val blockedAt = testScheduler.currentTime
        repository.networkCallback.onBlockedStatusChanged(wifi, true)
        repeat(10) {
            advanceTimeBy(2_000)
            runCurrent()
            repository.networkCallback.onCapabilitiesChanged(wifi, validatedWifi())
        }
        advanceUntilIdle()

        // Then - the reports did not restart the grace: the status changed once, to no connection,
        // after the 1 s debounce and the 3 s grace, and stayed there
        assertEquals(
            listOf(blockedAt to NetworkStatus.CONNECTED, blockedAt + 4_000 to NetworkStatus.NO_CONNECTION),
            changes,
        )
        repository.assertStatus(NetworkStatus.NO_CONNECTION)
    }

    @Test
    fun `the return to the foreground while a block holds reports no connection once the grace ends`() = runTest {
        // Given - online, then blocked while in the background, which leaves the status alone
        online()
        val repository = repository()
        repository.background()
        advanceUntilIdle()
        noActiveNetwork()
        repository.networkCallback.onBlockedStatusChanged(wifi, true)
        advanceUntilIdle()
        repository.assertStatus(NetworkStatus.CONNECTED)

        // When - the process returns to the foreground and the block does not lift
        repository.foreground()

        // Then - within the 3 s grace the status is left alone
        advanceTimeBy(2_999)
        runCurrent()
        repository.assertStatus(NetworkStatus.CONNECTED)

        // ...and after it the status is no connection
        advanceUntilIdle()
        repository.assertStatus(NetworkStatus.NO_CONNECTION)
    }

    @Test
    fun `a block that lifts within the grace after the return to the foreground never reports no connection`() = runTest {
        // Given - online, then blocked while in the background, as API 37 does a few seconds after
        // the app leaves the foreground
        online()
        val repository = repository()
        repository.background()
        advanceUntilIdle()
        noActiveNetwork()
        repository.networkCallback.onBlockedStatusChanged(wifi, true)
        advanceUntilIdle()
        val statuses = recordStatuses(repository)

        // When - the process returns to the foreground, and the block lifts a second later
        repository.foreground()
        advanceTimeBy(1_000)
        runCurrent()
        online()
        repository.networkCallback.onBlockedStatusChanged(wifi, false)
        advanceUntilIdle()

        // Then - the banner never showed
        assertFalse(NetworkStatus.NO_CONNECTION in statuses)
        repository.assertStatus(NetworkStatus.CONNECTED)
    }

    @Test
    fun `a block that holds when the app leaves the foreground within the grace leaves the status`() = runTest {
        // Given - online and in the foreground, and then blocked
        online()
        val repository = repository()
        repository.foreground()
        advanceUntilIdle()
        noActiveNetwork()
        repository.networkCallback.onBlockedStatusChanged(wifi, true)
        advanceTimeBy(2_000)
        runCurrent()

        // When - the process leaves the foreground before the grace ends
        repository.background()
        advanceUntilIdle()

        // Then - the block is now the backgrounded app's, which is not what the banner is about
        repository.assertStatus(NetworkStatus.CONNECTED)
    }

    @Test
    fun `the network callback hears VPN networks as well as the others with internet`() = runTest {
        // Given
        online()

        // When
        repository()

        // Then - the listen asks for internet only; a default request would also ask for NOT_VPN
        // and hide the VPN, and with it the report that an always-on VPN is back
        val requests = argumentCaptor<NetworkRequest>()
        verify(connectivityManager).registerNetworkCallback(requests.capture(), any<ConnectivityManager.NetworkCallback>())
        assertTrue(requests.firstValue.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET))
        assertFalse(requests.firstValue.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN))
    }

    @Test
    fun `an always-on VPN in lockdown coming back clears no connection once the debounce ends`() = runTest {
        // Given - in the foreground with an always-on VPN in lockdown that is down: the system
        // blocks the app on Wi-Fi, so the app has no active network, and the block holds past the
        // grace, which reports no connection
        noActiveNetwork()
        val repository = repository()
        repository.foreground()
        repository.networkCallback.onAvailable(wifi)
        repository.networkCallback.onBlockedStatusChanged(wifi, true)
        advanceUntilIdle()
        repository.assertStatus(NetworkStatus.NO_CONNECTION)

        // When - the VPN comes back as the app's validated active network. Wi-Fi stays blocked
        // for the app under lockdown, so the VPN's own onAvailable is the only report
        onlineThroughVpn()
        repository.networkCallback.onAvailable(vpn)

        // Then - within the 1 s debounce the status is left as it was
        advanceTimeBy(999)
        runCurrent()
        repository.assertStatus(NetworkStatus.NO_CONNECTION)

        // ...and once it ends the banner's status is connected, with Wi-Fi's block still in place
        advanceTimeBy(2)
        runCurrent()
        repository.assertStatus(NetworkStatus.CONNECTED)
    }

    @Test
    fun `losing the VPN of an always-on VPN in lockdown in the foreground reports no connection once the grace ends`() = runTest {
        // Given - in the foreground on the VPN, with the app blocked on the Wi-Fi it runs over and
        // the VPN reported unblocked, as the platform reports each network after its onAvailable
        onlineThroughVpn()
        val repository = repository()
        repository.foreground()
        repository.networkCallback.onAvailable(wifi)
        repository.networkCallback.onBlockedStatusChanged(wifi, true)
        repository.networkCallback.onAvailable(vpn)
        repository.networkCallback.onBlockedStatusChanged(vpn, false)
        advanceUntilIdle()
        repository.assertStatus(NetworkStatus.CONNECTED)

        // When - the VPN goes down and lockdown leaves the app no active network
        noActiveNetwork()
        repository.networkCallback.onLost(vpn)

        // Then - through the 1 s debounce and the 3 s grace the status is left alone
        advanceTimeBy(3_999)
        runCurrent()
        repository.assertStatus(NetworkStatus.CONNECTED)

        // ...and once the grace ends the banner's status is no connection
        advanceTimeBy(2)
        runCurrent()
        repository.assertStatus(NetworkStatus.NO_CONNECTION)
    }
}
