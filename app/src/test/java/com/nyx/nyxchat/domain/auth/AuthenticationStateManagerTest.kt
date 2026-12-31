package com.nyx.nyxchat.domain.auth

import android.util.Log
import androidx.sqlite.db.SupportSQLiteOpenHelper
import com.nyx.nyxchat.constants.AppConstants
import com.nyx.nyxchat.data.crypto.SessionOpenHelper
import com.nyx.nyxchat.data.crypto.SessionOpenHelperFactory
import com.nyx.nyxchat.data.local.database.AppDatabase
import com.nyx.nyxchat.domain.attachment.repository.AttachmentTransferRepository
import com.nyx.nyxchat.domain.backup.BackupWorkHold
import com.nyx.nyxchat.domain.model.AppError
import com.nyx.nyxchat.domain.model.Result
import com.nyx.nyxchat.domain.notification.model.NotificationKind
import com.nyx.nyxchat.domain.notification.usecase.ClearIncomingNotificationsUseCase
import com.nyx.nyxchat.domain.notification.usecase.RequestNotificationPermissionUseCase
import com.nyx.nyxchat.domain.push.usecase.RemovePushRegistrationUseCase
import com.nyx.nyxchat.domain.tor.model.PrivacyLevel
import com.nyx.nyxchat.domain.tor.usecase.ChooseInitialPrivacyLevelUseCase
import com.nyx.nyxchat.domain.tor.usecase.ObserveStandardOfferUseCase
import com.nyx.nyxchat.domain.tor.usecase.ObserveStandardReturnUseCase
import com.nyx.nyxchat.domain.usecase.navia.NaviaInitializer
import com.nyx.nyxchat.domain.websocket.usecase.DisconnectWebSocketUseCase
import com.nyx.nyxchat.testKeys
import com.nyx.nyxchat.util.MainDispatcherRule
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.clearInvocations
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.doSuspendableAnswer
import org.mockito.kotlin.doThrow
import org.mockito.kotlin.inOrder
import org.mockito.kotlin.mock
import org.mockito.kotlin.mockingDetails
import org.mockito.kotlin.never
import org.mockito.kotlin.stub
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.verifyNoMoreInteractions
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog
import javax.inject.Provider

/**
 * Pins the two halves of the app lock in [AuthenticationStateManager] (`docs/protocols/push.md`, "What a woken app does"),
 * the teardown order of the close, where the notification permission request runs, where the
 * push registration is taken away, and which session end takes the message notifications out of
 * the shade.
 *
 * - [AuthenticationStateManager.onLocked] marks the session locked at once and starts the
 *   [AppLockCleanup] set; the close follows at once, without waiting for the cleanups, or, while a
 *   call is engaged ([EngagedCallHook]), the moment it ends.
 * - A PIN opens the session even when its caller is cancelled while the close holds the start up.
 * - The close turns `isAuthenticated` false, cancels a login's pending Navia initialise, takes the
 *   mediator socket down, waits a bounded time for the inbound message in its handlers, and only
 *   then closes Navia. The socket path (a dial, an ACK pack) opens Navia lazily, and so does an
 *   initialise that runs after the close, so either one still alive after the close could reopen
 *   Navia behind the login screen; a handler cut off by the close would leave its message
 *   incomplete for good.
 * - The notification permission request runs when Home shows and at no PIN. No PIN asks Firebase for a token: the push registrar does, on a connection whose
 *   session lists `push/1`.
 * - A logout takes the push registration away while the socket is still up; the lock leaves it.
 * - A logout takes the message notifications out of the shade; the lock, its cleanups and its
 *   close leave them there.
 * - The attachment file sweep is asked for at every PIN and nowhere before one, runs without
 *   holding up the session start, and is cancelled by the lock.
 *
 * The suspend functions are called directly. `Dispatchers.Main`, which the manager launches its
 * Navia initialise and its lock teardown on, is swapped for the test scheduler, so a test decides
 * when those launches run. Robolectric records the log lines.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class AuthenticationStateManagerTest {

    private companion object {
        const val TAG = "AuthStateManager"

        val HOME_REQUEST = RequestNotificationPermissionUseCase.Params(RequestNotificationPermissionUseCase.Trigger.HOME)
    }

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val naviaInitializer: NaviaInitializer = mock()
    private val disconnectWebSocketUseCase: DisconnectWebSocketUseCase = mock()
    private val removePushRegistration: RemovePushRegistrationUseCase = mock()
    private val requestNotificationPermission: RequestNotificationPermissionUseCase = mock()
    private val clearIncomingNotifications: ClearIncomingNotificationsUseCase = mock()
    private val cleanup: AppLockCleanup = mock()
    private val engagedCall = FakeEngagedCallHook()
    private val workHold = BackupWorkHold()
    private val stayConnected = com.nyx.nyxchat.domain.wake.FakeStayConnectedRepository()
    private val attachmentTransfers: AttachmentTransferRepository = mock()

    private val keyGate = KeyGate()
    private val databaseLock: DatabaseLock = mock()

    private val manager = manager()

    @Before
    fun setUp() = runTest {
        whenever(disconnectWebSocketUseCase.invoke()).thenReturn(Result.Success(Unit))
        whenever(requestNotificationPermission.invoke(any())).thenReturn(RequestNotificationPermissionUseCase.Result.NotNeeded)
        whenever(naviaInitializer.initializeForAuthenticatedUser()).thenReturn(true)
    }

    // the close's teardown order

    @Test
    fun `should disconnect the socket before it closes Navia when the app locks`() = runTest {
        // Given
        signIn()

        // When
        manager.onLocked()
        runCurrent()

        // Then
        val order = inOrder(disconnectWebSocketUseCase, naviaInitializer)
        order.verify(disconnectWebSocketUseCase).invoke()
        order.verify(naviaInitializer).cleanupOnLogout()
    }

    @Test
    fun `should close the database below Room after the inbound handlers and before Navia on a lock and on a logout`() = runTest {
        listOf("lock", "logout").forEach { end ->
            // Given
            signIn()
            clearInvocations(naviaInitializer, disconnectWebSocketUseCase, databaseLock)

            // When
            if (end == "lock") manager.onLocked() else manager.onLogout()
            runCurrent()

            // Then
            val order = inOrder(disconnectWebSocketUseCase, databaseLock, naviaInitializer)
            order.verify(disconnectWebSocketUseCase).awaitInboundIdle()
            order.verify(databaseLock).closeForLock()
            order.verify(naviaInitializer).cleanupOnLogout()
        }
    }

    @Test
    fun `should not close the database while a message's handlers are still running`() = runTest {
        // Given
        val handlersDone = CompletableDeferred<Unit>()
        disconnectWebSocketUseCase.stub { onBlocking { awaitInboundIdle() } doSuspendableAnswer { handlersDone.await() } }
        signIn()

        // When
        manager.onLocked()
        runCurrent()

        // Then
        verify(databaseLock, never()).closeForLock()
        handlersDone.complete(Unit)
        runCurrent()
        verify(databaseLock).closeForLock()
    }

    @Test
    fun `should still close Navia when the database close throws`() = runTest {
        // Given
        whenever(databaseLock.closeForLock()).thenThrow(IllegalStateException("sqlcipher"))
        signIn()

        // When
        manager.onLocked()
        runCurrent()

        // Then
        verify(naviaInitializer).cleanupOnLogout()
    }

    @Test
    fun `should clear isAuthenticated before it disconnects when the app locks`() = runTest {
        // Given
        signIn()
        val authenticatedAtDisconnect = recordAuthenticatedAtDisconnect()

        // When
        manager.onLocked()
        runCurrent()

        // Then - the disconnect ran, and ran after the flag had turned false
        assertEquals(listOf(false), authenticatedAtDisconnect)
        assertFalse(manager.isAuthenticated.value)
    }

    @Test
    fun `should still close Navia at the lock when the disconnect fails`() = runTest {
        // Given
        signIn()
        whenever(disconnectWebSocketUseCase.invoke())
            .thenReturn(Result.Error(AppError.GeneralError("Failed to disconnect")))

        // When
        manager.onLocked()
        runCurrent()

        // Then - the failed disconnect was attempted first and Navia was closed all the same
        val order = inOrder(disconnectWebSocketUseCase, naviaInitializer)
        order.verify(disconnectWebSocketUseCase).invoke()
        order.verify(naviaInitializer).cleanupOnLogout()
        assertFalse(manager.isAuthenticated.value)
    }

    @Test
    fun `should close the socket and Navia, and nothing else, when the session closes after a lock`() = runTest {
        // Given
        signIn()
        clearInvocations(naviaInitializer, disconnectWebSocketUseCase)

        // When
        manager.onLocked()
        runCurrent()

        // Then - the database stays open: the manager holds none, and the close asks nothing else
        // of Navia (onSessionClosed's KDoc records why, against R7)
        verify(disconnectWebSocketUseCase).invoke()
        verify(disconnectWebSocketUseCase).awaitInboundIdle()
        verify(naviaInitializer).cleanupOnLogout()
        verifyNoMoreInteractions(naviaInitializer, disconnectWebSocketUseCase)
    }

    @Test
    fun `should wait for the inbound handlers after the disconnect and before it closes Navia, at the lock and at logout`() = runTest {
        for (end in listOf("lock", "logout")) {
            // Given
            signIn()
            clearInvocations(naviaInitializer, disconnectWebSocketUseCase)

            // When
            if (end == "lock") manager.onLocked() else manager.onLogout()
            runCurrent()

            // Then
            val order = inOrder(disconnectWebSocketUseCase, naviaInitializer)
            order.verify(disconnectWebSocketUseCase).invoke()
            order.verify(disconnectWebSocketUseCase).awaitInboundIdle()
            order.verify(naviaInitializer).cleanupOnLogout()
        }
    }

    @Test
    fun `should close Navia only once the inbound message in the handlers has finished`() = runTest {
        // Given - a message is in its handlers when the session closes
        signIn()
        val handlersDone = CompletableDeferred<Unit>()
        disconnectWebSocketUseCase.stub { onBlocking { awaitInboundIdle() } doSuspendableAnswer { handlersDone.await() } }

        // When
        manager.onLocked()
        runCurrent()

        // Then - the socket is down and the gate shut, and Navia stays open for the handler
        verify(disconnectWebSocketUseCase).invoke()
        assertFalse(keyGate.isOpen)
        verify(naviaInitializer, never()).cleanupOnLogout()

        // When - the handlers return
        handlersDone.complete(Unit)
        runCurrent()

        // Then
        verify(naviaInitializer).cleanupOnLogout()
        assertTrue(ShadowLog.getLogsForTag(TAG).none { it.type == Log.WARN && it.msg.startsWith("Inbound message handlers") })
    }

    @Test
    fun `should close Navia at the bound when the inbound handlers are still running, with a warning`() = runTest {
        // Given - a handler that never returns
        signIn()
        disconnectWebSocketUseCase.stub { onBlocking { awaitInboundIdle() } doSuspendableAnswer { awaitCancellation() } }

        // When - the session closes, and the bound runs all but out
        manager.onLocked()
        advanceTimeBy(AppConstants.WebSocket.SESSION_CLOSE_INBOUND_WAIT_MS - 1)
        runCurrent()

        // Then - Navia is still open
        verify(naviaInitializer, never()).cleanupOnLogout()

        // When - the bound passes
        advanceTimeBy(2)
        runCurrent()

        // Then - Navia is closed without the handler, and the log says so in a fixed line
        verify(naviaInitializer).cleanupOnLogout()
        val warnings = ShadowLog.getLogsForTag(TAG).filter { it.type == Log.WARN }.map { it.msg }
        assertTrue("no warning: $warnings", "Inbound message handlers still running - Navia closes without them" in warnings)
        assertFalse(manager.isAuthenticated.value)
    }

    @Test
    fun `should still close Navia when the wait for the inbound handlers fails`() = runTest {
        // Given
        signIn()
        disconnectWebSocketUseCase.stub { onBlocking { awaitInboundIdle() } doSuspendableAnswer { throw IllegalStateException("graph") } }

        // When
        manager.onLocked()
        runCurrent()

        // Then - Navia is closed all the same, and the failure is logged by its type
        verify(naviaInitializer).cleanupOnLogout()
        val warnings = ShadowLog.getLogsForTag(TAG).filter { it.type == Log.WARN }.map { it.msg }
        assertTrue("no warning: $warnings", "Wait for the inbound message handlers failed: IllegalStateException" in warnings)
    }

    @Test
    fun `should let the inbound handlers finish before it closes Navia even when the logout's caller is cancelled during the wait`() = runTest {
        // Given - a message in its handlers, and a logout whose caller goes away while it waits
        signIn()
        val handlersDone = CompletableDeferred<Unit>()
        disconnectWebSocketUseCase.stub { onBlocking { awaitInboundIdle() } doSuspendableAnswer { handlersDone.await() } }
        val logout = launch { manager.onLogout() }
        runCurrent()

        // When
        logout.cancel()
        runCurrent()

        // Then - the cancellation did not cut the wait short: Navia stays open for the handler
        verify(naviaInitializer, never()).cleanupOnLogout()

        // When - the handlers return
        handlersDone.complete(Unit)
        runCurrent()

        // Then - Navia is closed
        verify(naviaInitializer).cleanupOnLogout()
        assertFalse(manager.isAuthenticated.value)
    }

    @Test
    fun `onLogout disconnects the socket before it closes Navia`() = runTest {
        // Given
        signIn()

        // When
        manager.onLogout()

        // Then
        val order = inOrder(disconnectWebSocketUseCase, naviaInitializer)
        order.verify(disconnectWebSocketUseCase).invoke()
        order.verify(naviaInitializer).cleanupOnLogout()
        assertFalse(manager.isAuthenticated.value)
    }

    @Test
    fun `should clear isAuthenticated before it disconnects when the user logs out`() = runTest {
        // Given
        signIn()
        val authenticatedAtDisconnect = recordAuthenticatedAtDisconnect()

        // When
        manager.onLogout()

        // Then - the disconnect ran, and ran after the flag had turned false
        assertEquals(listOf(false), authenticatedAtDisconnect)
        assertFalse(manager.isAuthenticated.value)
    }

    @Test
    fun `should not build the disconnect use case until a session ends`() = runTest {
        // Given - a manager whose use case is counted each time it is resolved. The Application
        // builds this manager before SQLCipher is loaded, and the use case drags in the database.
        var resolved = 0
        val lazyManager = manager(
            disconnect = Provider {
                resolved++
                disconnectWebSocketUseCase
            },
        )

        // When the session starts
        lazyManager.setSetupCompletedState(true)
        lazyManager.unlockAndLogin()
        advanceUntilIdle()

        // Then nothing has built the use case yet
        assertEquals(0, resolved)

        // And the lock is what builds it
        lazyManager.onLocked()
        runCurrent()
        assertEquals(1, resolved)
        verify(disconnectWebSocketUseCase).invoke()
    }

    @Test
    fun `should not open Navia after the lock when the login's initialise had not started yet`() = runTest {
        // Given - a login launched the Navia initialise, and the lock lands before that job runs
        manager.setSetupCompletedState(true)
        manager.unlockAndLogin()

        // When
        manager.onLocked()
        advanceUntilIdle()

        // Then - Navia was closed, and the pending initialise never ran to reopen it
        verify(naviaInitializer).cleanupOnLogout()
        verify(naviaInitializer, never()).initializeForAuthenticatedUser()
    }

    @Test
    fun `should not open Navia after logout when the login's initialise had not started yet`() = runTest {
        // Given - a login launched the Navia initialise, and the logout lands before that job runs
        manager.setSetupCompletedState(true)
        manager.unlockAndLogin()

        // When
        manager.onLogout()
        advanceUntilIdle()

        // Then - Navia was closed, and the pending initialise never ran to reopen it
        verify(naviaInitializer).cleanupOnLogout()
        verify(naviaInitializer, never()).initializeForAuthenticatedUser()
    }

    @Test
    fun `should cancel the login's running Navia initialise when the app locks`() = runTest {
        // Given - the login's initialise is running and has not finished
        manager.setSetupCompletedState(true)
        var initialiseCancelled = false
        naviaInitializer.stub {
            onBlocking { initializeForAuthenticatedUser() } doSuspendableAnswer {
                try {
                    awaitCancellation()
                } finally {
                    initialiseCancelled = true
                }
            }
        }
        manager.unlockAndLogin()
        runCurrent()
        verify(naviaInitializer).initializeForAuthenticatedUser()

        // When
        manager.onLocked()
        runCurrent()

        // Then
        assertTrue(initialiseCancelled)
        verify(naviaInitializer).cleanupOnLogout()
    }

    @Test
    fun `should not report a cancelled Navia initialise as a failure`() = runTest {
        // Given - the initialise is cancelled
        manager.setSetupCompletedState(true)
        whenever(naviaInitializer.initializeForAuthenticatedUser())
            .thenThrow(CancellationException("login scope cancelled"))

        // When
        manager.unlockAndLogin()
        advanceUntilIdle()

        // Then - the cancellation propagated instead of being logged as an initialise error
        verify(naviaInitializer).initializeForAuthenticatedUser()
        assertNoErrorLogs()
    }

    // Navia fails to open

    private val retryDelays = AuthenticationStateManager.NAVIA_INIT_RETRY_DELAYS_MS

    @Test
    fun `should try again after the waits when Navia does not open, and open it on a later try`() = runTest {
        // Given an initialise that fails twice and then opens
        manager.setSetupCompletedState(true)
        whenever(naviaInitializer.initializeForAuthenticatedUser()).thenReturn(false, false, true)

        // When
        manager.unlockAndLogin()
        runCurrent()
        assertEquals(1, mockingDetails(naviaInitializer).invocations.count { it.method.name == "initializeForAuthenticatedUser" })
        advanceTimeBy(retryDelays[0] + 1)
        runCurrent()
        advanceTimeBy(retryDelays[1] + 1)
        runCurrent()

        // Then it opened on the third try, with no failure raised and the transfers handed their PIN
        verify(naviaInitializer, times(3)).initializeForAuthenticatedUser()
        assertFalse(manager.naviaInitFailed.value)
        verify(attachmentTransfers).rescheduleAfterPin()
    }

    @Test
    fun `should raise the failure once every try failed, and wait for the person's retry`() = runTest {
        // Given an initialise that never opens
        manager.setSetupCompletedState(true)
        whenever(naviaInitializer.initializeForAuthenticatedUser()).thenReturn(false)

        // When the first try and all its retries have run
        manager.unlockAndLogin()
        runCurrent()
        assertFalse("Raised before the retries ran", manager.naviaInitFailed.value)
        advanceTimeBy(retryDelays.sum() + 1)
        runCurrent()

        // Then
        verify(naviaInitializer, times(retryDelays.size + 1)).initializeForAuthenticatedUser()
        assertTrue(manager.naviaInitFailed.value)
        verify(attachmentTransfers, never()).rescheduleAfterPin()

        // When the person retries, and Navia opens this time
        whenever(naviaInitializer.initializeForAuthenticatedUser()).thenReturn(true)
        manager.retryNaviaInitialization()
        runCurrent()

        // Then the failure is cleared and the session is as after a good PIN
        assertFalse(manager.naviaInitFailed.value)
        verify(attachmentTransfers).rescheduleAfterPin()
    }

    @Test
    fun `should count an exception of the initialise as a failed try`() = runTest {
        manager.setSetupCompletedState(true)
        whenever(naviaInitializer.initializeForAuthenticatedUser()).thenThrow(IllegalStateException("keystore"))

        manager.unlockAndLogin()
        advanceTimeBy(retryDelays.sum() + 1)
        runCurrent()

        verify(naviaInitializer, times(retryDelays.size + 1)).initializeForAuthenticatedUser()
        assertTrue(manager.naviaInitFailed.value)
    }

    @Test
    fun `should clear the failure and stop the tries when the app locks`() = runTest {
        manager.setSetupCompletedState(true)
        whenever(naviaInitializer.initializeForAuthenticatedUser()).thenReturn(false)
        manager.unlockAndLogin()
        advanceTimeBy(retryDelays.sum() + 1)
        runCurrent()
        assertTrue(manager.naviaInitFailed.value)

        manager.onLocked()
        runCurrent()

        assertFalse(manager.naviaInitFailed.value)
    }

    @Test
    fun `should not start a second run of tries while one is running`() = runTest {
        manager.setSetupCompletedState(true)
        whenever(naviaInitializer.initializeForAuthenticatedUser()).thenReturn(false)
        manager.unlockAndLogin()
        runCurrent()

        manager.retryNaviaInitialization()
        runCurrent()

        verify(naviaInitializer, times(1)).initializeForAuthenticatedUser()
    }

    // the lock and the close

    @Test
    fun `should mark the session locked at once and close it right after`() = runTest {
        // Given
        signIn()

        // When
        val locked = manager.onLocked()

        // Then - locked before anything else ran; the close is the next thing the scheduler runs
        assertTrue(locked)
        assertTrue(manager.isLocked.value)
        assertTrue(manager.isAuthenticated.value)
        verify(disconnectWebSocketUseCase, never()).invoke()

        runCurrent()
        assertFalse(manager.isAuthenticated.value)
        verify(disconnectWebSocketUseCase).invoke()
        verify(naviaInitializer).cleanupOnLogout()
    }

    @Test
    fun `should not lock when no session is open`() = runTest {
        // Given - onboarding (setup not completed), and a returning user still on the login screen
        val onboarding = manager.onLocked()
        manager.setSetupCompletedState(true)
        val onLogin = manager.onLocked()
        advanceUntilIdle()

        // Then - nothing to lock, nothing to clean up, nothing closed
        assertFalse(onboarding)
        assertFalse(onLogin)
        assertFalse(manager.isLocked.value)
        verify(cleanup, never()).onLocked()
        verify(disconnectWebSocketUseCase, never()).invoke()
        verify(naviaInitializer, never()).cleanupOnLogout()
    }

    @Test
    fun `should lock and close a session only once`() = runTest {
        // Given
        signIn()

        // When - the deadline is seen twice before the first close ran, and once after it
        val first = manager.onLocked()
        val second = manager.onLocked()
        runCurrent()
        val third = manager.onLocked()
        advanceUntilIdle()

        // Then
        assertEquals(listOf(true, false, false), listOf(first, second, third))
        verify(cleanup, times(1)).onLocked()
        verify(disconnectWebSocketUseCase, times(1)).invoke()
        verify(naviaInitializer, times(1)).cleanupOnLogout()
    }

    @Test
    fun `should run the lock cleanups before the session closes`() = runTest {
        // Given
        signIn()

        // When
        manager.onLocked()
        runCurrent()

        // Then
        val order = inOrder(cleanup, disconnectWebSocketUseCase, naviaInitializer)
        order.verify(cleanup).onLocked()
        order.verify(disconnectWebSocketUseCase).invoke()
        order.verify(naviaInitializer).cleanupOnLogout()
    }

    @Test
    fun `should still close the session when a lock cleanup fails`() = runTest {
        // Given - the first cleanup throws, the second works
        val second: AppLockCleanup = mock()
        val failing: AppLockCleanup = mock {
            onBlocking { onLocked() } doSuspendableAnswer { throw IllegalStateException("did:peer:2.Ez6LS leaked") }
        }
        val twoCleanups = manager(cleanups = Provider { linkedSetOf(failing, second) })
        signIn(twoCleanups)

        // When
        twoCleanups.onLocked()
        runCurrent()

        // Then - the other cleanup and the close ran, and the failure was logged by its type only
        verify(second).onLocked()
        verify(disconnectWebSocketUseCase).invoke()
        verify(naviaInitializer).cleanupOnLogout()
        val warnings = ShadowLog.getLogsForTag(TAG).filter { it.type == Log.WARN }.map { it.msg }
        assertEquals(listOf("App lock cleanup failed: IllegalStateException"), warnings)
    }

    @Test
    fun `should not build the lock cleanups until the app locks`() = runTest {
        // Given - a cleanup set counted each time it is resolved; a cleanup may hold the database
        var resolved = 0
        val lazyManager = manager(
            cleanups = Provider {
                resolved++
                setOf(cleanup)
            },
        )

        // When the session starts and ends without a lock
        signIn(lazyManager)
        lazyManager.onLogout()

        // Then
        assertEquals(0, resolved)

        // And a lock resolves it once
        signIn(lazyManager)
        lazyManager.onLocked()
        runCurrent()
        assertEquals(1, resolved)
        verify(cleanup).onLocked()
    }

    @Test
    fun `should close the session without waiting for a lock cleanup that never returns`() = runTest {
        // Given - a cleanup stuck on work that never finishes
        val stuck: AppLockCleanup = mock {
            onBlocking { onLocked() } doSuspendableAnswer { awaitCancellation() }
        }
        val stuckManager = manager(cleanups = Provider { setOf(stuck) })
        signIn(stuckManager)

        // When
        stuckManager.onLocked()
        runCurrent()

        // Then - the cleanup started, and the close ran all the same
        verify(stuck).onLocked()
        verify(disconnectWebSocketUseCase).invoke()
        verify(naviaInitializer).cleanupOnLogout()
        assertFalse(stuckManager.isAuthenticated.value)
    }

    @Test
    fun `should run the other cleanups and the close when a cleanup's own timeout fires`() = runTest {
        // Given - the first cleanup waits on work with a timeout of its own, which fires; the
        // second works
        val second: AppLockCleanup = mock()
        val timingOut: AppLockCleanup = mock {
            onBlocking { onLocked() } doSuspendableAnswer { withTimeout(2_000) { awaitCancellation() } }
        }
        val twoCleanups = manager(cleanups = Provider { linkedSetOf(timingOut, second) })
        signIn(twoCleanups)

        // When
        twoCleanups.onLocked()
        advanceUntilIdle()

        // Then - its CancellationException counted as that cleanup's failure, not the lock's
        verify(second).onLocked()
        verify(disconnectWebSocketUseCase).invoke()
        verify(naviaInitializer).cleanupOnLogout()
        val warnings = ShadowLog.getLogsForTag(TAG).filter { it.type == Log.WARN }.map { it.msg }
        assertEquals(listOf("App lock cleanup failed: TimeoutCancellationException"), warnings)
    }

    @Test
    fun `should still close the session when the lock cleanups cannot be built`() = runTest {
        // Given - building the cleanup set throws
        val broken = manager(cleanups = Provider { throw IllegalStateException("did:peer:2.Ez6LS leaked") })
        signIn(broken)

        // When
        broken.onLocked()
        runCurrent()

        // Then - the close ran, and the failure was logged by its type only
        verify(disconnectWebSocketUseCase).invoke()
        verify(naviaInitializer).cleanupOnLogout()
        assertFalse(broken.isAuthenticated.value)
        val warnings = ShadowLog.getLogsForTag(TAG).filter { it.type == Log.WARN }.map { it.msg }
        assertEquals(listOf("App lock cleanups unavailable: IllegalStateException"), warnings)
    }

    @Test
    fun `should cancel a running cleanup and the deferred close when the PIN is entered`() = runTest {
        // Given - locked during an engaged call, with a cleanup still running
        var cleanupCancelled = false
        val slow: AppLockCleanup = mock {
            onBlocking { onLocked() } doSuspendableAnswer {
                try {
                    awaitCancellation()
                } finally {
                    cleanupCancelled = true
                }
            }
        }
        val slowManager = manager(cleanups = Provider { setOf(slow) })
        signIn(slowManager)
        engagedCall.engaged.value = true
        slowManager.onLocked()
        runCurrent()

        // When the user unlocks, and the call ends later
        slowManager.unlockAndLogin()
        advanceUntilIdle()
        engagedCall.engaged.value = false
        advanceUntilIdle()

        // Then - the cleanup was cancelled quietly, and the close never ran
        assertTrue(cleanupCancelled)
        verify(disconnectWebSocketUseCase, never()).invoke()
        verify(naviaInitializer, never()).cleanupOnLogout()
        assertTrue(ShadowLog.getLogsForTag(TAG).none { it.type == Log.WARN })
    }

    @Test
    fun `should report the session open only while a PIN-opened session runs unlocked with Navia up`() = runTest {
        // Given
        whenever(naviaInitializer.isNaviaReady).thenReturn(true)

        // When / Then
        assertFalse("before any PIN", manager.isSessionOpen())
        signIn()
        assertTrue("after the PIN", manager.isSessionOpen())

        whenever(naviaInitializer.isNaviaReady).thenReturn(false)
        assertFalse("with Navia not open", manager.isSessionOpen())
        whenever(naviaInitializer.isNaviaReady).thenReturn(true)

        manager.onLocked()
        assertFalse("from the lock on", manager.isSessionOpen())
    }

    @Test
    fun `should wait for Navia to open, through an error, and return once it has`() = runTest {
        // Given
        val state = MutableStateFlow<NaviaInitializer.NaviaState>(NaviaInitializer.NaviaState.Initializing)
        whenever(naviaInitializer.naviaState).thenReturn(state)
        var returned = false
        val waiting = launch {
            manager.waitUntilSessionOpen()
            returned = true
        }

        // When / Then - an error is not an open session: no pass may meet a closed database
        runCurrent()
        assertFalse(returned)
        state.value = NaviaInitializer.NaviaState.Error("failed")
        runCurrent()
        assertFalse(returned)
        state.value = NaviaInitializer.NaviaState.Initialized
        runCurrent()
        assertTrue(returned)
        waiting.join()
    }

    @Test
    fun `should return at once when Navia is already open, and stop waiting when the caller is cancelled`() = runTest {
        // Given
        val state = MutableStateFlow<NaviaInitializer.NaviaState>(NaviaInitializer.NaviaState.Initialized)
        whenever(naviaInitializer.naviaState).thenReturn(state)

        // When / Then
        manager.waitUntilSessionOpen()

        state.value = NaviaInitializer.NaviaState.Uninitialized
        val waiting = launch { manager.waitUntilSessionOpen() }
        runCurrent()
        assertTrue(waiting.isActive)
        waiting.cancel()
        waiting.join()
        assertTrue(waiting.isCancelled)
    }

    @Test
    fun `should lift the lock at the next PIN`() = runTest {
        // Given - a locked and closed session
        signIn()
        manager.onLocked()
        runCurrent()

        // When
        manager.unlockAndLogin()
        advanceUntilIdle()

        // Then - unlocked, and the next deadline locks again
        assertFalse(manager.isLocked.value)
        assertTrue(manager.isAuthenticated.value)
        assertTrue(manager.onLocked())
    }

    @Test
    fun `should open the session for an accepted PIN whose caller is cancelled while the close holds the start up`() = runTest {
        // Given - a lock whose close is still closing Navia
        signIn()
        val naviaClosing = CompletableDeferred<Unit>()
        naviaInitializer.stub {
            onBlocking { cleanupOnLogout() } doSuspendableAnswer { naviaClosing.await() }
        }
        manager.onLocked()
        runCurrent()
        verify(naviaInitializer).cleanupOnLogout()

        // When - the PIN is accepted, and its caller's scope ends while the start waits for the
        // close, as LogInViewModel's does once the navigation to HOME pops LOGIN
        val login = launch { manager.unlockAndLogin() }
        runCurrent()
        login.cancel()
        runCurrent()
        naviaClosing.complete(Unit)
        advanceUntilIdle()

        // Then - the session is open, Navia initialises for it, and the next deadline locks again
        assertTrue(manager.isAuthenticated.value)
        assertFalse(manager.isLocked.value)
        verify(naviaInitializer, times(2)).initializeForAuthenticatedUser()
        assertTrue(manager.onLocked())
    }

    @Test
    fun `should report the session closing from the lock until the next PIN, except while a call is engaged`() = runTest {
        // Given / When / Then
        assertFalse("before any PIN", manager.isClosingAfterLock())
        signIn()
        assertFalse("after the PIN, with Navia still opening", manager.isClosingAfterLock())

        engagedCall.engaged.value = true
        manager.onLocked()
        runCurrent()
        assertFalse("locked, the close deferred by an engaged call", manager.isClosingAfterLock())

        engagedCall.engaged.value = false
        assertTrue("locked, the call over", manager.isClosingAfterLock())
        runCurrent()
        assertTrue("after the close", manager.isClosingAfterLock())

        manager.unlockAndLogin()
        advanceUntilIdle()
        assertFalse("at the next PIN", manager.isClosingAfterLock())

        manager.onLocked()
        manager.onLogout()
        assertFalse("after a logout", manager.isClosingAfterLock())
    }

    // an engaged call

    @Test
    fun `should report no engaged call from the default hook`() {
        // Given the binding the app uses while it has no calls
        val hook: EngagedCallHook = NoEngagedCallHook()

        // When / Then
        assertFalse(hook.isCallEngaged.value)
    }

    @Test
    fun `should close the session at once with the default hook`() = runTest {
        // Given
        val defaultHookManager = manager(hook = NoEngagedCallHook())
        signIn(defaultHookManager)

        // When
        defaultHookManager.onLocked()
        runCurrent()

        // Then
        verify(disconnectWebSocketUseCase).invoke()
        verify(naviaInitializer).cleanupOnLogout()
        assertFalse(defaultHookManager.isAuthenticated.value)
    }

    @Test
    fun `should not let a lock's close zero the keys of a PIN that is being unlocked`() = runTest {
        // Given - locked, the close waiting for the call to end
        signIn()
        engagedCall.engaged.value = true
        manager.onLocked()
        advanceUntilIdle()
        val unlockStarted = CompletableDeferred<Unit>()
        val unlockMayFinish = CompletableDeferred<Unit>()

        // When - the PIN is being checked (Argon2 takes a while), and the call ends meanwhile
        val login = launch {
            manager.unlockAndStartSession<Boolean>(
                unlock = {
                    unlockStarted.complete(Unit)
                    unlockMayFinish.await()
                    keyGate.load(testKeys())
                    true
                },
                opened = { it },
            )
        }
        unlockStarted.await()
        engagedCall.engaged.value = false
        runCurrent()
        unlockMayFinish.complete(Unit)
        advanceUntilIdle()
        login.join()

        // Then - the close found an unlocked session and did nothing: the keys are loaded and open
        assertTrue(manager.isAuthenticated.value)
        assertFalse(manager.isLocked.value)
        assertTrue(keyGate.isOpen)
        assertArrayEquals(testKeys().dbPassphrase(), keyGate.dbPassphrase())
        verify(naviaInitializer, never()).cleanupOnLogout()
        verify(databaseLock, never()).closeForLock()
    }

    @Test
    fun `should close after a failed unlock once the unlock gives up the session`() = runTest {
        // Given
        signIn()
        engagedCall.engaged.value = true
        manager.onLocked()
        advanceUntilIdle()

        // When - a wrong PIN, then the call ends
        manager.unlockAndStartSession(unlock = { false }, opened = { it })
        engagedCall.engaged.value = false
        advanceUntilIdle()

        // Then - the lock's close ran as it would have
        assertFalse(manager.isAuthenticated.value)
        verify(naviaInitializer).cleanupOnLogout()
    }

    @Test
    fun `an unlock nobody waits for leaves a session a call holds past the lock locked, with its keys`() = runTest {
        signIn()
        engagedCall.engaged.value = true
        manager.onLocked()
        advanceUntilIdle()

        manager.unlockAndStartSession(
            unlock = {
                keyGate.load(testKeys())
                true
            },
            opened = { it },
            wanted = { false },
        )
        advanceUntilIdle()

        assertTrue(manager.isLocked.value)
        assertTrue(manager.isAuthenticated.value)
        assertTrue(keyGate.isOpen)
        assertArrayEquals(testKeys().dbPassphrase(), keyGate.dbPassphrase())
    }

    @Test
    fun `should lock but defer the close while a call is engaged`() = runTest {
        // Given
        signIn()
        engagedCall.engaged.value = true

        // When
        manager.onLocked()
        advanceUntilIdle()

        // Then - locked and cleaned up, with the socket and Navia still open for the call
        assertTrue(manager.isLocked.value)
        assertTrue(manager.isAuthenticated.value)
        verify(cleanup).onLocked()
        verify(disconnectWebSocketUseCase, never()).invoke()
        verify(naviaInitializer, never()).cleanupOnLogout()

        // When the call leaves the engaged states
        engagedCall.engaged.value = false
        runCurrent()

        // Then the close runs at that moment
        assertFalse(manager.isAuthenticated.value)
        verify(disconnectWebSocketUseCase).invoke()
        verify(naviaInitializer).cleanupOnLogout()
    }

    @Test
    fun `should keep the session open when the PIN is entered during a deferred close`() = runTest {
        // Given - locked during an engaged call
        signIn()
        engagedCall.engaged.value = true
        manager.onLocked()
        runCurrent()

        // When the user unlocks, and the call ends later
        manager.unlockAndLogin()
        advanceUntilIdle()
        engagedCall.engaged.value = false
        advanceUntilIdle()

        // Then the session the PIN reopened stays open
        assertFalse(manager.isLocked.value)
        assertTrue(manager.isAuthenticated.value)
        verify(disconnectWebSocketUseCase, never()).invoke()
        verify(naviaInitializer, never()).cleanupOnLogout()
    }

    @Test
    fun `should end the session when the PIN during a deferred close finds a database that does not open again`() = runTest {
        // Given - damage locked the session during an engaged call
        signIn()
        engagedCall.engaged.value = true
        manager.onLocked()
        runCurrent()
        databaseLock.stub { onBlocking { openForSession(any()) } doThrow ChatsDamagedException(IllegalStateException()) }

        // When
        assertThrows(ChatsDamagedException::class.java) { runBlocking { manager.unlockAndLogin() } }

        // Then - nothing of the session is left without its keys, though the call is still engaged
        assertFalse(manager.isAuthenticated.value)
        assertFalse(keyGate.isOpen)
        verify(disconnectWebSocketUseCase).invoke()
        verify(databaseLock).closeForLock()
        verify(naviaInitializer).cleanupOnLogout()
    }

    @Test
    fun `should ask for the lock over a damaged database once per process`() = runTest {
        val onDamaged = argumentCaptor<() -> Unit>()
        signIn()
        verify(databaseLock).openForSession(onDamaged.capture())
        onDamaged.lastValue.invoke()
        assertTrue(manager.chatsDamaged.value)
        manager.onLocked()
        runCurrent()

        signIn()
        verify(databaseLock, times(2)).openForSession(onDamaged.capture())
        onDamaged.lastValue.invoke()
        assertFalse(manager.chatsDamaged.value)
        assertTrue(manager.isAuthenticated.value)
    }

    @Test
    fun `should close once when the user logs out during a deferred close`() = runTest {
        // Given - locked during an engaged call
        signIn()
        engagedCall.engaged.value = true
        manager.onLocked()
        runCurrent()

        // When the user logs out, and the call ends later
        manager.onLogout()
        engagedCall.engaged.value = false
        advanceUntilIdle()

        // Then the logout closed the session, and the deferred close did not close it again
        verify(disconnectWebSocketUseCase, times(1)).invoke()
        verify(naviaInitializer, times(1)).cleanupOnLogout()
        assertFalse(manager.isAuthenticated.value)
    }

    @Test
    fun `should not let a deferred close of the previous lock end the session after a second lock`() = runTest {
        // Given - locked during a call, unlocked with the PIN, and locked again, the call engaged throughout
        signIn()
        engagedCall.engaged.value = true
        manager.onLocked()
        runCurrent()
        manager.unlockAndLogin()
        advanceUntilIdle()
        manager.onLocked()
        runCurrent()

        // When the call ends
        engagedCall.engaged.value = false
        advanceUntilIdle()

        // Then the session closes, once
        assertFalse(manager.isAuthenticated.value)
        verify(disconnectWebSocketUseCase, times(1)).invoke()
        verify(naviaInitializer, times(1)).cleanupOnLogout()
        verify(cleanup, times(2)).onLocked()
    }

    @Test
    fun `should lock at once but close the session only after a running backup or transfer ends`() = runTest {
        signIn()
        workHold.acquire()

        assertTrue(manager.onLocked())
        advanceUntilIdle()

        assertTrue(manager.isLocked.value)
        assertTrue(manager.isAuthenticated.value)
        assertFalse(manager.isClosingAfterLock())

        workHold.release()
        advanceUntilIdle()

        assertFalse(manager.isAuthenticated.value)
        assertTrue(manager.isClosingAfterLock())
    }

    // the privacy level at setup

    @Test
    fun `setup takes Maximum when an archive carried no level, and cannot complete when none can be stored`() = runTest {
        val unchosen = com.nyx.nyxchat.domain.tor.FakeMediatorRouteRepository(chosen = false)
        val withBackstop = manager(chooseLevel = Provider { chooseInitialLevelOf(unchosen) })

        withBackstop.unlockAndCompleteSetup()
        advanceUntilIdle()

        assertEquals(com.nyx.nyxchat.domain.tor.model.PrivacyLevel.MAXIMUM, unchosen.privacyLevel.value)
        assertTrue(unchosen.isLevelChosen)
        assertTrue(withBackstop.isSetupCompleted.value)

        val broken = com.nyx.nyxchat.domain.tor.FakeMediatorRouteRepository(chosen = false).apply { firstChoiceFails = true }
        val refusing = manager(chooseLevel = Provider { chooseInitialLevelOf(broken) })
        keyGate.load(testKeys())

        val failure = runCatching { refusing.onSetupCompleted() }.exceptionOrNull()

        assertTrue(failure is IllegalStateException)
        assertFalse(refusing.isSetupCompleted.value)
    }

    @Test
    fun `setup is not complete when its session does not start`() = runTest {
        databaseLock.stub { onBlocking { openForSession(any()) } doThrow ChatsUnreadableException(IllegalStateException()) }

        assertThrows(ChatsUnreadableException::class.java) { runBlocking { manager.unlockAndCompleteSetup() } }

        assertFalse(manager.isSetupCompleted.value)
        assertFalse(manager.isAuthenticated.value)
    }

    @Test
    fun `a login stops before the gate opens when the database file is gone, and a setup does not ask for one`() = runTest {
        val gateAtCheck = mutableListOf<Boolean>()
        databaseLock.stub {
            onBlocking { requireFile() } doSuspendableAnswer {
                gateAtCheck += keyGate.isOpen
                throw ChatsDamagedException(IllegalStateException())
            }
        }

        assertThrows(ChatsDamagedException::class.java) { runBlocking { manager.unlockAndLogin() } }
        assertThrows(ChatsDamagedException::class.java) { runBlocking { manager.unlockAndStartSession({ keyGate.load(testKeys()) }, { true }) } }

        assertEquals(listOf(false, false), gateAtCheck)
        assertFalse(keyGate.isOpen)
        assertFalse(manager.isAuthenticated.value)
        verify(databaseLock, never()).openForSession(any())

        manager.unlockAndCompleteSetup()
        assertTrue(manager.isAuthenticated.value)
    }

    @Test
    fun `a start the database refuses leaves neither the gate nor the database with a key`() = runTest {
        for (failure in listOf(ChatsUnreadableException(IllegalStateException()), OutOfMemoryError())) {
            val database: AppDatabase = mock()
            val passphrases = mutableListOf<ByteArray>()
            val lock = SessionOpenHelperFactory(keyGate, { database }) { passphrase ->
                passphrases += passphrase
                SupportSQLiteOpenHelper.Factory { mock { on { writableDatabase } doThrow failure } }
            }
            val helper = lock.create(SupportSQLiteOpenHelper.Configuration.builder(mock()).name("chats.db").callback(mock()).build()) as SessionOpenHelper
            whenever(database.openHelper).thenReturn(helper)

            val thrown = assertThrows(Throwable::class.java) { runBlocking { manager(database = lock).unlockAndLogin() } }

            // Coroutines hand a copy out of withContext, with the original as its cause
            assertTrue("thrown $thrown", generateSequence(thrown) { it.cause }.any { it === failure })
            assertFalse(keyGate.isOpen)
            assertFalse(helper.isOpen)
            assertTrue(passphrases.single().all { it == 0.toByte() })
            assertThrows(KeyGateClosedException::class.java) { helper.writableDatabase }
        }
    }

    // the notification permission

    @Test
    fun `should request the notification permission when Home shows, not at the PIN`() = runTest {
        manager.unlockAndCompleteSetup()
        advanceUntilIdle()
        verify(requestNotificationPermission, never()).invoke(any())

        manager.onHomeShown()
        advanceUntilIdle()

        verify(requestNotificationPermission).invoke(HOME_REQUEST)
    }

    @Test
    fun `should cancel a running notification permission request when the app locks`() = runTest {
        // Given - the login's request has not finished
        var requestCancelled = false
        requestNotificationPermission.stub {
            onBlocking { invoke(any()) } doSuspendableAnswer {
                try {
                    awaitCancellation()
                } finally {
                    requestCancelled = true
                }
            }
        }
        manager.setSetupCompletedState(true)
        manager.unlockAndLogin()
        manager.onHomeShown()
        runCurrent()
        verify(requestNotificationPermission).invoke(HOME_REQUEST)

        // When
        manager.onLocked()
        runCurrent()

        // Then - cancelled, and not reported as a failure
        assertTrue(requestCancelled)
        assertNoErrorLogs()
    }

    @Test
    fun `should keep the session when the notification permission request throws`() = runTest {
        // Given
        whenever(requestNotificationPermission.invoke(any())).thenThrow(IllegalStateException("no space left"))

        // When
        manager.unlockAndLogin()
        manager.onHomeShown()
        advanceUntilIdle()

        // Then - the session stands and the failure is logged by type only
        assertTrue(manager.isAuthenticated.value)
        val errors = ShadowLog.getLogsForTag(TAG).filter { it.type == Log.ERROR }.map { it.msg }
        assertEquals(listOf("Notification permission request failed: IllegalStateException"), errors)
    }

    // the push registration

    @Test
    fun `should remove the push registration at logout while the socket is still up`() = runTest {
        // Given
        signIn()

        // When
        manager.onLogout()

        // Then - the unregister needs the socket, so it comes before the disconnect and the close
        val order = inOrder(removePushRegistration, disconnectWebSocketUseCase, naviaInitializer)
        order.verify(removePushRegistration).invoke()
        order.verify(disconnectWebSocketUseCase).invoke()
        order.verify(naviaInitializer).cleanupOnLogout()
    }

    @Test
    fun `should stop the wake stream and drop its keys at logout, and leave them at the lock`() = runTest {
        signIn()
        manager.onLocked()
        advanceUntilIdle()
        assertEquals(0, stayConnected.forgotten)

        manager.onLogout()

        assertEquals(1, stayConnected.forgotten)
    }

    @Test
    fun `should leave the push registration at the lock and its close`() = runTest {
        // Given
        signIn()

        // When
        manager.onLocked()
        advanceUntilIdle()

        // Then - a locked install keeps waking
        verifyNoInteractions(removePushRegistration)
    }

    @Test
    fun `should not build the push removal until a logout`() = runTest {
        // Given - the Application builds this manager at process start; the removal reaches the socket
        var resolved = 0
        val lazyManager = manager(
            pushRemoval = Provider {
                resolved++
                removePushRegistration
            },
        )

        // When - a session starts, locks and closes
        lazyManager.setSetupCompletedState(true)
        lazyManager.unlockAndLogin()
        advanceUntilIdle()
        lazyManager.onLocked()
        advanceUntilIdle()

        // Then
        assertEquals(0, resolved)

        // And the logout is what builds it
        lazyManager.onLogout()
        assertEquals(1, resolved)
    }

    @Test
    fun `should still end the session at logout when the push removal throws`() = runTest {
        // Given
        signIn()
        removePushRegistration.stub { onBlocking { invoke() } doThrow IllegalStateException("store") }

        // When
        manager.onLogout()

        // Then
        verify(disconnectWebSocketUseCase).invoke()
        verify(naviaInitializer).cleanupOnLogout()
        assertFalse(manager.isAuthenticated.value)
    }

    // the message notifications

    @Test
    fun `should take the message notifications out of the shade at logout`() = runTest {
        // Given
        signIn()

        // When
        manager.onLogout()

        // Then - every kind, whichever list shows it
        verify(clearIncomingNotifications).invoke(NotificationKind.entries.toSet())
    }

    @Test
    fun `should take the message notifications out of the shade once the logout has closed the socket and Navia`() = runTest {
        // Given
        signIn()

        // When
        manager.onLogout()

        // Then - after the session ended, so one posted while the socket was going down goes too
        val order = inOrder(disconnectWebSocketUseCase, naviaInitializer, clearIncomingNotifications)
        order.verify(disconnectWebSocketUseCase).invoke()
        order.verify(naviaInitializer).cleanupOnLogout()
        order.verify(clearIncomingNotifications).invoke(NotificationKind.entries.toSet())
    }

    @Test
    fun `should take the message notifications out of the shade when the logout's caller is cancelled while Navia closes`() = runTest {
        // Given - a logout whose Navia close has not finished
        signIn()
        naviaInitializer.stub {
            onBlocking { cleanupOnLogout() } doSuspendableAnswer { awaitCancellation() }
        }
        val logout = launch { manager.onLogout() }
        runCurrent()
        verify(naviaInitializer).cleanupOnLogout()
        verify(clearIncomingNotifications, never()).invoke(any())

        // When
        logout.cancel()
        runCurrent()

        // Then
        verify(clearIncomingNotifications).invoke(NotificationKind.entries.toSet())
    }

    @Test
    fun `should leave the message notifications in the shade when the app locks`() = runTest {
        // Given - a lock during an engaged call, so the lock and its close run apart
        signIn()
        engagedCall.engaged.value = true

        // When - the lock and its cleanups
        manager.onLocked()
        advanceUntilIdle()

        // Then
        verify(cleanup).onLocked()
        verify(clearIncomingNotifications, never()).invoke(any())

        // When - the deferred close, once the call ends
        engagedCall.engaged.value = false
        advanceUntilIdle()

        // Then - closed, and they still wait for the PIN and the list that shows them
        // (docs/protocols/push.md, "What a woken app does")
        verify(naviaInitializer).cleanupOnLogout()
        verify(clearIncomingNotifications, never()).invoke(any())
    }

    @Test
    fun `should take the message notifications out of the shade once when the user logs out during a deferred close`() = runTest {
        // Given - locked during an engaged call
        signIn()
        engagedCall.engaged.value = true
        manager.onLocked()
        runCurrent()

        // When the user logs out, and the call ends later
        manager.onLogout()
        engagedCall.engaged.value = false
        advanceUntilIdle()

        // Then - the logout took them out, once, and the dropped close did not run
        verify(clearIncomingNotifications, times(1)).invoke(NotificationKind.entries.toSet())
        verify(naviaInitializer, times(1)).cleanupOnLogout()
    }

    // the attachment transfers

    @Test
    fun `should cancel the transfers' PIN work, its sweep included, when the app locks`() = runTest {
        // Given - the transfer layer's PIN has not finished
        var cancelled = false
        attachmentTransfers.stub {
            onBlocking { rescheduleAfterPin() } doSuspendableAnswer {
                try {
                    awaitCancellation()
                } finally {
                    cancelled = true
                }
            }
        }
        manager.setSetupCompletedState(true)
        manager.unlockAndLogin()
        runCurrent()
        verify(attachmentTransfers).rescheduleAfterPin()

        // When
        manager.onLocked()
        runCurrent()

        // Then - cancelled, and not reported as a failure
        assertTrue(cancelled)
        assertNoErrorLogs()
    }

    @Test
    fun `should not hand the transfer layer anything when Navia did not open`() = runTest {
        // Given - a job scheduled now would find no usable session
        whenever(naviaInitializer.initializeForAuthenticatedUser()).thenReturn(false)
        manager.setSetupCompletedState(true)

        // When
        manager.unlockAndLogin()
        advanceUntilIdle()

        // Then
        verify(attachmentTransfers, never()).rescheduleAfterPin()
    }

    @Test
    fun `should hand the transfer layer what is left at each PIN once Navia is open, and not before`() = runTest {
        // Given - a returning user at the login screen
        manager.setSetupCompletedState(true)
        advanceUntilIdle()
        verify(attachmentTransfers, never()).rescheduleAfterPin()

        // When - the PIN, then a lock and the next PIN
        manager.unlockAndLogin()
        advanceUntilIdle()
        manager.onLocked()
        advanceUntilIdle()
        manager.unlockAndLogin()
        advanceUntilIdle()

        // Then
        verify(attachmentTransfers, times(2)).rescheduleAfterPin()
    }

    @Test
    fun `should stop the attachment transfers at logout, first of all`() = runTest {
        // Given
        signIn()

        // When
        manager.onLogout()

        // Then - before the push removal waits on the socket, and before the socket and Navia go
        val order = inOrder(attachmentTransfers, removePushRegistration, disconnectWebSocketUseCase, naviaInitializer)
        order.verify(attachmentTransfers).stopAtLogout()
        order.verify(removePushRegistration).invoke()
        order.verify(disconnectWebSocketUseCase).invoke()
        order.verify(naviaInitializer).cleanupOnLogout()
    }

    @Test
    fun `should leave the transfers to the lock's own cleanup at the lock`() = runTest {
        // Given
        signIn()

        // When
        manager.onLocked()
        advanceUntilIdle()

        // Then
        verify(attachmentTransfers, never()).stopAtLogout()
    }

    @Test
    fun `should still end the session at logout when stopping the transfers throws`() = runTest {
        // Given
        signIn()
        attachmentTransfers.stub { onBlocking { stopAtLogout() } doThrow IllegalStateException("database closed") }

        // When
        manager.onLogout()

        // Then
        verify(disconnectWebSocketUseCase).invoke()
        verify(naviaInitializer).cleanupOnLogout()
        assertFalse(manager.isAuthenticated.value)
    }

    @Test
    fun `should keep the session when the transfers' reschedule throws`() = runTest {
        // Given
        whenever(attachmentTransfers.rescheduleAfterPin()).thenThrow(IllegalStateException("database closed"))
        manager.setSetupCompletedState(true)

        // When
        manager.unlockAndLogin()
        advanceUntilIdle()

        // Then
        assertTrue(manager.isAuthenticated.value)
    }

    // the key gate

    @Test
    fun `should keep the key gate closed until a PIN`() = runTest {
        // Given - a returning user at the login screen
        assertFalse("after construction", keyGate.isOpen)

        // When
        manager.setSetupCompletedState(true)
        advanceUntilIdle()

        // Then
        assertFalse("after the setup state is restored", keyGate.isOpen)
        assertEquals(0, keyGate.refusalCount())
    }

    @Test
    fun `should open the key gate at the login PIN before the session turns authenticated`() = runTest {
        // Given
        manager.setSetupCompletedState(true)
        val gateAtFlip = recordGateWhenAuthenticated()

        // When
        manager.unlockAndLogin()
        advanceUntilIdle()

        // Then - the socket's collector dials on this flip and packs AUTH with a lazy Navia call
        assertEquals(listOf(true), gateAtFlip)
    }

    @Test
    fun `should open the key gate at the end of setup before the session turns authenticated`() = runTest {
        // Given
        val gateAtFlip = recordGateWhenAuthenticated()

        // When
        manager.unlockAndCompleteSetup()
        advanceUntilIdle()

        // Then
        assertEquals(listOf(true), gateAtFlip)
        assertTrue(keyGate.isOpen)
    }

    @Test
    fun `should leave the key gate open at the lock while an engaged call defers the close, and close it when the call ends`() = runTest {
        // Given
        signIn()
        engagedCall.engaged.value = true

        // When - the deadline passes during the call
        manager.onLocked()
        advanceUntilIdle()

        // Then - decision B: the socket keeps storing and receipting until the close
        assertTrue("locked, the close deferred", keyGate.isOpen)

        // When - the call ends
        engagedCall.engaged.value = false
        advanceUntilIdle()

        // Then
        assertFalse(keyGate.isOpen)
        assertFalse(manager.isAuthenticated.value)
    }

    @Test
    fun `should close the key gate at the session close before the socket goes down and Navia is closed`() = runTest {
        // Given
        signIn()
        val gateAtTeardown = recordGateAtTeardown()

        // When
        manager.onLocked()
        advanceUntilIdle()

        // Then - a handler or dial still running after this point cannot open Navia again
        assertEquals(listOf("disconnect" to false, "navia cleanup" to false), gateAtTeardown)
    }

    @Test
    fun `should close the key gate at logout before the socket goes down and Navia is closed`() = runTest {
        // Given
        signIn()
        val gateAtTeardown = recordGateAtTeardown()

        // When
        manager.onLogout()
        advanceUntilIdle()

        // Then
        assertEquals(listOf("disconnect" to false, "navia cleanup" to false), gateAtTeardown)
        assertFalse(keyGate.isOpen)
    }

    @Test
    fun `should open the key gate again at the PIN after a lock`() = runTest {
        // Given - a session that was locked and closed
        signIn()
        manager.onLocked()
        advanceUntilIdle()
        assertFalse(keyGate.isOpen)

        // When
        manager.unlockAndLogin()
        advanceUntilIdle()

        // Then
        assertTrue(keyGate.isOpen)
    }

    @Test
    fun `should never close the key gate when a PIN cancels the close an engaged call deferred`() = runTest {
        // Given - locked during an engaged call, the close waiting for the call
        signIn()
        engagedCall.engaged.value = true
        manager.onLocked()
        runCurrent()
        val gateStates = mutableListOf<Boolean>()
        naviaInitializer.stub { onBlocking { cleanupOnLogout() } doSuspendableAnswer { gateStates += keyGate.isOpen } }

        // When - the user unlocks, and the call ends later
        manager.unlockAndLogin()
        advanceUntilIdle()
        engagedCall.engaged.value = false
        advanceUntilIdle()

        // Then - the gate stayed open throughout, and no close ran
        assertTrue(keyGate.isOpen)
        assertEquals(emptyList<Boolean>(), gateStates)
        assertTrue(manager.isAuthenticated.value)
    }

    @Test
    fun `should zero the data keys when the session closes`() = runTest {
        // Given - the keys the PIN's unlock loaded, which the test keeps by reference
        val keys = testKeys()
        manager.setSetupCompletedState(true)
        keyGate.load(keys)
        manager.onLoginSuccess()
        advanceUntilIdle()
        assertFalse(keys.isZero)

        // When
        manager.onLocked()
        advanceUntilIdle()

        // Then - a closed gate holds nothing
        assertTrue(keys.isZero)
        assertTrue(keyGate.isCleared)
    }

    @Test
    fun `should refuse to open the key gate when no keys were loaded`() = runTest {
        // Given - a PIN path that forgot to load the keys
        manager.setSetupCompletedState(true)

        // When / Then
        assertThrows(IllegalStateException::class.java) { runBlocking { manager.onLoginSuccess() } }
        assertFalse(keyGate.isOpen)
    }

    /**
     * Records [KeyGate.isOpen] each time `isAuthenticated` turns true, read in the same stack as the
     * flip: the collector runs on an unconfined dispatcher, so it resumes inside the write.
     */
    private fun TestScope.recordGateWhenAuthenticated(): List<Boolean> {
        val seen = mutableListOf<Boolean>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            manager.isAuthenticated.collect { authenticated -> if (authenticated) seen += keyGate.isOpen }
        }
        return seen
    }

    /** Records [KeyGate.isOpen] at the socket disconnect and at the Navia cleanup of a close. */
    private fun recordGateAtTeardown(): List<Pair<String, Boolean>> {
        val seen = mutableListOf<Pair<String, Boolean>>()
        disconnectWebSocketUseCase.stub {
            onBlocking { invoke() } doSuspendableAnswer {
                seen += "disconnect" to keyGate.isOpen
                Result.Success(Unit)
            }
        }
        naviaInitializer.stub { onBlocking { cleanupOnLogout() } doSuspendableAnswer { seen += "navia cleanup" to keyGate.isOpen } }
        return seen
    }

    // the offer of Standard and its way back, over the session this manager keeps

    @Test
    fun `neither the offer of Standard nor the way back shows before the PIN, and both go with the lock`() = runTest {
        val connection: com.nyx.nyxchat.domain.repository.WebSocketRepository = mock {
            on { isConnected } doReturn MutableStateFlow(false)
            on { isDialling } doReturn MutableStateFlow(true)
            on { clockFault } doReturn MutableStateFlow(false)
        }
        val network: com.nyx.nyxchat.domain.repository.NetworkConnectivityRepository = mock {
            on { networkStatus } doReturn MutableStateFlow(com.nyx.nyxchat.domain.model.NetworkStatus.CONNECTED)
        }
        val visibility = object : com.nyx.nyxchat.domain.message.AppVisibility {
            override fun isVisible() = true
            override val starts = kotlinx.coroutines.flow.emptyFlow<Unit>()
            override val stops = kotlinx.coroutines.flow.emptyFlow<Unit>()
        }
        val tor = com.nyx.nyxchat.domain.tor.FakeTorRepository()
        val devices: com.nyx.nyxchat.domain.devices.LinkedDevices = mock { onBlocking { isMain() } doReturn true }
        val atMedium = com.nyx.nyxchat.domain.tor.FakeMediatorRouteRepository().also { it.startAt(PrivacyLevel.TOR) }
        val wentToStandard = com.nyx.nyxchat.domain.tor.FakeMediatorRouteRepository().also {
            it.startAt(PrivacyLevel.STANDARD)
            it.remembered = PrivacyLevel.TOR
        }
        manager.setSetupCompletedState(true)
        val offer = ObserveStandardOfferUseCase(atMedium, connection, tor, manager, network, visibility, { devices }, backgroundScope)()
        val row = ObserveStandardReturnUseCase(wentToStandard, tor, manager, visibility, backgroundScope)()
        backgroundScope.launch { offer.collect {} }

        advanceTimeBy(600_000)
        runCurrent()
        assertTrue(atMedium.levelFollowers > 0 && wentToStandard.levelFollowers > 0)
        assertNull(offer.value)
        assertNull(row.value)
        assertEquals(0, wentToStandard.returnReads)

        manager.unlockAndLogin()
        runCurrent()
        advanceTimeBy(300_000)
        runCurrent()
        assertNotNull(offer.value)
        assertNotNull(row.value)

        manager.onLocked()
        runCurrent()
        assertNull(offer.value)
        assertNull(row.value)
    }

    private fun manager(
        disconnect: Provider<DisconnectWebSocketUseCase> = Provider { disconnectWebSocketUseCase },
        hook: EngagedCallHook = engagedCall,
        cleanups: Provider<Set<AppLockCleanup>> = Provider { setOf(cleanup) },
        pushRemoval: Provider<RemovePushRegistrationUseCase> = Provider { removePushRegistration },
        chooseLevel: Provider<ChooseInitialPrivacyLevelUseCase> = Provider { com.nyx.nyxchat.domain.tor.chosenLevel() },
        database: DatabaseLock = databaseLock,
    ) = AuthenticationStateManager(
        naviaInitializer = naviaInitializer,
        disconnectWebSocketUseCase = disconnect,
        removePushRegistration = pushRemoval,
        requestNotificationPermission = requestNotificationPermission,
        clearIncomingNotifications = clearIncomingNotifications,
        engagedCallHook = hook,
        appLockCleanups = cleanups,
        attachmentTransfers = Provider { attachmentTransfers },
        keyGate = keyGate,
        databaseLock = database,
        workHold = workHold,
        stayConnected = stayConnected,
        chooseInitialLevel = chooseLevel,
        webSocketInitializer = { mock() },
    )

    private fun chooseInitialLevelOf(routes: com.nyx.nyxchat.domain.tor.FakeMediatorRouteRepository) = ChooseInitialPrivacyLevelUseCase(
        routes,
        mock<com.nyx.nyxchat.domain.push.repository.PushRegistrationRepository>(),
        com.nyx.nyxchat.domain.wake.usecase.SetStayConnectedUseCase(stayConnected),
    )

    /** A PIN: the vault's unlock has loaded the keys into the gate, then the login opens it. */
    private suspend fun AuthenticationStateManager.unlockAndLogin() {
        keyGate.load(testKeys())
        onLoginSuccess()
    }

    private suspend fun AuthenticationStateManager.unlockAndCompleteSetup() {
        keyGate.load(testKeys())
        onSetupCompleted()
    }

    /**
     * Opens a fully authenticated session the way a returning user does: setup is completed, the
     * PIN is entered, and the login's Navia initialise and notification permission request run to
     * completion.
     */
    private suspend fun TestScope.signIn(target: AuthenticationStateManager = manager) {
        target.setSetupCompletedState(true)
        target.unlockAndLogin()
        advanceUntilIdle()
        assertTrue(target.isFullyAuthenticated())
    }

    /** Records [AuthenticationStateManager.isAuthenticated] at each disconnect. */
    private fun recordAuthenticatedAtDisconnect(): List<Boolean> {
        val seen = mutableListOf<Boolean>()
        disconnectWebSocketUseCase.stub {
            onBlocking { invoke() } doSuspendableAnswer {
                seen += manager.isAuthenticated.value
                Result.Success(Unit)
            }
        }
        return seen
    }

    private fun assertNoErrorLogs() {
        val errors = ShadowLog.getLogsForTag(TAG).filter { it.type == Log.ERROR }
        assertEquals("Expected no error log, got ${errors.map { it.msg }}", emptyList<String>(), errors.map { it.msg })
    }

    @Test
    fun `should end the session of an abandoned setup with the setup state already back, without waiting for the push registration`() = runTest {
        // Given
        val pushRemoved = CompletableDeferred<Unit>()
        removePushRegistration.stub { onBlocking { invoke() } doSuspendableAnswer { pushRemoved.await() } }
        signIn()
        val setupAtDisconnect = mutableListOf<Boolean>()
        disconnectWebSocketUseCase.stub {
            onBlocking { invoke() } doSuspendableAnswer {
                setupAtDisconnect += manager.isSetupCompleted.value
                Result.Success(Unit)
            }
        }

        // When
        manager.onSetupAbandoned()

        // Then
        assertEquals(listOf(false), setupAtDisconnect)
        assertFalse(manager.isSetupCompleted.value)
        assertFalse(manager.isAuthenticated.value)
        verify(removePushRegistration).invoke()
        verify(naviaInitializer).cleanupOnLogout()
        pushRemoved.complete(Unit)
    }

    @Test
    fun `should not take the setup state from a session that is open`() = runTest {
        signIn()

        manager.setSetupCompletedState(false)

        assertTrue(manager.isSetupCompleted.value)
        assertTrue(manager.onLocked())
    }

    @Test
    fun `should set the setup state with a session start, so the session can lock`() = runTest {
        manager.unlockAndLogin()
        advanceUntilIdle()

        assertTrue(manager.isSetupCompleted.value)
        assertTrue(manager.onLocked())
    }

    @Test
    fun `should put the setup state back when a session start fails`() = runTest {
        databaseLock.stub { onBlocking { openForSession(any()) } doThrow IllegalStateException("sqlcipher") }

        runCatching { manager.unlockAndLogin() }
        advanceUntilIdle()

        assertFalse(manager.isSetupCompleted.value)
    }

    /** An [EngagedCallHook] whose call no longer holds the device and holds the session as long as a test says. */
    private class FakeEngagedCallHook : EngagedCallHook {
        val engaged = MutableStateFlow(false)
        override val isCallEngaged: StateFlow<Boolean> = MutableStateFlow(false)
        override val holdsSession: StateFlow<Boolean> = engaged
    }
}
