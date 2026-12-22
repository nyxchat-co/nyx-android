package com.nyx.nyxchat.ui.security

import com.nyx.nyxchat.constants.AppConstants
import com.nyx.nyxchat.domain.auth.AuthenticationStateManager
import com.nyx.nyxchat.domain.security.AppLockAlarm
import com.nyx.nyxchat.domain.security.AppLockPolicy
import com.nyx.nyxchat.domain.security.AppLockTimeout
import com.nyx.nyxchat.domain.security.PresenceCheck
import com.nyx.nyxchat.domain.security.usecase.GetAppLockTimeoutUseCase
import com.nyx.nyxchat.ui.Destinations
import com.nyx.nyxchat.ui.navigation.NavigationHandler
import com.nyx.nyxchat.util.MainDispatcherRule
import kotlinx.coroutines.ExperimentalCoroutinesApi
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.eq
import org.mockito.kotlin.inOrder
import org.mockito.kotlin.isNull
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.whenever

/**
 * Unit tests for [AppLockObserver]'s wiring at the foregrounding.
 *
 * The clock and the deadline timer are not exercised here - [AppLockPolicy] owns the timing rule
 * and has its own exhaustive tests, and [AppLockDeadlineTest] drives the timer, the entry-point
 * check and the lock's two halves on a test clock. What matters at this level is who gets asked,
 * in what order, and which guards suppress the lock. The timer each `onStop` arms never runs,
 * because no test advances the scheduler.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class AppLockObserverTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val authenticationStateManager: AuthenticationStateManager = mock()
    private val appLockPolicy: AppLockPolicy = mock()
    private val navigationHandler: NavigationHandler = mock()
    private val getAppLockTimeoutUseCase: GetAppLockTimeoutUseCase = mock()
    private val lockAlarm: AppLockAlarm = mock()

    private val lifecycleOwner: androidx.lifecycle.LifecycleOwner = mock()

    private fun observer() = AppLockObserver(
        authenticationStateManager,
        appLockPolicy,
        navigationHandler,
        getAppLockTimeoutUseCase,
        lockAlarm,
        mock<PresenceCheck>(),
    )

    private fun givenPolicySays(shouldLock: Boolean) {
        whenever(appLockPolicy.shouldLock(anyOrNull(), any(), any())).thenReturn(shouldLock)
    }

    @Before
    fun setUp() {
        // Unless a test says otherwise, the user is on the shipped default.
        whenever(getAppLockTimeoutUseCase()).thenReturn(AppLockTimeout.ONE_MINUTE)
    }

    @Test
    fun `should lock the session and navigate to login when the timeout has elapsed`() {
        // Given a backgrounded session that has timed out
        givenPolicySays(true)
        whenever(authenticationStateManager.onLocked()).thenReturn(true)
        val observer = observer()

        // When the process is backgrounded and comes back
        observer.onStop(lifecycleOwner)
        observer.onStart(lifecycleOwner)

        // Then the session is locked, and the login screen replaces the back stack straight away
        val order = inOrder(authenticationStateManager, navigationHandler)
        order.verify(authenticationStateManager).onLocked()
        order.verify(navigationHandler).navigateAndClearStack(eq(Destinations.LOGIN))
    }

    @Test
    fun `should not navigate when there is no session to lock`() {
        // Given onboarding is incomplete, the user is already sitting on the login screen, or the
        // deadline timer locked the session while the app was away
        givenPolicySays(true)
        whenever(authenticationStateManager.onLocked()).thenReturn(false)
        val observer = observer()

        // When
        observer.onStop(lifecycleOwner)
        observer.onStart(lifecycleOwner)

        // Then no redundant navigation event is queued
        verify(authenticationStateManager).onLocked()
        verifyNoInteractions(navigationHandler)
    }

    @Test
    fun `should not lock when the timeout has not elapsed`() {
        // Given a momentary trip away from the app
        givenPolicySays(false)
        val observer = observer()

        // When
        observer.onStop(lifecycleOwner)
        observer.onStart(lifecycleOwner)

        // Then
        verifyNoInteractions(navigationHandler)
        verify(authenticationStateManager, never()).onLocked()
    }

    @Test
    fun `should report no background timestamp on a cold start`() {
        // Given a process that has never been backgrounded
        givenPolicySays(false)
        val observer = observer()

        // When the first foreground event arrives with no preceding onStop
        observer.onStart(lifecycleOwner)

        // Then the policy is asked with a null timestamp, which never locks
        verify(appLockPolicy).shouldLock(isNull(), any(), any())
        verifyNoInteractions(navigationHandler)
    }

    @Test
    fun `should hand the policy the timeout the user chose in Settings`() {
        // Given the user shortened the window to 30 seconds
        givenPolicySays(false)
        whenever(getAppLockTimeoutUseCase()).thenReturn(AppLockTimeout.THIRTY_SECONDS)
        val observer = observer()

        // When
        observer.onStop(lifecycleOwner)
        observer.onStart(lifecycleOwner)

        // Then the persisted value is what the rule is evaluated against, not the constant
        verify(appLockPolicy).shouldLock(anyOrNull(), any(), eq(AppLockTimeout.THIRTY_SECONDS.millis))
    }

    @Test
    fun `should fall back to the shipped default when the user has never chosen a timeout`() {
        // Given the preference has never been written, so the use case returns the default
        givenPolicySays(false)
        whenever(getAppLockTimeoutUseCase()).thenReturn(AppLockTimeout.DEFAULT)
        val observer = observer()

        // When
        observer.onStop(lifecycleOwner)
        observer.onStart(lifecycleOwner)

        // Then
        verify(appLockPolicy).shouldLock(anyOrNull(), any(), eq(AppConstants.Security.APP_LOCK_TIMEOUT_MS))
    }

    @Test
    fun `should re-read the timeout on every foregrounding so a change in Settings takes effect`() {
        // Given a session that starts on the long window
        givenPolicySays(false)
        whenever(getAppLockTimeoutUseCase()).thenReturn(AppLockTimeout.FIFTEEN_MINUTES)
        val observer = observer()
        observer.onStop(lifecycleOwner)
        observer.onStart(lifecycleOwner)

        // When the user shortens it and backgrounds the app again
        whenever(getAppLockTimeoutUseCase()).thenReturn(AppLockTimeout.THIRTY_SECONDS)
        observer.onStop(lifecycleOwner)
        observer.onStart(lifecycleOwner)

        // Then the second evaluation uses the new, shorter value. Caching it at construction
        // would leave the session unlocked past the point the user asked for.
        verify(appLockPolicy).shouldLock(anyOrNull(), any(), eq(AppLockTimeout.FIFTEEN_MINUTES.millis))
        verify(appLockPolicy).shouldLock(anyOrNull(), any(), eq(AppLockTimeout.THIRTY_SECONDS.millis))
    }

    @Test
    fun `should clear the background timestamp after evaluating it`() {
        // Given a foreground round trip has already been evaluated
        givenPolicySays(false)
        val observer = observer()
        observer.onStop(lifecycleOwner)
        observer.onStart(lifecycleOwner)

        // When the app is foregrounded again without being backgrounded in between
        observer.onStart(lifecycleOwner)

        // Then the second evaluation starts from null rather than accumulating against the
        // earlier trip
        verify(appLockPolicy).shouldLock(isNull(), any(), any())
    }
}
