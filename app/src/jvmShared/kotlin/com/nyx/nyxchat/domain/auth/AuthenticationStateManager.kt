package com.nyx.nyxchat.domain.auth

import com.nyx.nyxchat.constants.AppConstants
import com.nyx.nyxchat.domain.attachment.repository.AttachmentTransferRepository
import com.nyx.nyxchat.domain.backup.BackupWorkHold
import com.nyx.nyxchat.domain.model.Result
import com.nyx.nyxchat.domain.notification.model.NotificationKind
import com.nyx.nyxchat.domain.notification.usecase.ClearIncomingNotificationsUseCase
import com.nyx.nyxchat.domain.notification.usecase.RequestNotificationPermissionUseCase
import com.nyx.nyxchat.domain.push.usecase.RemovePushRegistrationUseCase
import com.nyx.nyxchat.domain.tor.usecase.ChooseInitialPrivacyLevelUseCase
import com.nyx.nyxchat.domain.usecase.navia.NaviaInitializer
import com.nyx.nyxchat.domain.wake.repository.StayConnectedRepository
import com.nyx.nyxchat.domain.websocket.WebSocketInitializer
import com.nyx.nyxchat.domain.websocket.usecase.DisconnectWebSocketUseCase
import com.nyx.nyxchat.utils.logging.Logger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Provider
import javax.inject.Singleton
import kotlin.coroutines.cancellation.CancellationException

/**
 * Manages the global authentication state and coordinates Navia initialization.
 *
 * This class is responsible for:
 * - Tracking when user has completed setup
 * - Tracking when user has a valid session
 * - Triggering Navia initialization when both conditions are met
 * - Cleaning up Navia on logout, after the mediator socket is down and the inbound message in its
 *   handlers has finished
 * - Locking the session at the app-lock deadline and closing it right after, or, while a call is
 *   engaged, when the call ends (`docs/protocols/push.md`, "What a woken app does"; see [onLocked])
 * - Taking the push registration away at logout, while the mediator socket is still up
 * - Asking for the notification permission when Home shows, once per install
 * - Taking the account's message notifications out of the shade at logout, and not at the lock
 * - Handing the attachment transfers the PIN, once Navia is open, for their stale sweep and what
 *   is left unfinished, and stopping them at logout
 * - Opening the [KeyGate] at each PIN, whose unlock has loaded the data keys, and closing it when
 *   the session closes, which zeroes them
 * - Retiring the Keystore keys of a pre-vault install once Navia has opened with the migrated seed
 *
 * This ensures Navia is only available to authenticated users.
 *
 * [DisconnectWebSocketUseCase] comes through a [Provider] on purpose. The Application
 * field-injects AppLockObserver, which needs this class, inside `super.onCreate()`, before
 * SQLCipher's native library is loaded. An eager use case would build WebSocketManager and,
 * through it, the database with its passphrase derivation right there, on the main thread, the
 * very thing WebSocketLivenessMonitor's `dagger.Lazy` exists to avoid. The Provider defers that
 * to the first logout or lock. The [AppLockCleanup] set comes through a [Provider] for the same
 * reason: a cleanup may hold the database, and the set is built at the first lock. So does
 * [RemovePushRegistrationUseCase], whose registrar reaches the socket, built at the first logout,
 * and [AttachmentTransferRepository], whose queue is in the database, built at the first PIN.
 * [RequestNotificationPermissionUseCase], [ClearIncomingNotificationsUseCase], [EngagedCallHook]
 * and [KeyGate] are injected directly: building them touches no file, no key and no Firebase API.
 *
 * Nothing here asks Firebase for a token. The push registrar does, on a connection whose session
 * lists `push/1`, and replaces the install's token before its first registration
 * (`docs/protocols/push.md`, "What a woken app does").
 */
@Singleton
class AuthenticationStateManager
@Inject
constructor(
    private val naviaInitializer: NaviaInitializer,
    private val disconnectWebSocketUseCase: Provider<DisconnectWebSocketUseCase>,
    private val removePushRegistration: Provider<RemovePushRegistrationUseCase>,
    private val requestNotificationPermission: RequestNotificationPermissionUseCase,
    private val clearIncomingNotifications: ClearIncomingNotificationsUseCase,
    private val engagedCallHook: EngagedCallHook,
    private val appLockCleanups: Provider<Set<@JvmSuppressWildcards AppLockCleanup>>,
    private val attachmentTransfers: Provider<AttachmentTransferRepository>,
    private val keyGate: KeyGate,
    private val databaseLock: DatabaseLock,
    private val workHold: BackupWorkHold,
    private val stayConnected: StayConnectedRepository,
    private val chooseInitialLevel: Provider<ChooseInitialPrivacyLevelUseCase>,
    private val webSocketInitializer: Provider<WebSocketInitializer>,
) : SessionOpenWaiting {
    companion object {
        private const val TAG = "AuthStateManager"

        /**
         * The waits before each new attempt at opening Navia after a PIN's initialise failed. Three
         * retries ride out a storage or Keystore that is busy for a few seconds; a failure past them
         * is shown ([naviaInitFailed]) and left to the person's retry.
         */
        internal val NAVIA_INIT_RETRY_DELAYS_MS = listOf(2_000L, 5_000L, 15_000L)
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    /**
     * Runs a lock's cleanups and the close that follows them ([lockTeardown]). A scope of its own
     * because the close cancels [scope]'s children, and would cancel itself there. Like [scope] it
     * lives as long as the process; the main thread is where the cleanups start, and the close's
     * blocking Navia teardown moves itself to IO inside NaviaManager.
     */
    private val lockScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    /**
     * Serialises the moves of the session: a PIN ([startSession]), a logout, and the close after a
     * lock. Without it, a PIN entered while a deferred close is tearing the session down could see
     * `isAuthenticated` turn true and then false again behind the chat list.
     */
    private val sessionMutex = Mutex()

    /** The cleanups and close of the current lock, until the next PIN or logout cancels them. */
    @Volatile
    private var lockTeardown: Job? = null

    /**
     * Completes when the close of the current lock has ended ([awaitLockClose]): the session is
     * down, the database has dropped its passphrase and Navia is closed, or a PIN or a logout
     * cancelled the close, or there was nothing left to close. The cleanups the lock started
     * alongside it are not waited for.
     */
    @Volatile
    private var lockClosed: CompletableDeferred<Unit>? = null

    /** The run of attempts at opening Navia that a PIN started, while it lasts. */
    private var naviaInitJob: Job? = null

    private val _naviaInitFailed = MutableStateFlow(false)

    /**
     * True when the PIN's attempts at opening Navia, retries included, all failed: the session is
     * unlocked and unusable, and nothing else says why. It turns false when a retry starts
     * ([retryNaviaInitialization]), a lock or a logout, and stays false after a good open.
     */
    val naviaInitFailed: StateFlow<Boolean> = _naviaInitFailed.asStateFlow()

    private val _isSetupCompleted = MutableStateFlow(false)
    val isSetupCompleted: StateFlow<Boolean> = _isSetupCompleted.asStateFlow()

    /**
     * True from a PIN until the session closes: at logout, and after the app lock, at once or once
     * an engaged call ends. WebSocketInitializer connects and disconnects the socket on it.
     */
    private val _isAuthenticated = MutableStateFlow(false)
    val isAuthenticated: StateFlow<Boolean> = _isAuthenticated.asStateFlow()

    /**
     * True from the app-lock deadline ([onLocked]) until the next PIN or logout. While it is true
     * the session is not usable and the UI is generic, even while an engaged call keeps
     * `isAuthenticated` true and the socket and Navia open.
     */
    private val _isLocked = MutableStateFlow(false)
    val isLocked: StateFlow<Boolean> = _isLocked.asStateFlow()

    private val _chatsDamaged = MutableStateFlow(false)

    /**
     * True from the moment a query of the open session finds the database damaged until the next
     * PIN. The session is locked on it, and the login screen says why. Once in a process: a second
     * lock over the same page would keep the user from everything that still reads, a backup included.
     */
    val chatsDamaged: StateFlow<Boolean> = _chatsDamaged.asStateFlow()

    private val damageShown = AtomicBoolean(false)

    /**
     * Called when the user completes the ENTIRE setup flow (after accepting Terms).
     * This happens after: Welcome → PIN Setup → Privacy level → Appearance → Biometrics → About You → Terms & Conditions
     *
     * A phone with no privacy level (an archive that carried none) takes Maximum here, so setup never
     * completes without one.
     *
     * @throws IllegalStateException when no level could be stored; setup is not complete then
     */
    suspend fun onSetupCompleted() {
        Logger.d(TAG, "Setup completed - user accepted Terms & Conditions")
        // Non-cancellable for the reason given at onLoginSuccess.
        withContext(NonCancellable) {
            sessionMutex.withLock {
                check(chooseInitialLevel.get().ensureChosen()) { "No privacy level could be stored" }
                startSession(returning = false)
            }

            initializeNaviaIfNeeded()
        }
    }

    /**
     * Called when the user successfully logs in with PIN or biometrics.
     *
     * A PIN that was accepted opens the session whatever becomes of the caller. The start waits on
     * [sessionMutex] while the close of a lock still holds it, and a caller's scope can end in that
     * wait: LogInViewModel's is cleared once the navigation to HOME pops LOGIN. A start cut short
     * there would leave HOME with no session and no lock, and every later deadline would find no
     * session to lock. So the whole start runs as [NonCancellable]: the session, then the Navia
     * initialise (with the attachment transfers' PIN after it), which launches on [scope], where the
     * next lock can still cancel it, and the start does not wait for it.
     */
    suspend fun onLoginSuccess() {
        Logger.d(TAG, "Login successful")
        withContext(NonCancellable) {
            sessionMutex.withLock { startSession(returning = true) }

            initializeNaviaIfNeeded()
        }
    }

    /**
     * Opens the vault and starts the session as one step under [sessionMutex]: [unlock] runs the
     * PIN or biometric unlock, which loads the data keys into the [KeyGate], and when [opened] says
     * it succeeded the session starts before the mutex is released ([startSession]), then Navia
     * initialises as at [onLoginSuccess].
     *
     * The unlock is inside the mutex because a lock's teardown closes the gate and zeroes its keys
     * under the same mutex ([endSession]): were the keys loaded first, a teardown that got the
     * mutex between the unlock and the start would zero them, and the start would find no keys. A
     * teardown that waits for this one finds the session unlocked and does nothing; one that wins
     * the mutex finishes first and the unlock then loads the keys again. A failed unlock leaves
     * the teardown to run when it gets the mutex.
     *
     * Runs as [NonCancellable] for the reason given at [onLoginSuccess].
     *
     * [wanted] is asked once the unlock has succeeded. False, from a PIN pad that has gone meanwhile, starts no session and leaves a
     * locked one locked; the keys the unlock loaded are dropped, unless a session still holds them.
     *
     * @return what [unlock] returned
     */
    suspend fun <T> unlockAndStartSession(
        unlock: suspend () -> T,
        opened: (T) -> Boolean,
        wanted: () -> Boolean = { true },
    ): T = withContext(NonCancellable) {
        var started = false
        val outcome = sessionMutex.withLock {
            val result = unlock()
            if (opened(result)) {
                if (wanted()) {
                    startSession(returning = true)
                    started = true
                } else if (!_isAuthenticated.value) {
                    keyGate.close()
                }
            }
            result
        }
        if (started) {
            Logger.d(TAG, "Login successful")
            initializeNaviaIfNeeded()
        }
        outcome
    }

    /**
     * Called when the user logs out.
     * This triggers Navia cleanup to match RN behavior.
     *
     * A lock that is waiting for an engaged call to end is dropped: the logout closes the session
     * itself, once. The attachment transfers stop first, as at the lock
     * ([stopAttachmentTransfersAtLogout]). The push registration goes next, while the socket is
     * still up ([removePushRegistrationAtLogout]). The mediator socket goes down before Navia is
     * closed; see [endSession].
     *
     * "New message" and "New connection" belong to the account that
     * logs out, so they leave the shade with it. They are taken out after the session has ended, so
     * one posted while the socket was still going down goes too, and they go even when the end
     * throws or its caller is cancelled. Only the logout takes them out; the lock leaves them
     * ([onSessionClosed]).
     */
    suspend fun onLogout() {
        Logger.d(TAG, "User logged out")
        sessionMutex.withLock {
            cancelLockTeardown()
            _isLocked.value = false
            try {
                stopRunningWork()
                stopAttachmentTransfersAtLogout()
                removePushRegistrationAtLogout()
                forgetWakeStreamAtLogout()
                endSession(event = "logout")
            } finally {
                clearIncomingNotifications(NotificationKind.entries.toSet())
            }
        }
    }

    /**
     * Called when the join of a linked device is given up after [onSetupCompleted] opened its session: the session ends as at a
     * logout, and the setup state goes back just before the session turns unauthenticated, since a session that is open without it cannot lock. The push registration is
     * taken away on [lockScope] and not waited for, so neither the way back to the start screen nor the wipe of the keys depends on
     * the network. A registration the network let stand is left to the cleanup the push state owes ([PushRegistrar.removeRegistration]).
     */
    suspend fun onSetupAbandoned() {
        withContext(NonCancellable) {
            lockScope.launch(start = CoroutineStart.UNDISPATCHED) { removePushRegistrationAtLogout() }
            sessionMutex.withLock {
                cancelLockTeardown()
                _isLocked.value = false
                try {
                    stopRunningWork()
                    stopAttachmentTransfersAtLogout()
                    forgetWakeStreamAtLogout()
                    // Directly before the session turns unauthenticated, with no suspension between: no start check can read it set after that
                    _isSetupCompleted.value = false
                    endSession(event = "abandoned setup")
                } finally {
                    clearIncomingNotifications(NotificationKind.entries.toSet())
                }
            }
        }
    }

    /** A backup write or device transfer must not outlive the account it reads: it is stopped, and waited for, before the session ends. */
    private suspend fun stopRunningWork() {
        withContext(NonCancellable) {
            try {
                workHold.stopAll()
            } catch (e: Exception) {
                Logger.e(TAG, "Running work not stopped at logout: ${e.javaClass.simpleName}")
            }
        }
    }

    /**
     * Stops the attachment transfers ([AttachmentTransferRepository.stopAtLogout], `docs/protocols/attachments.md`, "On the device"):
     * the lock's cleanup stops them at the lock, and a logout is the other end of a session,
     * so no chunk goes up and no row is written once it has begun. It runs to its end whatever
     * becomes of the logout's caller, like the push removal after it, so the session end always
     * follows. A failure is logged by its type and does not stop the logout.
     */
    private suspend fun stopAttachmentTransfersAtLogout() {
        withContext(NonCancellable) {
            try {
                attachmentTransfers.get().stopAtLogout()
            } catch (e: Exception) {
                // The type only: a throwable passed to Logger skips its sanitiser.
                Logger.e(TAG, "Attachment transfers not stopped at logout: ${e.javaClass.simpleName}")
            }
        }
    }

    /**
     * Stops the stay-connected service and drops the wake keys, which belong to the account that
     * logged out: its mailboxes must not go on raising "New message" for it. The next session starts
     * the service again at the Maximum level. A failure is logged by its type and does not stop the logout.
     */
    private suspend fun forgetWakeStreamAtLogout() {
        withContext(NonCancellable) {
            try {
                stayConnected.forget()
            } catch (e: Exception) {
                Logger.e(TAG, "Wake stream not stopped at logout: ${e.javaClass.simpleName}")
            }
        }
    }

    /**
     * Takes this install's push registration away (`docs/protocols/push.md`, "Registration"): `push-unregister`
     * while the socket is up, then the FCM token, the Firebase Installation, both device push keys
     * and the push state, whatever the mediator answered. It runs to its end whatever becomes of
     * the logout's caller, so the session end that follows it always runs, and it is bounded by the
     * registrar's own wait. A failure is logged by its type and does not stop the logout.
     */
    private suspend fun removePushRegistrationAtLogout() {
        withContext(NonCancellable) {
            try {
                removePushRegistration.get()()
            } catch (e: Exception) {
                // The type only: a throwable passed to Logger skips its sanitiser.
                Logger.e(TAG, "Push registration not removed at logout: ${e.javaClass.simpleName}")
            }
        }
    }

    /**
     * The first half of the app lock (`docs/protocols/push.md`, "What a woken app does"): the lock deadline has passed.
     *
     * Synchronous, so the caller can tell at once whether the session was still open, and so every
     * later caller sees [isLocked] and gets false. It
     * - marks the session locked, so [isSessionOpen] is false from here on;
     * - cancels what a PIN launched and has not finished: the Navia initialise, with the attachment
     *   transfers' PIN after it, and the notification permission request. Cancelled here rather
     *   than in the close, so an initialise queued before the close never starts;
     * - starts the [AppLockCleanup] set and, without waiting for it to finish, [onSessionClosed]:
     *   at once, or, while [EngagedCallHook.holdsSession] or [BackupWorkHold.isActive] is true, the moment both turn false. A PIN
     *   entered or a logout in the meantime drops that close, and any cleanup still running.
     *
     * The message notifications stay in the shade through the lock, its cleanups and its close
     * ([onSessionClosed]); only [onLogout] takes them out.
     *
     * Switching the UI to the login screen is the caller's half: AppLockObserver navigates when
     * this returns true.
     *
     * Safe to call from any thread.
     *
     * @return true when this call locked the session; false when no session is open (onboarding,
     *   the login screen, a closed session) or it is locked already.
     */
    fun onLocked(): Boolean {
        if (!isFullyAuthenticated()) return false
        if (!_isLocked.compareAndSet(expect = false, update = true)) return false

        Logger.i(TAG, "Session locked")
        cancelPendingNaviaInitialization()
        val closed = CompletableDeferred<Unit>()
        lockClosed = closed
        lockTeardown = lockScope.launch {
            try {
                startLockCleanups()
                closeSessionAfterLock()
            } finally {
                closed.complete(Unit)
            }
        }
        return true
    }

    /**
     * Suspends until the close of the last lock has ended, which is later than `isAuthenticated`
     * turning false: [endSession] flips it first, and the socket, the database passphrase and
     * Navia go down after. Returns at once when no lock ran, or its close has ended. For the lock
     * alarm, whose broadcast must not finish, and let the CPU sleep, with the keys still in memory.
     */
    suspend fun awaitLockClose() {
        lockClosed?.await()
    }

    /**
     * Starts every [AppLockCleanup] once, each as a child of the lock's teardown job, so a PIN or a
     * logout that cancels the teardown cancels the cleanups still running too. Returns without
     * waiting for them (R7: the close follows the lock at once). Each one starts undispatched: its
     * work up to its first suspension (cancelling jobs, releasing players, clearing caches) runs
     * here, before the close, and its suspending rest runs alongside the close.
     *
     * A cleanup that throws is logged by its type and stops neither the others nor the close. So is
     * one that throws a [CancellationException] of its own, such as a timeout inside it, while the
     * teardown is still active; the teardown's own cancellation ends it quietly. A set that cannot
     * be built is logged the same way, and the close still runs.
     */
    private fun CoroutineScope.startLockCleanups() {
        val cleanups = try {
            appLockCleanups.get()
        } catch (e: Exception) {
            // The type only: a throwable passed to Logger skips its sanitiser.
            Logger.w(TAG, "App lock cleanups unavailable: ${e.javaClass.simpleName}")
            return
        }
        Logger.i(TAG, "App lock cleanups started: ${cleanups.size}")
        for (cleanup in cleanups) {
            launch(start = CoroutineStart.UNDISPATCHED) {
                try {
                    cleanup.onLocked()
                } catch (e: CancellationException) {
                    // ensureActive rethrows when the teardown itself was cancelled, by a PIN or a
                    // logout. Otherwise the exception is the cleanup's own, such as its timeout.
                    ensureActive()
                    Logger.w(TAG, "App lock cleanup failed: ${e.javaClass.simpleName}")
                } catch (e: Exception) {
                    // The type only: a throwable passed to Logger skips its sanitiser.
                    Logger.w(TAG, "App lock cleanup failed: ${e.javaClass.simpleName}")
                }
            }
        }
    }

    /**
     * Closes the session after a lock once no call is engaged and no backup or transfer is running.
     *
     * A PIN or a logout cancels the teardown job under [sessionMutex], so it either closes before
     * they run or not at all. The checks inside the lock catch a PIN or logout that ran before the
     * job was recorded in [lockTeardown].
     */
    private suspend fun closeSessionAfterLock() {
        // One wait over both: a backup that ends while a call is engaged, or the reverse, must not
        // be waited out twice in sequence, and a hold taken while the other was waited for counts.
        val busy = combine(engagedCallHook.holdsSession, workHold.isActive) { call, work -> call || work }
        if (busy.first()) Logger.i(TAG, "Session close deferred while a call is engaged or a backup or transfer runs")
        busy.first { stillBusy -> !stillBusy }

        sessionMutex.withLock {
            if (!_isLocked.value || !_isAuthenticated.value) return
            onSessionClosed()
        }
    }

    /**
     * The second half of the app lock (`docs/protocols/push.md`, "What a woken app does"): the session closes. It follows
     * [onLocked] at once, except while a call is engaged ([closeSessionAfterLock]). Main-lane
     * deliveries keep being stored and receipted until this runs, and none after it: [endSession]
     * takes the socket down before Navia is closed.
     *
     * The message notifications stay: what arrived before the lock, or arrives over the socket
     * until it is down, waits in the shade until the user is past the PIN and on the list that
     * shows it (`docs/protocols/push.md`, "What a woken app does").
     *
     * The [KeyGate] closes here ([endSession]): from now on no key is derived and a closed Navia is
     * not opened again, until the next PIN. A message whose handlers are running as the socket
     * goes down still finishes, on the Navia that is still open ([awaitInboundHandlers]).
     *
     * The database closes below Room ([DatabaseLock]): its open helper drops the SQLCipher
     * passphrase here, after the wait for the inbound handlers (a message whose journal row is
     * written and whose handlers are cut off stays PENDING and runs again at the next session start),
     * and the next query fails with the gate's refusal until the next PIN.
     */
    private suspend fun onSessionClosed() {
        Logger.d(TAG, "Session closed after the app lock")
        endSession(event = "session close")
    }

    /**
     * Ends the session for a logout or after a lock: `isAuthenticated` turns false, the [KeyGate]
     * closes and zeroes the data keys, what a PIN launched is cancelled, the mediator socket goes down ([endSocketSession]),
     * the message whose handlers are running finishes ([awaitInboundHandlers]), and then Navia is
     * closed. The gate closes before the socket and Navia, so a dial, a pending initialise or a
     * message handler still running past this point cannot open Navia again.
     */
    private suspend fun endSession(event: String) {
        _isAuthenticated.value = false
        keyGate.close()

        cancelPendingNaviaInitialization()
        val disconnectWebSocket = disconnectWebSocketUseCase.get()
        endSocketSession(disconnectWebSocket)
        awaitInboundHandlers(disconnectWebSocket)

        // After the handlers, which write to the database, and before Navia closes: the database
        // drops its passphrase, and the next query waits for a PIN
        closeDatabase(event)

        try {
            naviaInitializer.cleanupOnLogout()
            Logger.d(TAG, "✅ Navia cleaned up on $event")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // The type only: a throwable passed to Logger skips its sanitiser.
            Logger.e(TAG, "❌ Error cleaning up Navia on $event: ${e.javaClass.simpleName}")
        }
    }

    private suspend fun closeDatabase(event: String) {
        try {
            databaseLock.closeForLock()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.e(TAG, "❌ Error closing the database for $event: ${e.javaClass.simpleName}")
        }
    }

    /**
     * Opens the session at a PIN: drops the lock of the previous session, with a close it may
     * still be waiting to run, opens the [KeyGate] and turns `isAuthenticated` true. Called under
     * [sessionMutex]. The gate opens first because WebSocketInitializer dials as soon as
     * `isAuthenticated` turns true, and the dial packs its AUTH frame with a lazy Navia open.
     * A database that does not open closes the gate again and gives its passphrase back. The
     * session stays unauthenticated, and one that a call had kept open past the lock ends.
     *
     * The message handlers are registered here too, whichever screen took the PIN: the call screen dials by itself, in a process that may
     * never have built [WebSocketInitializer].
     *
     * Every PIN flow comes through here: the login PIN and biometrics ([onLoginSuccess]), the end of
     * setup ([onSetupCompleted]), and any later PIN pad that calls [onLoginSuccess]. The setup state turns
     * true with the start and goes back to what it was when the start fails.
     *
     * @param returning a login, whose database must be there already. It is looked for before the gate
     *   opens, as the first query past the gate would make an empty one.
     */
    private suspend fun startSession(returning: Boolean) {
        cancelLockTeardown()
        _isLocked.value = false
        _chatsDamaged.value = false
        // A session that is open with no setup state never locks, so every start sets it
        val setupBefore = _isSetupCompleted.value
        _isSetupCompleted.value = true
        try {
            if (returning) databaseLock.requireFile()
            keyGate.open()
            databaseLock.openForSession(onDamaged = { if (damageShown.compareAndSet(false, true)) _chatsDamaged.value = true })
        } catch (e: Throwable) {
            _isSetupCompleted.value = setupBefore
            if (_isAuthenticated.value) {
                // The session a call, a backup or a transfer had kept: the PIN cancelled its close
                endSession(event = "refused start")
            } else {
                keyGate.close()
                // The open that failed left the passphrase with the database
                closeDatabase(event = "refused start")
            }
            throw e
        }
        _isAuthenticated.value = true
        // After the flag: an initializer built before it would first see a closed session, and take down the socket a call dials now
        webSocketInitializer.get().registerHandlers()
    }

    private fun cancelLockTeardown() {
        lockTeardown?.cancel()
        lockTeardown = null
    }

    /**
     * Takes the mediator socket down before Navia is closed.
     *
     * WebSocketInitializer also disconnects once it sees `isAuthenticated` turn false, but it does
     * so from its own collector, which can run before or after Navia is closed. A dial or an ACK
     * pack in that window would reopen Navia behind the login screen.
     *
     * `disconnect()` is synchronous and idempotent. It retires the connection, so WebSocketManager
     * drops that connection's queued frames unrecorded and unACKed and suppresses their ACKs, and
     * it cancels the dial and the liveness probe. So nothing on the socket path reopens Navia once
     * it is closed. The collector's later disconnect is a harmless repeat.
     *
     * A failed disconnect does not stop the Navia cleanup: a lock must close Navia either way.
     *
     * This assumes the collector sees `isAuthenticated` turn false before it turns true again. It
     * keeps only its own `distinctUntilChanged` view of the flag, so if a false and the next true
     * were conflated before it ran, it would not reconnect the socket this function took down,
     * and nothing else would: WebSocketManager does not redial a socket it was told to
     * disconnect. Entering the PIN or passing biometrics takes far longer than the collector
     * needs to react on IO, so the two flips cannot conflate today.
     */
    private suspend fun endSocketSession(disconnectWebSocket: DisconnectWebSocketUseCase) {
        when (disconnectWebSocket()) {
            is Result.Error -> Logger.w(TAG, "Socket disconnect failed before Navia cleanup")
            else -> Unit
        }
    }

    /**
     * Waits, for at most [AppConstants.WebSocket.SESSION_CLOSE_INBOUND_WAIT_MS], until the inbound
     * message whose handlers were running when [endSocketSession] took the socket down has been
     * through them ([DisconnectWebSocketUseCase.awaitInboundIdle]). Called between the socket and
     * Navia.
     *
     * That message's journal row is written and its ACK dropped, so a handler that the Navia
     * close cut off would leave it incomplete until the next session start runs its row again.
     * With the [KeyGate] already closed, the handler finishes on the
     * Navia that is still open and cannot open it again once it is shut. Messages queued behind it
     * reach no handler: the disconnect retired their connection.
     *
     * The wait never stands in the way of the Navia close: it ends at the bound, logged with a fixed
     * line, a failed wait is logged by its type, and the close follows either way. A cancelled
     * caller does not cut it short, so the close does not come early and cut the handler off. It
     * runs under [sessionMutex], so a PIN or a logout that comes meanwhile waits for it too, which
     * happens only while a message is in its handlers.
     */
    private suspend fun awaitInboundHandlers(disconnectWebSocket: DisconnectWebSocketUseCase) {
        try {
            val idle = withContext(NonCancellable) {
                withTimeoutOrNull(AppConstants.WebSocket.SESSION_CLOSE_INBOUND_WAIT_MS) {
                    disconnectWebSocket.awaitInboundIdle()
                    true
                }
            }
            if (idle == null) Logger.w(TAG, "Inbound message handlers still running - Navia closes without them")
        } catch (e: Exception) {
            // The type only: a throwable passed to Logger skips its sanitiser.
            Logger.w(TAG, "Wait for the inbound message handlers failed: ${e.javaClass.simpleName}")
        }
    }

    /**
     * Cancels a Navia initialise that a login launched and that has not finished yet.
     *
     * Called at the lock, and again before the socket goes down and Navia is closed. Without it, an
     * initialise still queued on the Main scope (the lock landed before the launched job ran) or not
     * yet at NaviaManager's lock would run after the close and open Navia behind the login screen.
     * A cancelled initialise either never starts or stops at its next suspension point, and one
     * that already holds NaviaManager's lock keeps the close waiting until it lets go, so the
     * close then destroys whatever it opened. The scope stays usable for the next login.
     *
     * The other job on the scope is the notification permission request of
     * [onHomeShown]; the transfers' PIN of [rescheduleAttachmentTransfers]
     * runs inside the initialise's job. They are cancelled here too, at the lock as at a logout.
     * The request records itself only right before it raises the dialog, so one cancelled before
     * that asks at the next Home; the transfers' PIN, with its sweep, runs again at the next PIN.
     */
    private fun cancelPendingNaviaInitialization() {
        scope.coroutineContext.cancelChildren()
        _naviaInitFailed.value = false
    }

    /**
     * Initializes Navia if the user is authenticated and setup is completed.
     * This matches the RN condition: setUpCompleted && isValidSession
     */
    private suspend fun initializeNaviaIfNeeded() {
        if (_isSetupCompleted.value && _isAuthenticated.value) {
            Logger.d(TAG, "Conditions met for Navia initialization")

            launchNaviaInitialization()
        } else {
            Logger.d(
                TAG,
                "Conditions not met for Navia initialization - setupCompleted: ${_isSetupCompleted.value}, authenticated: ${_isAuthenticated.value}",
            )
        }
    }

    /**
     * Opens Navia in the background, trying again after each wait of [NAVIA_INIT_RETRY_DELAYS_MS]
     * while it fails. After the last failure [naviaInitFailed] is raised; a lock or logout cancels
     * the attempts. Once Navia is open the transfer layer is handed the PIN ([rescheduleAttachmentTransfers]).
     */
    private fun launchNaviaInitialization() {
        if (naviaInitJob?.isActive == true) return
        naviaInitJob = scope.launch {
            _naviaInitFailed.value = false
            var attempt = 0
            while (true) {
                val success = try {
                    naviaInitializer.initializeForAuthenticatedUser()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // The type only: a throwable passed to Logger skips its sanitiser.
                    Logger.e(TAG, "❌ Error initializing Navia: ${e.javaClass.simpleName}")
                    false
                }
                if (success) {
                    Logger.d(TAG, "✅ Navia initialized successfully after authentication")
                    rescheduleAttachmentTransfers()
                    return@launch
                }
                val wait = NAVIA_INIT_RETRY_DELAYS_MS.getOrNull(attempt++) ?: break
                Logger.e(TAG, "❌ Failed to initialize Navia after authentication, trying again in ${wait}ms")
                delay(wait)
            }
            Logger.e(TAG, "❌ Navia did not open after ${NAVIA_INIT_RETRY_DELAYS_MS.size + 1} attempts")
            _naviaInitFailed.value = true
        }
    }

    /**
     * The person's retry after [naviaInitFailed]: another run of the attempts. Nothing happens
     * unless the session is still unlocked and Navia is closed.
     */
    fun retryNaviaInitialization() {
        if (!isFullyAuthenticated() || _isLocked.value || naviaInitializer.isNaviaReady) return
        launchNaviaInitialization()
    }

    /**
     * Home shows, with setup and the subscription offer behind the person: asks for the notification
     * permission ([RequestNotificationPermissionUseCase]), in the background and on the session's scope, so a
     * lock cancels it. The use case asks once per install, so every later Home does nothing.
     */
    fun onHomeShown() {
        scope.launch {
            try {
                when (requestNotificationPermission(RequestNotificationPermissionUseCase.Params(RequestNotificationPermissionUseCase.Trigger.HOME))) {
                    RequestNotificationPermissionUseCase.Result.Requested -> Logger.d(TAG, "Notification permission requested at Home")
                    RequestNotificationPermissionUseCase.Result.AlreadyRequested,
                    RequestNotificationPermissionUseCase.Result.NotNeeded,
                    RequestNotificationPermissionUseCase.Result.BackgroundDeliveryOff,
                    -> Unit
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // The type only: a throwable passed to Logger skips its sanitiser.
                Logger.e(TAG, "Notification permission request failed: ${e.javaClass.simpleName}")
            }
        }
    }

    /**
     * Hands the transfer layer the PIN ([AttachmentTransferRepository.rescheduleAfterPin],
     * `docs/protocols/attachments.md`, "On the device"): its stale sweep, which deletes the attachment files no row
     * owns and marks the messages past their replay window, and the transfers left unfinished. A
     * job the system started in a process with no session ended without doing anything; every PIN
     * asks for what is left. Called once the PIN's Navia initialise has succeeded, so the session
     * is usable and a job scheduled here finds it so when it starts, and on [scope] like the
     * initialise, so a lock cancels it. It reads the database, and the app is visible then, which a
     * user-initiated job needs to be scheduled.
     */
    private suspend fun rescheduleAttachmentTransfers() {
        try {
            attachmentTransfers.get().rescheduleAfterPin()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // The type only: a throwable passed to Logger skips its sanitiser.
            Logger.e(TAG, "Attachment transfers not rescheduled: ${e.javaClass.simpleName}")
        }
    }

    /**
     * Checks if the app is in an authenticated state where Navia should be available.
     */
    fun isFullyAuthenticated(): Boolean = _isSetupCompleted.value && _isAuthenticated.value

    /**
     * True while only the login screen or the start of setup may be shown: setup is finished on this
     * device and no PIN has opened a session since the process started or the app locked. Navia
     * plays no part, so Home with Navia still opening, or failed to, is not behind the PIN.
     */
    fun isBehindPin(): Boolean = _isSetupCompleted.value && (!_isAuthenticated.value || _isLocked.value)

    /**
     * True while a session a PIN opened runs unlocked with Navia open: fully authenticated, not
     * locked, and Navia initialised. AppLockObserver's `isSessionUsable` adds the lock deadline to
     * it (`docs/protocols/push.md`, "What a woken app does").
     */
    fun isSessionOpen(): Boolean = isFullyAuthenticated() && !_isLocked.value && naviaInitializer.isNaviaReady

    /**
     * Returns once Navia is open, the point from which [isSessionOpen] can hold: the work a PIN
     * starts that needs the session waits on it ([SessionOpenWaiting]). It does not check the lock;
     * the caller does. A state of [NaviaInitializer.NaviaState.Error] or
     * [NaviaInitializer.NaviaState.Uninitialized] does not release it: the wait stays parked until a
     * later PIN opens Navia or the caller is cancelled.
     */
    override suspend fun waitUntilSessionOpen() {
        naviaInitializer.naviaState.first { it is NaviaInitializer.NaviaState.Initialized }
    }

    /**
     * True from a lock until the next PIN or logout, except while an engaged call or a running
     * backup or transfer defers the close ([EngagedCallHook], [BackupWorkHold]): the session is
     * closing or closed, and nothing new should start on it.
     * Navia plays no part, so a session at login, with Navia still opening, is not closing.
     */
    fun isClosingAfterLock(): Boolean = _isLocked.value && !engagedCallHook.holdsSession.value && !workHold.isActive.value

    /**
     * Sets the setup completed state.
     * This should be called on app startup if the user has previously completed setup.
     */
    fun setSetupCompletedState(completed: Boolean) {
        // A start check that answers late must not take it from a session that is open: that one could not lock
        if (!completed && _isAuthenticated.value) return
        _isSetupCompleted.value = completed
    }
}
