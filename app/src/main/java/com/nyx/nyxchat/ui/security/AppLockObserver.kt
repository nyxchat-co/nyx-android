package com.nyx.nyxchat.ui.security

import android.os.SystemClock
import androidx.annotation.VisibleForTesting
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import com.nyx.nyxchat.constants.AppConstants
import com.nyx.nyxchat.di.AppNavigation
import com.nyx.nyxchat.domain.auth.AuthenticationStateManager
import com.nyx.nyxchat.domain.auth.LockDeadlineCheck
import com.nyx.nyxchat.domain.auth.SessionUsableCheck
import com.nyx.nyxchat.domain.security.AppLockAlarm
import com.nyx.nyxchat.domain.security.AppLockAlarmHandler
import com.nyx.nyxchat.domain.security.AppLockPolicy
import com.nyx.nyxchat.domain.security.PresenceCheck
import com.nyx.nyxchat.domain.security.SessionLock
import com.nyx.nyxchat.domain.security.usecase.GetAppLockTimeoutUseCase
import com.nyx.nyxchat.ui.Destinations
import com.nyx.nyxchat.ui.navigation.NavigationHandler
import com.nyx.nyxchat.utils.logging.Logger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Locks the app at its lock deadline: the moment it has been in the background for the timeout
 * the user picked in Settings (`docs/protocols/push.md`, "What a woken app does").
 *
 * Threat model: see [AppLockPolicy]. This class is the Android-facing half — it owns the
 * clock, the process lifecycle subscription, the deadline timer and the navigation side effect;
 * [AppLockPolicy] owns the rule and stays framework-free so it can be unit tested exhaustively.
 * The lock itself, and the session close that follows it, are
 * [AuthenticationStateManager.onLocked]'s. The UI always locks at the deadline, whatever is on
 * screen, the recovery phrase included: the login screen replaces the stack. Only the close of
 * the keys and the session waits while a backup or a device transfer is running, so that work can
 * finish; showing the phrase is not work. A backup flow cut off by the lock starts over after the
 * PIN.
 *
 * Behaviour:
 * - [onStop] (dispatched by [ProcessLifecycleOwner] ~700ms after the last Activity stops, so
 *   configuration changes do not trigger it) records the monotonic time and arms the deadline
 *   timer. When the deadline passes, the timer locks the session and queues the login screen,
 *   while the app is still in the background.
 * - [onStart] cancels the timer and asks [AppLockPolicy] whether the deadline passed anyway -
 *   against the timeout read fresh on every check - which happens when the timer could not run
 *   in time. If it did, and the session is still open, it locks there and then. It is the
 *   deadline check of the foreground: `NyxChat` starts this observer before
 *   `WebSocketLivenessMonitor`, so the process lifecycle dispatches ON_START here first.
 * - [lockIfDeadlinePassed] ([LockDeadlineCheck]) is the same check for the mediator socket, which
 *   runs it before each dial attempt and each inbound frame, on its own threads.
 * - [checkLockDeadline] is the same check again for the entry points still to come, each calling
 *   it before anything else: step 7's `NyxMessagingService` and notification receivers, and
 *   calls' `CallActivity`. [isSessionUsable] is the predicate it leaves behind.
 *
 * The timer is a coroutine, so it runs only while the process does. [onStop] therefore also arms a
 * system alarm ([AppLockAlarm]) at the same deadline: the system starts or unfreezes the process
 * and [AppLockAlarmHandler] locks, so a process the system froze while it was cached, or a device
 * in deep sleep, closes the keys too, rather than holding them open until something wakes it. The
 * alarm is inexact (a late delivery in Doze, never an early one), and [onStart] and the lock
 * cancel it.
 *
 * The timer waits with `delay`, which counts on a clock that stops in deep sleep, while the
 * deadline is on elapsedRealtime, which counts through it. It therefore re-reads the clock at least
 * every [AppConstants.Security.APP_LOCK_DEADLINE_RECHECK_MS], so a device that slept past the
 * deadline locks soon after it wakes. Until then, [isSessionUsable] already reads false, and the
 * socket's own check locks first if a redial or a delivery comes sooner.
 *
 * Cases that deliberately do NOT lock:
 * - **First cold start.** `backgroundedAtElapsedMs` is null until the process has actually
 *   been backgrounded once, and [AppLockPolicy.shouldLock] returns false for null.
 * - **Onboarding.** [AuthenticationStateManager.isFullyAuthenticated] is false until Terms
 *   are accepted, so [AuthenticationStateManager.onLocked] finds no session, and backgrounding
 *   mid-setup returns the user to where they were.
 * - **Already on the login screen.** Reaching login means `isAuthenticated` is false, which
 *   fails the same guard — there is no session left to lock, and no redundant navigation
 *   event is queued. The same holds when the timer locked the session in the background: the
 *   login screen it queued is the one the foregrounding shows.
 *
 * Process death while backgrounded is not handled here: this observer's clock dies with the
 * process. A process restarted from the recents screen is not a cold start, though. Android hands
 * `MainActivity` the old process's saved state, and a restored back stack would override the start
 * destination. A new process opens on the start destination `NavigationViewModel` picks
 * (`Destinations.LOGIN` for a set-up install), with `isAuthenticated` false, because
 * `MainActivity.onCreate` hands `super.onCreate` only the state this process saved
 * ([ProcessInstanceState]) and follows no deep link in its intent ([LaunchIntents]).
 * `ProcessDeathRestoreTest` pins that on a stand-in activity, and `MainActivityRestoreWiringTest`
 * pins `MainActivity`'s calls.
 */
@Singleton
class AppLockObserver
@Inject
constructor(
    private val authenticationStateManager: AuthenticationStateManager,
    private val appLockPolicy: AppLockPolicy,
    @AppNavigation private val navigationHandler: NavigationHandler,
    private val getAppLockTimeoutUseCase: GetAppLockTimeoutUseCase,
    private val lockAlarm: AppLockAlarm,
    private val presenceCheck: PresenceCheck,
) : DefaultLifecycleObserver,
    LockDeadlineCheck,
    SessionUsableCheck,
    SessionLock {
    companion object {
        private const val TAG = "AppLockObserver"
    }

    /** The deadline timer's scope. It lives as long as the process, as this singleton does. */
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    /**
     * The monotonic clock the lock deadline is measured on: [SystemClock.elapsedRealtime] rather
     * than [System.currentTimeMillis]. The wall clock is user-settable, so an attacker holding the
     * device could wind it back and walk straight past the timeout. elapsedRealtime counts through
     * deep sleep and cannot be rewound; it resets on reboot, but a reboot kills the process and
     * the session with it. Tests set their own.
     */
    @VisibleForTesting
    internal var elapsedRealtimeMs: () -> Long = SystemClock::elapsedRealtime

    /**
     * [elapsedRealtimeMs] at the moment the process was last backgrounded, or null while it is in
     * the foreground or has not been backgrounded yet.
     */
    @Volatile
    private var backgroundedAtElapsedMs: Long? = null

    /** The timer armed by the last [onStop]. Touched on the main thread only. */
    private var deadlineTimer: Job? = null

    @Volatile
    private var isObserving = false

    /**
     * `sessionUsable` (`docs/protocols/push.md`, "What a woken app does"): Navia is open, the session is authenticated
     * and not locked, and the lock deadline has not passed. It reads false past the deadline even
     * before any lock ran, as when the timer of a frozen process has not fired yet. The one
     * predicate for work that uses the open keys outside a screen the user is looking at.
     *
     * Safe to read from any thread.
     */
    val isSessionUsable: Boolean
        get() = authenticationStateManager.isSessionOpen() && !isDeadlinePassed(backgroundedAtElapsedMs)

    /**
     * The deadline check for the entry points still to come, each running it before anything else
     * (`docs/protocols/push.md`, "What a woken app does"; see the class comment). When the deadline has passed but no
     * lock ran yet, because the timer could not run in time, it locks now: the session is locked
     * when this returns, the login screen is queued, and the close follows.
     *
     * Safe to call from any thread.
     *
     * @return [isSessionUsable] after the check.
     */
    fun checkLockDeadline(): Boolean {
        lockIfOverdue()
        return isSessionUsable
    }

    /** [checkLockDeadline], for the transfer jobs ([SessionUsableCheck]). */
    override fun checkSessionUsable(): Boolean = checkLockDeadline()

    /**
     * The mediator socket's deadline check ([LockDeadlineCheck]): it locks the way
     * [checkLockDeadline] does, and reports whether the session is closing after a lock rather
     * than whether it is usable, so a dial at login, with Navia still opening, goes ahead.
     *
     * Safe to call from any thread.
     */
    override fun lockIfDeadlinePassed(): Boolean {
        lockIfOverdue()
        return authenticationStateManager.isClosingAfterLock()
    }

    /**
     * Starts observing the process lifecycle, and locks a session whose database turns out damaged
     * ([AuthenticationStateManager.chatsDamaged]). Idempotent; call once from the Application.
     *
     * Must be called from the main thread — [ProcessLifecycleOwner] enforces that.
     */
    fun start() {
        if (isObserving) return
        isObserving = true
        ProcessLifecycleOwner.get().lifecycle.addObserver(this)
        scope.launch { lockWhenChatsAreDamaged() }
    }

    /** Waits for the session too: the damage may show before the PIN's start has turned it on, and there is nothing to lock then. */
    @VisibleForTesting
    internal suspend fun lockWhenChatsAreDamaged() {
        combine(
            authenticationStateManager.chatsDamaged,
            authenticationStateManager.isAuthenticated,
            authenticationStateManager.isSetupCompleted,
        ) { damaged, authenticated, setUp -> damaged && authenticated && setUp }
            .collect { if (it) lock() }
    }

    override fun onStop(owner: LifecycleOwner) {
        val backgroundedAt = elapsedRealtimeMs()
        backgroundedAtElapsedMs = backgroundedAt
        armDeadlineTimer(backgroundedAt)
        armLockAlarm(backgroundedAt)
    }

    override fun onStart(owner: LifecycleOwner) {
        deadlineTimer?.cancel()
        deadlineTimer = null
        lockAlarm.cancel()

        // The presence check's look at the clocks: past the deadline it erases, inside the reminder window it locks
        presenceCheck.onForeground()

        val backgroundedAt = backgroundedAtElapsedMs
        // Consume it either way: once we are in the foreground the clock restarts from the
        // next onStop, so a short trip away cannot accumulate against an earlier long one.
        backgroundedAtElapsedMs = null

        if (!isDeadlinePassed(backgroundedAt)) return

        lock()
    }

    /**
     * Locks at the deadline of the trip to the background that began at [backgroundedAt].
     *
     * The time left is read from the policy on every pass, against the timeout as it is then, and
     * each wait is capped at [AppConstants.Security.APP_LOCK_DEADLINE_RECHECK_MS] (see the class
     * comment). [onStart] cancels the timer; a lock it reaches after another entry point already
     * locked does nothing.
     */
    private fun armDeadlineTimer(backgroundedAt: Long) {
        deadlineTimer?.cancel()
        deadlineTimer = scope.launch {
            while (true) {
                val left = appLockPolicy.timeUntilLock(backgroundedAt, elapsedRealtimeMs(), timeoutMs())
                if (left == 0L) break
                delay(minOf(left, AppConstants.Security.APP_LOCK_DEADLINE_RECHECK_MS))
            }
            lock()
        }
    }

    /**
     * Asks the system to wake the process at the deadline of the trip to the background that began
     * at [backgroundedAt], when a session is open to lock. The timer above is a coroutine: a
     * process the system has frozen, or the device in deep sleep, runs none, and the keys would
     * stay open in its memory until something else woke it. The alarm is kept by the system, so
     * the lock runs at the deadline (a few minutes late at most, in Doze) whatever the process is
     * doing ([AppLockAlarmHandler]). The deadline is read from the policy against the timeout as
     * it is now, as the timer reads it.
     */
    private fun armLockAlarm(backgroundedAt: Long) {
        if (!authenticationStateManager.isFullyAuthenticated()) return
        val now = elapsedRealtimeMs()
        lockAlarm.arm(now + appLockPolicy.timeUntilLock(backgroundedAt, now, timeoutMs()))
    }

    /**
     * Locks now when the deadline of the current trip to the background has passed. In the
     * foreground it reads neither the clock nor the timeout: the socket runs this on every inbound
     * frame.
     */
    private fun lockIfOverdue() {
        val backgroundedAt = backgroundedAtElapsedMs ?: return
        if (isDeadlinePassed(backgroundedAt)) lock()
    }

    private fun isDeadlinePassed(backgroundedAt: Long?): Boolean = appLockPolicy.shouldLock(backgroundedAt, elapsedRealtimeMs(), timeoutMs())

    /**
     * The user's choice, read on every check rather than cached: Settings can shorten the timeout
     * while the app is running, and a stale longer value would keep the session unlocked past the
     * point the user asked for.
     */
    private fun timeoutMs(): Long = getAppLockTimeoutUseCase().millis

    override fun lockNow() = lock()

    private fun lock() {
        // Lock first, synchronously: a second check that reaches the deadline, from the timer or
        // another entry point, then finds the session locked and queues no second navigation.
        if (!authenticationStateManager.onLocked()) return

        Logger.i(TAG, "App locked")
        // The lock has run; the alarm that was to cause it has nothing left to do
        lockAlarm.cancel()

        // navigateAndClearStack only offers an event on a channel, so it returns immediately. In
        // the foreground the authenticated screen is replaced on this frame; in the background
        // the event waits until the activity is started again, so the login screen is what the
        // user comes back to. The cleanups and the close run after this, on the main thread; the
        // close waits for a running backup or transfer ([AuthenticationStateManager]), the screen
        // does not.
        navigationHandler.navigateAndClearStack(Destinations.LOGIN)
    }
}
