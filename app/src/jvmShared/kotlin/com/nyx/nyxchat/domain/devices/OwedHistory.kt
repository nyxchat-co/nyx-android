package com.nyx.nyxchat.domain.devices

import com.nyx.nyxchat.di.ApplicationScope
import com.nyx.nyxchat.domain.auth.AuthenticationStateManager
import com.nyx.nyxchat.domain.auth.isLockRefusal
import com.nyx.nyxchat.domain.backup.BackupWorkHold
import com.nyx.nyxchat.domain.devices.FetchHistoryUseCase.Outcome
import com.nyx.nyxchat.domain.repository.UserRepository
import com.nyx.nyxchat.domain.tor.model.PrivacyLevel
import com.nyx.nyxchat.domain.tor.repository.MediatorRouteRepository
import com.nyx.nyxchat.utils.logging.Logger
import dagger.Lazy
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton

/** Where a linked device is with the message history of its account. */
enum class HistoryState {
    /** It is here, or this device never owed it. */
    SETTLED,

    /** The first try of this session, before it is known whether the main device can be reached. */
    TRYING,

    /** The main device has not answered, and is tried again by itself. */
    WAITING,

    /** There is no way to the main device: it answered and cannot be reached on a network of this device, or one of them is on none. Tried again by itself. */
    UNREACHABLE,

    /** It is not tried by itself, and the person has to ask for it. */
    ON_TAP,

    /** As [UNREACHABLE], and it is the system of this device that lets no connection out. */
    BLOCKED,

    RECEIVING,
    ;

    /** Nothing is on its way, and the person can do something about it. */
    val stalled: Boolean get() = this == WAITING || this == UNREACHABLE || this == ON_TAP || this == BLOCKED
}

/**
 * Brings the message history of the main device to a linked one, once, with nobody asking for it: right after the join, and where that
 * did not work in every open session after it until it is here ([HistoryArrival]). It follows the session: a lock ends the try at hand,
 * and the next PIN starts another. One try runs at a time.
 *
 * With all chats over Tor only the person starts a try, with [tryNow] or while the setup waits ([awaited]): whoever watches the local
 * network sees in a transfer that the two devices belong together. The same goes at every level for a device that an app of 1.0 linked
 * ([HistoryArrival.comesByItself]). A change of the level ends the try at hand.
 */
@Singleton
class OwedHistory @Inject constructor(
    private val auth: AuthenticationStateManager,
    private val join: JoinProgress,
    private val devices: Lazy<DeviceBook>,
    private val users: Lazy<UserRepository>,
    private val arrival: Lazy<HistoryArrival>,
    private val fetch: Lazy<FetchHistoryUseCase>,
    private val routes: Lazy<MediatorRouteRepository>,
    private val network: NetworkChanges,
    private val workHold: BackupWorkHold,
    @ApplicationScope private val scope: CoroutineScope,
) {
    private val started = AtomicBoolean(false)

    private val _state = MutableStateFlow<HistoryState?>(null)

    /** Null while it cannot be told: no session is open, or this device is still joining. */
    val state: StateFlow<HistoryState?> = _state.asStateFlow()

    private val onScreen = MutableStateFlow(false)

    /** Whether somebody waits for the history on the screen: the tries then follow each other closely. */
    var awaited: Boolean
        get() = onScreen.value
        set(value) {
            if (onScreen.getAndUpdate { value } != value && value) tryNow()
        }

    /** The person asked for a try, or began to wait for one, that has not been served. */
    private val wishes = Channel<Unit>(Channel.CONFLATED)

    /** The person wants the history now: a pause ends, and an ask that waits for the link of the pair goes at once. */
    fun tryNow() {
        wishes.trySend(Unit)
    }

    @Volatile private var tries: Job? = null

    /** Starts following the session; a second call does nothing. */
    fun start() {
        if (!started.compareAndSet(false, true)) return
        workHold.onStop { tries?.cancelAndJoin() }
        scope.launch {
            combine(auth.isAuthenticated, auth.isLocked, join.step) { authenticated, locked, step -> authenticated && !locked && !step.underway }
                .distinctUntilChanged()
                .collectLatest { open ->
                    _state.value = null
                    if (open) coroutineScope { tries = launch { bring() } }
                }
        }
    }

    private suspend fun bring() {
        auth.waitUntilSessionOpen()
        // A wish of the session before is over with it
        wishes.tryReceive()
        var wished = false
        var failures = 0
        var closely = awaited
        while (true) {
            if (wishes.tryReceive().isSuccess) wished = true
            val level = routes.get().privacyLevel.value
            val byPerson = wished || awaited
            val outcome = try {
                if (!isOwed()) {
                    Outcome.Done
                } else if (byPerson || !level.torForAll && arrival.get().comesByItself) {
                    tryOnce(byPerson, level)
                } else {
                    _state.value = HistoryState.ON_TAP
                    wished = pause(null, level)
                    continue
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (e.isLockRefusal()) return
                Logger.w(TAG, "The history was not brought: ${e.javaClass.simpleName}")
                Outcome.Failed
            }
            _state.value = outcome?.asState() ?: HistoryState.WAITING
            if (_state.value == HistoryState.SETTLED) return
            wished = when {
                // An ask with no answer stands, so the next round only goes on waiting for it
                outcome == null || outcome == Outcome.MainAway -> false
                // The main device listens under its code for two minutes: a dial costs it nothing, and works from the moment the person let it through
                outcome.isCodeHeld && isHasty(level) -> pause(REDIAL_MS, level)
                else -> {
                    if (closely != awaited) failures = 0
                    closely = awaited
                    val pauses = if (closely) AWAITED_PAUSES_MS else PAUSES_MS
                    pause(pauses[failures++.coerceAtMost(pauses.lastIndex)], level)
                }
            }
        }
    }

    private val Outcome.isCodeHeld get() = this == Outcome.Unreachable || this == Outcome.Blocked

    private fun Outcome.asState() = when (this) {
        Outcome.Done, Outcome.NoMainDevice -> HistoryState.SETTLED
        Outcome.MainAway, Outcome.Failed -> HistoryState.WAITING
        Outcome.NotOnNetwork, Outcome.Unreachable -> HistoryState.UNREACHABLE
        Outcome.Blocked -> HistoryState.BLOCKED
    }

    /** Whether somebody waits on the screen and nothing speaks against trying as often as it helps: with all chats over Tor the tries keep their pace. */
    private fun isHasty(level: PrivacyLevel): Boolean = awaited && !level.torForAll

    /** Null when the try ended because [level] no longer holds, or because the screen it was made for went away before anything came. */
    private suspend fun tryOnce(byPerson: Boolean, level: PrivacyLevel): Outcome? {
        val first = _state.compareAndSet(null, HistoryState.TRYING)
        _state.compareAndSet(HistoryState.ON_TAP, HistoryState.WAITING)
        val forScreen = level.torForAll && awaited
        return coroutineScope {
            val hurrying = launch { for (wish in wishes) fetch.get().askNow() }
            val overtaken = launch {
                combine(routes.get().privacyLevel, onScreen, _state) { now, shown, state -> now != level || forScreen && !shown && state != HistoryState.RECEIVING }.first { it }
            }
            // Each round sends an ask that still lies here again, so while somebody waits the rounds are short
            val outcome = async { fetch.get()(if (first || isHasty(level)) FIRST_ANSWER_MS else ANSWER_MS, byPerson) { _state.value = HistoryState.RECEIVING } }
            try {
                select {
                    outcome.onAwait { it }
                    overtaken.onJoin { null }
                }
            } finally {
                hurrying.cancel()
                overtaken.cancel()
                outcome.cancel()
            }
        }
    }

    private suspend fun isOwed(): Boolean = !arrival.get().arrived &&
        users.get().isSetupComplete() &&
        devices.get().ownDevices().any { it.main && it.linkPeerDid.isNotEmpty() }

    /** Waits for [length], or until this device is on another network, and for null without end; a level other than [level] ends either. True when the person ended it. */
    private suspend fun pause(length: Long?, level: PrivacyLevel): Boolean = coroutineScope {
        val waited = launch { if (length == null) awaitCancellation() else waitOut(length) }
        val changed = launch { routes.get().privacyLevel.first { it != level } }
        val wished = select {
            wishes.onReceive { true }
            waited.onJoin { false }
            changed.onJoin { false }
        }
        waited.cancel()
        changed.cancel()
        wished
    }

    private suspend fun waitOut(length: Long) = coroutineScope {
        val least = minOf(length, LEAST_PAUSE_MS)
        val moved = async(start = CoroutineStart.UNDISPATCHED) { network.observe().first() }
        delay(least)
        withTimeoutOrNull(length - least) { moved.await() }
        moved.cancel()
    }

    internal companion object {
        private const val TAG = "OwedHistory"

        /** How long the first try waits for an answer before the person is told what to do. */
        const val FIRST_ANSWER_MS = 20_000L
        const val ANSWER_MS = 10 * 60_000L

        /** A network that comes and goes does not make the tries follow each other faster than this. */
        const val LEAST_PAUSE_MS = 10_000L

        /** The pause before the code at hand is dialled again while somebody waits. */
        const val REDIAL_MS = 3_000L

        /**
         * The pauses after a failed try, the last one repeated. A try costs the main device something: a frame on the link pair asks it for
         * a code, at Maximum too, and it then listens on the network for two minutes and refuses every other ask meanwhile. Within those
         * two minutes the same code is dialled again and nothing is asked ([REDIAL_MS] apart while somebody waits at Standard), so even
         * the short pauses of the setup soon make an ask no more often than every two minutes, or every minute while the main device has
         * no network to listen on.
         */
        val AWAITED_PAUSES_MS = listOf(10_000L, 20_000L, 40_000L, 60_000L)
        val PAUSES_MS = listOf(60_000L, 5 * 60_000L, 15 * 60_000L, 60 * 60_000L)
    }
}
