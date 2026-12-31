package com.nyx.nyxchat.domain.devices

import com.nyx.nyxchat.di.ApplicationScope
import com.nyx.nyxchat.domain.auth.AuthenticationStateManager
import com.nyx.nyxchat.domain.auth.isLockRefusal
import com.nyx.nyxchat.domain.backup.BackupWorkHold
import com.nyx.nyxchat.domain.devices.FetchHistoryUseCase.Outcome
import com.nyx.nyxchat.domain.repository.UserRepository
import com.nyx.nyxchat.domain.tor.model.PrivacyLevel
import com.nyx.nyxchat.domain.tor.repository.MediatorRouteRepository
import com.nyx.nyxchat.domain.transfer.TransferTiming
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
import kotlinx.coroutines.channels.onSuccess
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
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

    /** As [UNREACHABLE], and it is the system of this device that lets no connection out. */
    BLOCKED,

    /** The transfer broke off, or what came could not be filed. Tried again by itself. */
    FAILED,

    /** This device has no room for it. The main device would send all of it again for nothing, so the person has to ask for the next try. */
    NO_SPACE,

    /** It is not tried by itself, and the person has to ask for it. */
    ON_TAP,

    /** As [ON_TAP], on a device that an app of 1.0 linked: the person may have fetched it there, which left no trace, so nothing may say that it is missing. */
    UNSURE,

    /** The person asked for it where it is not tried by itself, and the main device has not answered yet. */
    ASKING,

    RECEIVING,
    ;

    /** Nothing follows until the person asks for it. */
    val isLeftToPerson: Boolean get() = this == NO_SPACE || this == ON_TAP || this == UNSURE

    /** Nothing is on its way, and the person can do something about it. */
    val stalled: Boolean get() = isLeftToPerson || this == WAITING || this == UNREACHABLE || this == BLOCKED || this == FAILED
}

/**
 * Brings the message history of the main device to a linked one, once, with nobody asking for it: right after the join, and where that
 * did not work in every open session after it until it is here ([HistoryArrival]). It follows the session: a lock ends the try at hand,
 * and the next PIN starts another. One try runs at a time.
 *
 * With all chats over Tor only an act of the person starts a try, [tryNow] or a setup that begins to wait ([awaited]): whoever watches
 * the local network sees in a transfer that the two devices belong together. The act is for the network this device is on and for the
 * life of one code: nothing is dialled after either has ended, the hours a computer slept counted. The same goes at every level for a
 * device that an app of 1.0 linked ([HistoryArrival.comesByItself]). A change of the level ends the try at hand, a raise as soon as it is under way.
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
    private val clock: LinkClock,
    private val workHold: BackupWorkHold,
    @ApplicationScope private val scope: CoroutineScope,
) : HistoryDebt {
    private val started = AtomicBoolean(false)

    private val _state = MutableStateFlow<HistoryState?>(null)

    /** Null while it cannot be told: no session is open, or this device is still joining. */
    val state: StateFlow<HistoryState?> = _state.asStateFlow()

    private val onScreen = MutableStateFlow(false)

    /** Whether somebody waits for the history on the screen: the tries that go by themselves then follow each other closely. */
    var awaited: Boolean
        get() = onScreen.value
        set(value) {
            if (onScreen.getAndUpdate { value } != value && value) tryNow()
        }

    /** When the person asked for a try, or began to wait for one, that has not been served; by [clock]. */
    private val wishes = Channel<Long>(Channel.CONFLATED)

    /** The person wants the history now: a pause ends, and an ask that waits for the link of the pair goes at once. */
    fun tryNow() {
        if (auth.isAuthenticated.value && !auth.isLocked.value) wishes.trySend(clock.elapsedMs())
    }

    /** The last history found no room here. */
    private var full = false

    @Volatile private var tries: Job? = null

    /** The level that holds, a raise under way counted: nothing may begin on the local network that the new level would not. */
    private val levels: Flow<PrivacyLevel>
        get() = combine(routes.get().privacyLevel, routes.get().raisePending) { level, raising -> if (raising) maxOf(level, PrivacyLevel.TOR) else level }

    /** Starts following the session; a second call does nothing. */
    fun start() {
        if (!started.compareAndSet(false, true)) return
        workHold.onStop { tries?.cancelAndJoin() }
        scope.launch {
            combine(auth.isAuthenticated, auth.isLocked, join.step) { authenticated, locked, step -> authenticated && !locked && !step.underway }
                .distinctUntilChanged()
                .collectLatest { open ->
                    _state.value = null
                    // A wish of a session is over with it
                    if (open) coroutineScope { tries = launch { bring() } } else wishes.tryReceive()
                }
        }
    }

    private suspend fun bring() {
        auth.waitUntilSessionOpen()
        var wish: Long? = null
        var failures = 0
        var closely = awaited
        while (true) {
            wishes.tryReceive().onSuccess { wish = it }
            val level = levels.first()
            var alone = true
            val outcome = try {
                val owed = isOwed()
                alone = !level.torForAll && arrival.get().comesByItself
                if (!owed) {
                    Outcome.Done
                } else if (wish != null || alone && !full) {
                    tryOnce(wish, level, alone)
                } else {
                    _state.value = resting()
                    wish = pause(null, level)
                    continue
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (e.isLockRefusal()) return
                Logger.w(TAG, "The history was not brought: ${e.javaClass.simpleName}")
                Outcome.Failed
            }
            full = outcome == Outcome.NoSpace
            val ended = outcome?.asState()
            if (ended != null && (alone || ended == HistoryState.SETTLED)) _state.value = ended
            if (ended == HistoryState.SETTLED) return
            wish = when {
                // An ask with no answer stands, so the next round only goes on waiting for it
                !alone || full || outcome == null || outcome == Outcome.MainAway -> null
                // The main device listens under its code for two minutes: a dial costs it nothing, and works from the moment the person let it through
                outcome.isCodeHeld && awaited -> pause(REDIAL_MS, level)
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
        Outcome.MainAway -> HistoryState.WAITING
        Outcome.NotOnNetwork, Outcome.Unreachable, Outcome.Refused -> HistoryState.UNREACHABLE
        Outcome.Blocked -> HistoryState.BLOCKED
        Outcome.Failed -> HistoryState.FAILED
        Outcome.NoSpace -> HistoryState.NO_SPACE
    }

    private fun resting() = when {
        full -> HistoryState.NO_SPACE
        arrival.get().comesByItself -> HistoryState.ON_TAP
        else -> HistoryState.UNSURE
    }

    /**
     * One try, [alone] or for the [wish] of the person. Null when it ended because [level] no longer holds, or because what the person asked
     * for did: this device is on another network now, or the screen that waited went away before anything came.
     */
    private suspend fun tryOnce(wish: Long?, level: PrivacyLevel, alone: Boolean): Outcome? {
        val first = _state.value == null
        _state.update { now ->
            when {
                !alone -> HistoryState.ASKING
                now == null -> HistoryState.TRYING
                now.isLeftToPerson || now == HistoryState.ASKING -> HistoryState.WAITING
                else -> now
            }
        }
        val forScreen = !alone && awaited
        val asked = AtomicLong(wish ?: 0)
        return coroutineScope {
            val hurrying = launch {
                for (again in wishes) {
                    asked.set(again)
                    fetch.get().askNow()
                }
            }
            val overtaken = launch {
                combine(levels, onScreen, _state) { now, shown, state -> now != level || forScreen && !shown && state != HistoryState.RECEIVING }.first { it }
            }
            val moved = launch(start = CoroutineStart.UNDISPATCHED) {
                // A connection that stands stays on the network it was made on
                if (alone) awaitCancellation() else network.observe().first { _state.value != HistoryState.RECEIVING }
            }
            // Each round sends an ask that still lies here again, so while somebody waits the rounds are short
            val answerWithinMs = if (first || !alone || awaited) FIRST_ANSWER_MS else ANSWER_MS
            val outcome = async {
                fetch.get()(answerWithinMs, byPerson = wish != null || awaited, mayDial = { alone || clock.elapsedMs() - asked.get() < WISH_MS }) { _state.value = HistoryState.RECEIVING }
            }
            try {
                select {
                    outcome.onAwait { it }
                    overtaken.onJoin { null }
                    moved.onJoin { null }
                }
            } finally {
                hurrying.cancel()
                overtaken.cancel()
                moved.cancel()
                outcome.cancel()
            }
        }
    }

    override suspend fun isOwed(): Boolean = !arrival.get().arrived &&
        users.get().isSetupComplete() &&
        devices.get().ownDevices().any { it.main && it.linkPeerDid.isNotEmpty() }

    /** Waits for [length], or until this device is on another network, and for null without end; a level other than [level] ends either. The wish of the person when that ended it. */
    private suspend fun pause(length: Long?, level: PrivacyLevel): Long? = coroutineScope {
        val waited = launch { if (length == null) awaitCancellation() else waitOut(length) }
        val changed = launch { levels.first { it != level } }
        val wish = select {
            wishes.onReceive { it }
            waited.onJoin { null }
            changed.onJoin { null }
        }
        waited.cancel()
        changed.cancel()
        wish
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

        /** How long after an act of the person its try may still dial: the life of one code. */
        const val WISH_MS = TransferTiming.QR_TTL_SECONDS * 1_000L

        /** A network that comes and goes does not make the tries follow each other faster than this. */
        const val LEAST_PAUSE_MS = 10_000L

        /** The pause before the code at hand is dialled again while somebody waits. */
        const val REDIAL_MS = 3_000L

        /**
         * The pauses after a failed try, the last one repeated. A try costs the main device something: a frame on the link pair asks it for
         * a code, at Maximum too, and it then listens on the network for two minutes and refuses every other ask meanwhile. Within those
         * two minutes the same code is dialled again and nothing is asked ([REDIAL_MS] apart while somebody waits), so even
         * the short pauses of the setup soon make an ask no more often than every two minutes, or every minute while the main device has
         * no network to listen on.
         */
        val AWAITED_PAUSES_MS = listOf(10_000L, 20_000L, 40_000L, 60_000L)
        val PAUSES_MS = listOf(60_000L, 5 * 60_000L, 15 * 60_000L, 60 * 60_000L)
    }
}
