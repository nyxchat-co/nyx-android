package com.nyx.nyxchat.data.websocket

import android.content.Context
import android.content.ContextWrapper
import android.net.ConnectivityManager
import android.util.Log
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.ProcessLifecycleOwner
import com.nyx.nyxchat.domain.auth.AuthenticationStateManager
import com.nyx.nyxchat.util.MainDispatcherRule
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.clearInvocations
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.doThrow
import org.mockito.kotlin.inOrder
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.verifyNoMoreInteractions
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog
import org.robolectric.shadows.ShadowNetwork

/**
 * Unit tests for [WebSocketLivenessMonitor] (`docs/protocols/push.md`).
 *
 * The process lifecycle and ConnectivityManager are not driven here: the observer and callback
 * methods are called directly, as [com.nyx.nyxchat.ui.security.AppLockObserverTest] does. What
 * matters at this level is what reaches [WebSocketManager], and when the monitor resolves it at
 * all. Robolectric provides the [android.net.Network] instances and the NetworkCallback base class.
 *
 * The session comes from [AuthenticationStateManager]'s two flows, which the tests set; the
 * monitor follows them on `Dispatchers.Main`, which [MainDispatcherRule] puts on the test
 * scheduler. A ConnectivityManager mock counts registrations, and Robolectric's own is used where
 * a test needs the platform's bookkeeping.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class WebSocketLivenessMonitorTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val manager: WebSocketManager = mock()

    /** How many times the monitor resolved its [WebSocketManager]. */
    private var resolutions = 0

    private val setupCompleted = MutableStateFlow(true)
    private val authenticated = MutableStateFlow(false)
    private val authStateManager: AuthenticationStateManager = mock {
        on { isSetupCompleted } doReturn setupCompleted
        on { isAuthenticated } doReturn authenticated
    }

    private val owner: LifecycleOwner = mock()
    private val connectivityManager: ConnectivityManager = mock()

    /** Monitors a test started. ProcessLifecycleOwner outlives the test, so they are removed from it. */
    private val started = mutableListOf<WebSocketLivenessMonitor>()

    @After
    fun tearDown() {
        started.forEach { ProcessLifecycleOwner.get().lifecycle.removeObserver(it) }
    }

    private fun monitor(context: Context = contextServing(connectivityManager)) = WebSocketLivenessMonitor(
        context = context,
        webSocketManager = dagger.Lazy {
            resolutions++
            manager
        },
        authStateManager = authStateManager,
    ).also { started += it }

    /** A started monitor with the session open and the app in the foreground, its manager calls so far cleared. */
    private fun TestScope.monitorInSession(context: Context = contextServing(connectivityManager)): WebSocketLivenessMonitor {
        val monitor = monitor(context)
        monitor.start()
        authenticated.value = true
        runCurrent()
        monitor.onStart(owner)
        clearInvocations(manager)
        return monitor
    }

    /** The application context, with [connectivityManager] served as its ConnectivityManager. */
    private fun contextServing(connectivityManager: ConnectivityManager?): Context = object : ContextWrapper(RuntimeEnvironment.getApplication()) {
        override fun getSystemService(name: String): Any? = if (name == Context.CONNECTIVITY_SERVICE) connectivityManager else super.getSystemService(name)
    }

    private fun processObserverCount() = (ProcessLifecycleOwner.get().lifecycle as LifecycleRegistry).observerCount

    private fun monitorWarnings() = ShadowLog.getLogsForTag("WebSocketLivenessMonitor").filter { it.type == Log.WARN }.map { it.msg }

    // no session: no manager, no callback

    @Test
    fun `start with no session observes the process lifecycle, registers no network callback and resolves no manager`() = runTest {
        // Given - the login screen of a returning user
        val observersBefore = processObserverCount()
        val monitor = monitor()

        // When
        monitor.start()
        runCurrent()

        // Then
        assertEquals(observersBefore + 1, processObserverCount())
        verify(connectivityManager, never()).registerDefaultNetworkCallback(any())
        verify(connectivityManager, never()).unregisterNetworkCallback(any<ConnectivityManager.NetworkCallback>())
        assertEquals(0, resolutions)
    }

    @Test
    fun `with no session the process hooks and the network callbacks never resolve the manager`() = runTest {
        // Given
        val monitor = monitor()
        monitor.start()
        runCurrent()
        val network = ShadowNetwork.newInstance(101)

        // When - the app comes and goes, and the network changes, before any PIN
        monitor.onStart(owner)
        monitor.onStop(owner)
        monitor.onStart(owner)
        monitor.defaultNetworkCallback.onAvailable(network)
        monitor.defaultNetworkCallback.onBlockedStatusChanged(network, true)
        monitor.defaultNetworkCallback.onLost(network)

        // Then - the manager, and the database and Navia behind it, were never built
        assertEquals(0, resolutions)
        verifyNoInteractions(manager)
    }

    @Test
    fun `with setup not completed an authenticated flag alone opens no session`() = runTest {
        // Given
        setupCompleted.value = false
        val monitor = monitor()
        monitor.start()

        // When
        authenticated.value = true
        runCurrent()
        monitor.onStart(owner)

        // Then
        verify(connectivityManager, never()).registerDefaultNetworkCallback(any())
        assertEquals(0, resolutions)
    }

    // registration follows the session

    @Test
    fun `opening the session registers the default-network callback`() = runTest {
        // Given - Robolectric's ConnectivityManager, which keeps the registered callbacks
        val context = RuntimeEnvironment.getApplication()
        val monitor = monitor(context)
        monitor.start()
        runCurrent()

        // When
        authenticated.value = true
        runCurrent()

        // Then
        val platform = context.getSystemService(ConnectivityManager::class.java)
        assertEquals(setOf(monitor.defaultNetworkCallback), shadowOf(platform).networkCallbacks)
    }

    @Test
    fun `closing the session unregisters the callback, and each new session registers it again`() = runTest {
        // Given
        val monitor = monitor()
        monitor.start()
        runCurrent()

        // When - two sessions, each closed by a lock
        authenticated.value = true
        runCurrent()
        authenticated.value = false
        runCurrent()
        authenticated.value = true
        runCurrent()
        authenticated.value = false
        runCurrent()

        // Then
        verify(connectivityManager, times(2)).registerDefaultNetworkCallback(monitor.defaultNetworkCallback)
        verify(connectivityManager, times(2)).unregisterNetworkCallback(monitor.defaultNetworkCallback)
    }

    @Test
    fun `start registers nothing twice however often it is called`() = runTest {
        // Given
        val monitor = monitor()

        // When
        monitor.start()
        monitor.start()
        authenticated.value = true
        runCurrent()

        // Then
        verify(connectivityManager, times(1)).registerDefaultNetworkCallback(monitor.defaultNetworkCallback)
    }

    @Test
    fun `a refused registration is tolerated, nothing is unregistered at the close, and the foreground check still works`() = runTest {
        // Given - registration throws, as without ACCESS_NETWORK_STATE or past the per-app limit
        doThrow(SecurityException("ACCESS_NETWORK_STATE missing"))
            .whenever(connectivityManager).registerDefaultNetworkCallback(any())
        doThrow(IllegalArgumentException("NetworkCallback was not registered"))
            .whenever(connectivityManager).unregisterNetworkCallback(any<ConnectivityManager.NetworkCallback>())
        val monitor = monitor()
        monitor.start()

        // When
        authenticated.value = true
        runCurrent()

        // Then - the failure is logged by type, and the foreground check still works
        assertTrue(monitorWarnings().any { "SecurityException" in it })
        monitor.onStart(owner)
        verify(manager).checkLiveness(anyOrNull())

        // When - the session closes
        authenticated.value = false
        runCurrent()

        // Then - nothing was registered, so nothing is unregistered
        verify(connectivityManager, never()).unregisterNetworkCallback(any<ConnectivityManager.NetworkCallback>())
    }

    @Test
    fun `a missing ConnectivityManager is tolerated`() = runTest {
        // Given
        val monitor = monitor(contextServing(null))
        monitor.start()

        // When
        authenticated.value = true
        runCurrent()

        // Then
        assertTrue(monitorWarnings().any { "No ConnectivityManager" in it })
        monitor.onStart(owner)
        verify(manager).checkLiveness(anyOrNull())
    }

    @Test
    fun `closing the session forgets the network state, so the next session starts from what the platform reports`() = runTest {
        // Given - network 101 reported in the foreground, then lost in the background
        val monitor = monitorInSession()
        val network = ShadowNetwork.newInstance(101)
        monitor.defaultNetworkCallback.onAvailable(network)
        monitor.onStop(owner)
        monitor.defaultNetworkCallback.onLost(network)

        // When - the lock closes the session, a late callback arrives, and the next PIN opens one
        authenticated.value = false
        runCurrent()
        monitor.defaultNetworkCallback.onAvailable(ShadowNetwork.newInstance(102))
        authenticated.value = true
        runCurrent()
        clearInvocations(manager)
        monitor.onStart(owner)

        // Then - no loss from the old session and nothing from the closed one is replayed
        verify(manager).checkLiveness(anyOrNull())
        verifyNoMoreInteractions(manager)
    }

    // the foreground check

    @Test
    fun `onStart before any onStop in this process asks for a check with no background time`() = runTest {
        // Given - a clock that would give any stop a measurable absence
        val monitor = monitor()
        monitor.elapsedRealtimeMs = { 1_000_000L }
        monitor.start()
        authenticated.value = true
        runCurrent()

        // When - the process comes to the foreground for the first time
        monitor.onStart(owner)

        // Then - the absence is unknown, which the manager treats as long enough to probe
        verify(manager).checkLiveness(null)
    }

    @Test
    fun `onStart passes how long the app was in the background`() = runTest {
        // Given - the app left the foreground at 1 000 s on the monotonic clock
        var now = 1_000_000L
        val monitor = monitorInSession()
        monitor.elapsedRealtimeMs = { now }
        monitor.onStop(owner)

        // When - it comes back 10 s later
        now += 10_000L
        monitor.onStart(owner)

        // Then
        verify(manager).checkLiveness(10_000L)
    }

    // reports in the foreground

    @Test
    fun `a new default network is reported by its handle`() = runTest {
        // Given
        val monitor = monitorInSession()
        val network = ShadowNetwork.newInstance(101)

        // When
        monitor.defaultNetworkCallback.onAvailable(network)

        // Then
        verify(manager).onDefaultNetworkChanged(network.networkHandle)
    }

    @Test
    fun `losing a network that is not the current default reports nothing`() = runTest {
        // Given - a handover: network 102 became the default while 101 was still up
        val monitor = monitorInSession()
        val previous = ShadowNetwork.newInstance(101)
        val current = ShadowNetwork.newInstance(102)
        monitor.defaultNetworkCallback.onAvailable(previous)
        monitor.defaultNetworkCallback.onAvailable(current)

        // When - the previous network goes away
        monitor.defaultNetworkCallback.onLost(previous)

        // Then - only the two defaults were reported, and no loss
        verify(manager).onDefaultNetworkChanged(previous.networkHandle)
        verify(manager).onDefaultNetworkChanged(current.networkHandle)
        verify(manager, never()).onDefaultNetworkChanged(null)
        verifyNoMoreInteractions(manager)
    }

    @Test
    fun `losing the current default reports null`() = runTest {
        // Given
        val monitor = monitorInSession()
        val network = ShadowNetwork.newInstance(101)
        monitor.defaultNetworkCallback.onAvailable(network)

        // When
        monitor.defaultNetworkCallback.onLost(network)

        // Then
        inOrder(manager) {
            verify(manager).onDefaultNetworkChanged(network.networkHandle)
            verify(manager).onDefaultNetworkChanged(null)
        }
    }

    @Test
    fun `the blocked status of the current default is reported as it starts and ends`() = runTest {
        // Given - the default network, reported with the status that follows every onAvailable
        val monitor = monitorInSession()
        val network = ShadowNetwork.newInstance(101)
        monitor.defaultNetworkCallback.onAvailable(network)
        monitor.defaultNetworkCallback.onBlockedStatusChanged(network, false)

        // When - the system blocks the app's traffic, and lifts the block again
        monitor.defaultNetworkCallback.onBlockedStatusChanged(network, true)
        monitor.defaultNetworkCallback.onBlockedStatusChanged(network, false)

        // Then
        inOrder(manager) {
            verify(manager).onDefaultNetworkChanged(network.networkHandle)
            verify(manager).onDefaultNetworkBlockedChanged(false)
            verify(manager).onDefaultNetworkBlockedChanged(true)
            verify(manager).onDefaultNetworkBlockedChanged(false)
        }
    }

    @Test
    fun `the blocked status of a network that is not the current default reports nothing`() = runTest {
        // Given - a handover: network 102 became the default while 101 was still up
        val monitor = monitorInSession()
        val previous = ShadowNetwork.newInstance(101)
        val current = ShadowNetwork.newInstance(102)
        monitor.defaultNetworkCallback.onAvailable(previous)
        monitor.defaultNetworkCallback.onAvailable(current)

        // When - a status for the previous network arrives late
        monitor.defaultNetworkCallback.onBlockedStatusChanged(previous, true)

        // Then - only the two defaults were reported
        verify(manager).onDefaultNetworkChanged(previous.networkHandle)
        verify(manager).onDefaultNetworkChanged(current.networkHandle)
        verify(manager, never()).onDefaultNetworkBlockedChanged(any())
        verifyNoMoreInteractions(manager)
    }

    @Test
    @Config(sdk = [30])
    fun `the blocked status is not passed on below API 31, which does not report every unblock`() = runTest {
        // Given - API 29 and 30 report an always-on VPN's lockdown as a block, but not its end
        val monitor = monitorInSession()
        val network = ShadowNetwork.newInstance(101)
        monitor.defaultNetworkCallback.onAvailable(network)

        // When
        monitor.defaultNetworkCallback.onBlockedStatusChanged(network, true)

        // Then - the dial loop keeps its backoff instead of pausing on a block it may never see end
        verify(manager).onDefaultNetworkChanged(network.networkHandle)
        verify(manager, never()).onDefaultNetworkBlockedChanged(any())
    }

    @Test
    fun `a blocked status after the default was lost reports nothing`() = runTest {
        // Given
        val monitor = monitorInSession()
        val network = ShadowNetwork.newInstance(101)
        monitor.defaultNetworkCallback.onAvailable(network)
        monitor.defaultNetworkCallback.onLost(network)

        // When
        monitor.defaultNetworkCallback.onBlockedStatusChanged(network, true)

        // Then
        verify(manager, never()).onDefaultNetworkBlockedChanged(any())
    }

    // the background (R6)

    @Test
    fun `in the background the network callbacks reach the manager with nothing`() = runTest {
        // Given - a session left in the background
        val monitor = monitorInSession()
        val first = ShadowNetwork.newInstance(101)
        monitor.defaultNetworkCallback.onAvailable(first)
        monitor.onStop(owner)
        clearInvocations(manager)

        // When - the network changes, is blocked and is lost while the app is away
        val second = ShadowNetwork.newInstance(102)
        monitor.defaultNetworkCallback.onAvailable(second)
        monitor.defaultNetworkCallback.onBlockedStatusChanged(second, true)
        monitor.defaultNetworkCallback.onLost(second)

        // Then - nothing that could start a dial
        verifyNoInteractions(manager)
    }

    @Test
    fun `at the next onStart the latest network and blocked status are replayed, and then the connection is checked`() = runTest {
        // Given - network 101 known in the foreground; in the background 102 took over and the
        // system blocked the app's traffic on it
        val monitor = monitorInSession()
        monitor.defaultNetworkCallback.onAvailable(ShadowNetwork.newInstance(101))
        monitor.onStop(owner)
        val second = ShadowNetwork.newInstance(102)
        monitor.defaultNetworkCallback.onAvailable(second)
        monitor.defaultNetworkCallback.onBlockedStatusChanged(second, true)
        clearInvocations(manager)

        // When
        monitor.onStart(owner)

        // Then - the manager's dial-pause state is current before the check dials
        inOrder(manager) {
            verify(manager).onDefaultNetworkChanged(second.networkHandle)
            verify(manager).onDefaultNetworkBlockedChanged(true)
            verify(manager).checkLiveness(anyOrNull())
        }
        verifyNoMoreInteractions(manager)
    }

    @Test
    fun `a network lost in the foreground and regained in the background is reported at onStart`() = runTest {
        // Given - the loss reached the manager, which paused its dial loop
        val monitor = monitorInSession()
        val first = ShadowNetwork.newInstance(101)
        monitor.defaultNetworkCallback.onAvailable(first)
        monitor.defaultNetworkCallback.onLost(first)
        verify(manager).onDefaultNetworkChanged(null)
        monitor.onStop(owner)
        val second = ShadowNetwork.newInstance(102)
        monitor.defaultNetworkCallback.onAvailable(second)
        clearInvocations(manager)

        // When
        monitor.onStart(owner)

        // Then - without this report the foreground dial would stay paused
        inOrder(manager) {
            verify(manager).onDefaultNetworkChanged(second.networkHandle)
            verify(manager).checkLiveness(anyOrNull())
        }
        verifyNoMoreInteractions(manager)
    }

    @Test
    fun `a loss in the background is replayed as a loss, with no blocked status of the network lost`() = runTest {
        // Given
        val monitor = monitorInSession()
        val network = ShadowNetwork.newInstance(101)
        monitor.defaultNetworkCallback.onAvailable(network)
        monitor.onStop(owner)
        monitor.defaultNetworkCallback.onBlockedStatusChanged(network, true)
        monitor.defaultNetworkCallback.onLost(network)
        clearInvocations(manager)

        // When
        monitor.onStart(owner)

        // Then
        inOrder(manager) {
            verify(manager).onDefaultNetworkChanged(null)
            verify(manager).checkLiveness(anyOrNull())
        }
        verifyNoMoreInteractions(manager)
    }

    @Test
    fun `onStart replays nothing when nothing changed in the background`() = runTest {
        // Given
        val monitor = monitorInSession()
        monitor.defaultNetworkCallback.onAvailable(ShadowNetwork.newInstance(101))
        monitor.onStop(owner)
        clearInvocations(manager)

        // When
        monitor.onStart(owner)

        // Then
        verify(manager).checkLiveness(anyOrNull())
        verifyNoMoreInteractions(manager)
    }

    @Test
    fun `back in the foreground the callbacks report at once again`() = runTest {
        // Given - a spell in the background
        val monitor = monitorInSession()
        monitor.onStop(owner)
        monitor.onStart(owner)
        clearInvocations(manager)
        val network = ShadowNetwork.newInstance(101)

        // When
        monitor.defaultNetworkCallback.onAvailable(network)

        // Then
        verify(manager).onDefaultNetworkChanged(network.networkHandle)
    }
}
