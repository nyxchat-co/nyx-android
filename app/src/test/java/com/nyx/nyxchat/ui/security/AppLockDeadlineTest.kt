package com.nyx.nyxchat.ui.security

import androidx.lifecycle.LifecycleOwner
import com.nyx.nyxchat.constants.AppConstants
import com.nyx.nyxchat.domain.attachment.repository.AttachmentTransferRepository
import com.nyx.nyxchat.domain.auth.AppLockCleanup
import com.nyx.nyxchat.domain.auth.AuthenticationStateManager
import com.nyx.nyxchat.domain.auth.DatabaseLock
import com.nyx.nyxchat.domain.auth.EngagedCallHook
import com.nyx.nyxchat.domain.auth.KeyGate
import com.nyx.nyxchat.domain.backup.BackupWorkHold
import com.nyx.nyxchat.domain.model.Result
import com.nyx.nyxchat.domain.notification.usecase.ClearIncomingNotificationsUseCase
import com.nyx.nyxchat.domain.notification.usecase.RequestNotificationPermissionUseCase
import com.nyx.nyxchat.domain.push.usecase.RemovePushRegistrationUseCase
import com.nyx.nyxchat.domain.security.AppLockAlarm
import com.nyx.nyxchat.domain.security.AppLockAlarmHandler
import com.nyx.nyxchat.domain.security.AppLockPolicy
import com.nyx.nyxchat.domain.security.AppLockTimeout
import com.nyx.nyxchat.domain.security.PresenceCheck
import com.nyx.nyxchat.domain.security.usecase.GetAppLockTimeoutUseCase
import com.nyx.nyxchat.domain.usecase.navia.NaviaInitializer
import com.nyx.nyxchat.domain.websocket.usecase.DisconnectWebSocketUseCase
import com.nyx.nyxchat.ui.Destinations
import com.nyx.nyxchat.ui.navigation.NavigationHandler
import com.nyx.nyxchat.util.MainDispatcherRule
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doSuspendableAnswer
import org.mockito.kotlin.inOrder
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.stub
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.whenever
import javax.inject.Provider

/**
 * The app lock at its deadline (`docs/protocols/push.md`, "What a woken app does"), end to end: [AppLockObserver]
 * with a real [AuthenticationStateManager] and [AppLockPolicy], the session's collaborators mocked
 * at their boundaries.
 *
 * The test scheduler stands in for the clock `delay` runs on, which on a device stops in deep
 * sleep, and [elapsedRealtime] for `SystemClock.elapsedRealtime`, which does not. [stalledMs] is
 * the elapsed time the scheduler never saw: deep sleep, or a frozen process whose timer has not
 * run yet.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class AppLockDeadlineTest {
    private companion object {
        /** Any non-zero reading, so no test relies on the clock starting at zero. */
        const val BOOT_MS = 7_200_000L
        const val TIMEOUT_MS = 60_000L
    }

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val naviaInitializer: NaviaInitializer = mock()
    private val databaseLock: DatabaseLock = mock()
    private val disconnectWebSocketUseCase: DisconnectWebSocketUseCase = mock()
    private val requestNotificationPermission: RequestNotificationPermissionUseCase = mock()
    private val clearIncomingNotifications: ClearIncomingNotificationsUseCase = mock()
    private val cleanup: AppLockCleanup = mock()
    private val navigationHandler: NavigationHandler = mock()
    private val getAppLockTimeoutUseCase: GetAppLockTimeoutUseCase = mock()
    private val lifecycleOwner: LifecycleOwner = mock()
    private val engagedCall = object : EngagedCallHook {
        val engaged = MutableStateFlow(false)
        override val isCallEngaged: StateFlow<Boolean> = engaged
    }

    private val keyGate = KeyGate()

    private var stalledMs = 0L

    private val manager = AuthenticationStateManager(
        naviaInitializer = naviaInitializer,
        disconnectWebSocketUseCase = Provider { disconnectWebSocketUseCase },
        removePushRegistration = Provider { mock<RemovePushRegistrationUseCase>() },
        requestNotificationPermission = requestNotificationPermission,
        clearIncomingNotifications = clearIncomingNotifications,
        engagedCallHook = engagedCall,
        appLockCleanups = Provider { setOf(cleanup) },
        attachmentTransfers = Provider { mock<AttachmentTransferRepository>() },
        keyGate = keyGate,
        databaseLock = databaseLock,
        workHold = BackupWorkHold(),
        stayConnected = com.nyx.nyxchat.domain.wake.FakeStayConnectedRepository(),
        chooseInitialLevel = Provider { com.nyx.nyxchat.domain.tor.chosenLevel() },
    )

    /** The system alarm, as the observer asks for it. */
    private class RecordingAlarm : AppLockAlarm {
        val armed = mutableListOf<Long>()
        var cancels = 0

        override fun arm(triggerAtElapsedMs: Long) {
            armed += triggerAtElapsedMs
        }

        override fun cancel() {
            cancels++
        }
    }

    private val alarm = RecordingAlarm()

    // Built after the dispatcher rule has swapped Dispatchers.Main, which its scope runs on.
    private val observer by lazy {
        AppLockObserver(manager, AppLockPolicy(), navigationHandler, getAppLockTimeoutUseCase, alarm, mock<PresenceCheck>()).also {
            it.elapsedRealtimeMs = ::elapsedRealtime
        }
    }

    private fun elapsedRealtime(): Long = BOOT_MS + mainDispatcherRule.testDispatcher.scheduler.currentTime + stalledMs

    @Before
    fun setUp() = runTest {
        whenever(getAppLockTimeoutUseCase()).thenReturn(AppLockTimeout.ONE_MINUTE)
        whenever(disconnectWebSocketUseCase.invoke()).thenReturn(Result.Success(Unit))
        whenever(requestNotificationPermission.invoke(any())).thenReturn(RequestNotificationPermissionUseCase.Result.NotNeeded)
        whenever(naviaInitializer.initializeForAuthenticatedUser()).thenReturn(true)
        whenever(naviaInitializer.isNaviaReady).thenReturn(true)
    }

    @Test
    fun `should lock and then close the session at the deadline while the app is in the background`() = runTest {
        // Given a session left in the background
        signIn()
        observer.onStop(lifecycleOwner)

        // When the app stays away for a millisecond short of the timeout
        advanceTimeBy(TIMEOUT_MS - 1)
        runCurrent()

        // Then nothing has happened yet
        assertFalse(manager.isLocked.value)
        verifyNoInteractions(navigationHandler, cleanup, disconnectWebSocketUseCase)

        // When the deadline passes, the app still in the background
        advanceTimeBy(1)
        runCurrent()

        // Then the lock fired (login screen, cleanups) and the close followed (socket, Navia)
        assertTrue(manager.isLocked.value)
        assertFalse(manager.isAuthenticated.value)
        val order = inOrder(navigationHandler, cleanup, disconnectWebSocketUseCase, naviaInitializer)
        order.verify(navigationHandler).navigateAndClearStack(Destinations.LOGIN)
        order.verify(cleanup).onLocked()
        order.verify(disconnectWebSocketUseCase).invoke()
        order.verify(naviaInitializer).cleanupOnLogout()

        // And the message notifications wait in the shade for the PIN
        verifyNoInteractions(clearIncomingNotifications)
    }

    @Test
    fun `should lock and show the login when the open database turns out damaged, also before the session is on`() = runTest {
        var tellDamaged = {}
        databaseLock.stub { onBlocking { openForSession(any()) } doAnswer { tellDamaged = it.getArgument(0) } }
        val watching = launch { observer.lockWhenChatsAreDamaged() }
        signIn()
        verifyNoInteractions(navigationHandler)

        tellDamaged()
        runCurrent()

        verify(navigationHandler).navigateAndClearStack(Destinations.LOGIN)
        assertFalse(manager.isAuthenticated.value)

        // The next PIN starts without the notice, and finds the damage while it opens
        databaseLock.stub { onBlocking { openForSession(any()) } doAnswer { it.getArgument<() -> Unit>(0)() } }
        keyGate.load(com.nyx.nyxchat.testKeys())
        manager.onLoginSuccess()
        runCurrent()

        verify(navigationHandler, times(2)).navigateAndClearStack(Destinations.LOGIN)
        assertFalse(manager.isAuthenticated.value)
        watching.cancel()
    }

    @Test
    fun `should cancel the deadline when the app returns before it`() = runTest {
        // Given
        signIn()
        observer.onStop(lifecycleOwner)
        advanceTimeBy(TIMEOUT_MS / 2)
        runCurrent()

        // When the app comes back, and then stays in the foreground well past the old deadline
        observer.onStart(lifecycleOwner)
        advanceTimeBy(10 * TIMEOUT_MS)
        runCurrent()

        // Then the session is still open
        assertFalse(manager.isLocked.value)
        assertTrue(manager.isAuthenticated.value)
        assertTrue(observer.isSessionUsable)
        verifyNoInteractions(navigationHandler, cleanup, disconnectWebSocketUseCase)
    }

    @Test
    fun `should count the deadline from the latest trip to the background`() = runTest {
        // Given a short trip away, then a second one
        signIn()
        observer.onStop(lifecycleOwner)
        advanceTimeBy(TIMEOUT_MS / 2)
        runCurrent()
        observer.onStart(lifecycleOwner)
        observer.onStop(lifecycleOwner)

        // When the second trip lasts a millisecond short of the timeout
        advanceTimeBy(TIMEOUT_MS - 1)
        runCurrent()

        // Then the first trip's time did not count
        assertFalse(manager.isLocked.value)

        // And the lock lands at the second trip's deadline
        advanceTimeBy(1)
        runCurrent()
        assertTrue(manager.isLocked.value)
    }

    @Test
    fun `should show the PIN screen when the app returns after the deadline`() = runTest {
        // Given the deadline passed while the app was away
        signIn()
        observer.onStop(lifecycleOwner)
        advanceTimeBy(TIMEOUT_MS)
        runCurrent()

        // When the app comes back
        observer.onStart(lifecycleOwner)
        runCurrent()

        // Then the login screen the lock queued in the background is the one shown, and the
        // foregrounding neither queues another nor locks again
        verify(navigationHandler, times(1)).navigateAndClearStack(Destinations.LOGIN)
        verify(disconnectWebSocketUseCase, times(1)).invoke()
        assertFalse(observer.isSessionUsable)
    }

    @Test
    fun `should still lock at the foregrounding when the timer could not run`() = runTest {
        // Given the deadline passed while the process could not run its timer
        signIn()
        observer.onStop(lifecycleOwner)
        stalledMs += TIMEOUT_MS

        // When the app comes back
        observer.onStart(lifecycleOwner)
        runCurrent()

        // Then the foregrounding locks, as the backstop it was before the timer existed
        verify(navigationHandler, times(1)).navigateAndClearStack(Destinations.LOGIN)
        assertTrue(manager.isLocked.value)
        assertFalse(manager.isAuthenticated.value)
    }

    @Test
    fun `should report the session unusable past the deadline even when the timer did not run`() = runTest {
        // Given a session in the background, inside the timeout
        signIn()
        observer.onStop(lifecycleOwner)
        advanceTimeBy(TIMEOUT_MS / 2)
        runCurrent()
        assertTrue(observer.isSessionUsable)

        // When the deadline passes while the process is frozen, so its timer has not run
        stalledMs += TIMEOUT_MS

        // Then the predicate already says no, before any lock has run
        assertFalse(manager.isLocked.value)
        assertFalse(observer.isSessionUsable)

        // And an entry point's check locks there and then
        assertFalse(observer.checkLockDeadline())
        assertTrue(manager.isLocked.value)
        verify(navigationHandler, times(1)).navigateAndClearStack(Destinations.LOGIN)

        // And the close follows, once, even though the thawed timer reaches the deadline too
        runCurrent()
        assertFalse(manager.isAuthenticated.value)
        verify(disconnectWebSocketUseCase, times(1)).invoke()
        verify(naviaInitializer, times(1)).cleanupOnLogout()
        verify(navigationHandler, times(1)).navigateAndClearStack(any())
    }

    @Test
    fun `should leave the session alone when an entry point checks inside the timeout`() = runTest {
        // Given
        signIn()
        observer.onStop(lifecycleOwner)
        advanceTimeBy(TIMEOUT_MS - 1)
        runCurrent()

        // When / Then
        assertTrue(observer.checkLockDeadline())
        assertFalse(manager.isLocked.value)
        verifyNoInteractions(navigationHandler)
    }

    @Test
    fun `should lock soon after the device wakes from a deep sleep that ran past the deadline`() = runTest {
        // Given ten seconds in the background, then an hour of deep sleep, which delay does not count
        signIn()
        observer.onStop(lifecycleOwner)
        advanceTimeBy(10_000)
        runCurrent()
        stalledMs += 3_600_000

        // When the device has been awake again for one recheck interval
        advanceTimeBy(AppConstants.Security.APP_LOCK_DEADLINE_RECHECK_MS)
        runCurrent()

        // Then the timer has seen the deadline, instead of waiting out the 50 s it had left
        assertTrue(manager.isLocked.value)
        verify(disconnectWebSocketUseCase).invoke()
    }

    @Test
    fun `should lock at the deadline but close only when an engaged call ends`() = runTest {
        // Given a session in the background with a call engaged
        signIn()
        engagedCall.engaged.value = true
        observer.onStop(lifecycleOwner)

        // When the deadline passes
        advanceTimeBy(TIMEOUT_MS)
        runCurrent()

        // Then the lock fired and the session is no longer usable, but the call keeps it open
        assertTrue(manager.isLocked.value)
        assertFalse(observer.isSessionUsable)
        assertTrue(manager.isAuthenticated.value)
        verify(navigationHandler).navigateAndClearStack(Destinations.LOGIN)
        verify(cleanup).onLocked()
        verify(disconnectWebSocketUseCase, never()).invoke()
        verify(naviaInitializer, never()).cleanupOnLogout()

        // When the call leaves the engaged states
        advanceTimeBy(5 * TIMEOUT_MS)
        engagedCall.engaged.value = false
        runCurrent()

        // Then the close runs at once
        assertFalse(manager.isAuthenticated.value)
        verify(disconnectWebSocketUseCase).invoke()
        verify(naviaInitializer).cleanupOnLogout()
    }

    @Test
    fun `should close the session once whatever reaches the deadline`() = runTest {
        // Given the timer locked the session in the background
        signIn()
        observer.onStop(lifecycleOwner)
        advanceTimeBy(TIMEOUT_MS)
        runCurrent()

        // When an entry point checks and then the app comes back
        observer.checkLockDeadline()
        observer.onStart(lifecycleOwner)
        advanceTimeBy(TIMEOUT_MS)
        runCurrent()

        // Then everything ran exactly once
        verify(navigationHandler, times(1)).navigateAndClearStack(any())
        verify(cleanup, times(1)).onLocked()
        verify(disconnectWebSocketUseCase, times(1)).invoke()
        verify(naviaInitializer, times(1)).cleanupOnLogout()
    }

    @Test
    fun `should lock at the deadline of the shortest timeout`() = runTest {
        // Given
        whenever(getAppLockTimeoutUseCase()).thenReturn(AppLockTimeout.THIRTY_SECONDS)
        signIn()
        observer.onStop(lifecycleOwner)

        // When / Then
        advanceTimeBy(AppLockTimeout.THIRTY_SECONDS.millis - 1)
        runCurrent()
        assertFalse(manager.isLocked.value)
        advanceTimeBy(1)
        runCurrent()
        assertTrue(manager.isLocked.value)
    }

    @Test
    fun `should hold the session through the longest timeout until its deadline`() = runTest {
        // Given
        whenever(getAppLockTimeoutUseCase()).thenReturn(AppLockTimeout.FIFTEEN_MINUTES)
        signIn()
        observer.onStop(lifecycleOwner)

        // When / Then
        advanceTimeBy(AppLockTimeout.FIFTEEN_MINUTES.millis - 1)
        runCurrent()
        assertFalse(manager.isLocked.value)
        assertTrue(observer.isSessionUsable)
        advanceTimeBy(1)
        runCurrent()
        assertTrue(manager.isLocked.value)
        assertFalse(observer.isSessionUsable)
    }

    @Test
    fun `should not lock in the background when no session is open`() = runTest {
        // Given onboarding, which opens no session until Terms are accepted
        manager.setSetupCompletedState(false)
        observer.onStop(lifecycleOwner)

        // When
        advanceTimeBy(2 * TIMEOUT_MS)
        runCurrent()

        // Then
        assertFalse(manager.isLocked.value)
        assertFalse(observer.checkLockDeadline())
        verifyNoInteractions(navigationHandler, cleanup, disconnectWebSocketUseCase)
    }

    @Test
    fun `should lock at the socket's deadline check when the timer has not run, and report the session closing`() = runTest {
        // Given a session in the background whose deadline passed while its timer could not run
        signIn()
        observer.onStop(lifecycleOwner)
        stalledMs += TIMEOUT_MS

        // When the socket, redialling on wake or decoding a frame, checks the deadline
        val closing = observer.lockIfDeadlinePassed()

        // Then it locked there and then, once, and the close follows
        assertTrue(closing)
        assertTrue(manager.isLocked.value)
        verify(navigationHandler, times(1)).navigateAndClearStack(Destinations.LOGIN)
        runCurrent()
        assertFalse(manager.isAuthenticated.value)
        verify(disconnectWebSocketUseCase, times(1)).invoke()
        assertTrue(observer.lockIfDeadlinePassed())
        verify(navigationHandler, times(1)).navigateAndClearStack(any())
    }

    @Test
    fun `should let the socket dial at login while Navia is still opening`() = runTest {
        // Given a PIN just entered in the foreground, Navia still initialising
        whenever(naviaInitializer.isNaviaReady).thenReturn(false)
        signIn()

        // When / Then - not usable yet, but not closing either, so the login's dial goes ahead
        assertFalse(observer.isSessionUsable)
        assertFalse(observer.lockIfDeadlinePassed())
        assertFalse(manager.isLocked.value)
    }

    @Test
    fun `should not report the session closing to the socket while an engaged call defers the close`() = runTest {
        // Given a call engaged when the deadline passes in the background
        signIn()
        engagedCall.engaged.value = true
        observer.onStop(lifecycleOwner)
        advanceTimeBy(TIMEOUT_MS)
        runCurrent()

        // When / Then - locked, yet the socket the call holds open is not closing
        assertTrue(manager.isLocked.value)
        assertFalse(observer.lockIfDeadlinePassed())

        // And once the call ends, it is
        engagedCall.engaged.value = false
        assertTrue(observer.lockIfDeadlinePassed())
    }

    @Test
    fun `should report the session usable only while Navia is open`() = runTest {
        // Given
        signIn()

        // When / Then
        assertTrue(observer.isSessionUsable)
        whenever(naviaInitializer.isNaviaReady).thenReturn(false)
        assertFalse(observer.isSessionUsable)
    }

    // the system alarm

    @Test
    fun `should arm the system alarm at the deadline when an open session goes to the background`() = runTest {
        signIn()
        advanceTimeBy(5_000)

        observer.onStop(lifecycleOwner)

        assertEquals(listOf(elapsedRealtime() + TIMEOUT_MS), alarm.armed)
    }

    @Test
    fun `should arm nothing when there is no session to lock`() = runTest {
        // Given a process on the login screen: set up, not signed in
        manager.setSetupCompletedState(true)

        observer.onStop(lifecycleOwner)

        assertTrue(alarm.armed.isEmpty())
    }

    @Test
    fun `should cancel the alarm when the app returns`() = runTest {
        signIn()
        observer.onStop(lifecycleOwner)
        val cancelsBefore = alarm.cancels

        observer.onStart(lifecycleOwner)

        assertEquals(cancelsBefore + 1, alarm.cancels)
    }

    @Test
    fun `should arm at the timeout as it is now, not as it was`() = runTest {
        signIn()
        whenever(getAppLockTimeoutUseCase()).thenReturn(AppLockTimeout.FIFTEEN_MINUTES)

        observer.onStop(lifecycleOwner)

        assertEquals(listOf(elapsedRealtime() + AppLockTimeout.FIFTEEN_MINUTES.millis), alarm.armed)
    }

    @Test
    fun `should lock and close the keys when the alarm wakes a frozen process past the deadline`() = runTest {
        // Given a session in the background, and a process the system froze: its timer never ran
        signIn()
        observer.onStop(lifecycleOwner)
        stalledMs += TIMEOUT_MS
        assertFalse("the keys are still held by the frozen process", keyGate.isCleared)
        val handler = AppLockAlarmHandler(observer, manager)

        // When the system delivers the alarm
        val handled = launch { handler.onAlarm() }
        runCurrent()

        // Then the lock ran and the close followed: the keys are zeroed, the socket and Navia are down
        assertTrue(handled.isCompleted)
        assertTrue(manager.isLocked.value)
        assertFalse(manager.isAuthenticated.value)
        assertTrue(keyGate.isCleared)
        verify(disconnectWebSocketUseCase, times(1)).invoke()
        verify(naviaInitializer, times(1)).cleanupOnLogout()
        verify(navigationHandler, times(1)).navigateAndClearStack(Destinations.LOGIN)
        assertTrue("the alarm that fired is cancelled", alarm.cancels > 0)
    }

    @Test
    fun `should hold the alarm broadcast until the close has dropped the database and Navia, not only the flag`() = runTest {
        // Given a frozen process past its deadline, and a Navia teardown that is still running
        signIn()
        observer.onStop(lifecycleOwner)
        stalledMs += TIMEOUT_MS
        val naviaClosed = CompletableDeferred<Unit>()
        whenever(naviaInitializer.cleanupOnLogout()).doSuspendableAnswer { naviaClosed.await() }
        val handler = AppLockAlarmHandler(observer, manager)

        // When the system delivers the alarm
        val handled = launch { handler.onAlarm() }
        runCurrent()

        // Then the flag is down and the keys are zeroed, yet the broadcast is not finished: the
        // phone could sleep with Navia's store open
        assertFalse(manager.isAuthenticated.value)
        assertTrue(keyGate.isCleared)
        verify(naviaInitializer, times(1)).cleanupOnLogout()
        assertFalse("the alarm waits for the Navia teardown", handled.isCompleted)

        // And it finishes once the teardown has
        naviaClosed.complete(Unit)
        runCurrent()
        assertTrue(handled.isCompleted)
    }

    @Test
    fun `should hold the alarm broadcast until the database is closed`() = runTest {
        signIn()
        observer.onStop(lifecycleOwner)
        stalledMs += TIMEOUT_MS
        val databaseClosed = CompletableDeferred<Unit>()
        whenever(databaseLock.closeForLock()).doSuspendableAnswer { databaseClosed.await() }
        val handler = AppLockAlarmHandler(observer, manager)

        val handled = launch { handler.onAlarm() }
        runCurrent()

        assertFalse(manager.isAuthenticated.value)
        assertFalse("the alarm waits for the database close", handled.isCompleted)
        databaseClosed.complete(Unit)
        runCurrent()
        assertTrue(handled.isCompleted)
    }

    @Test
    fun `should leave an alarm that comes inside the timeout without effect`() = runTest {
        signIn()
        observer.onStop(lifecycleOwner)
        advanceTimeBy(TIMEOUT_MS / 2)
        val handler = AppLockAlarmHandler(observer, manager)

        val handled = launch { handler.onAlarm() }
        runCurrent()

        assertTrue(handled.isCompleted)
        assertFalse(manager.isLocked.value)
        verifyNoInteractions(disconnectWebSocketUseCase)
    }

    @Test
    fun `should do nothing when the alarm reaches a process that was never backgrounded`() = runTest {
        // Given a process the system started for the alarm: no trip to the background, no session
        val handler = AppLockAlarmHandler(observer, manager)

        val handled = launch { handler.onAlarm() }
        runCurrent()

        assertTrue(handled.isCompleted)
        assertFalse(manager.isLocked.value)
        verifyNoInteractions(navigationHandler, disconnectWebSocketUseCase)
    }

    /**
     * Opens a fully authenticated session the way a returning user does, in the foreground, and
     * lets the login's Navia initialise and push token reset finish.
     */
    private suspend fun TestScope.signIn() {
        manager.setSetupCompletedState(true)
        keyGate.load(com.nyx.nyxchat.testKeys())
        manager.onLoginSuccess()
        runCurrent()
        assertTrue(manager.isFullyAuthenticated())
    }
}
