package com.nyx.nyxchat.domain.devices

import com.nyx.nyxchat.di.ApplicationScope
import com.nyx.nyxchat.domain.auth.AuthenticationStateManager
import com.nyx.nyxchat.domain.auth.isLockRefusal
import com.nyx.nyxchat.domain.backup.BackupWorkHold
import com.nyx.nyxchat.domain.devices.FetchHistoryUseCase.Outcome
import com.nyx.nyxchat.domain.repository.UserRepository
import com.nyx.nyxchat.domain.tor.MaxAnonymityMode
import com.nyx.nyxchat.utils.logging.Logger
import dagger.Lazy
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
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

    /** As [UNREACHABLE], and it is the system of this device that lets no connection out. */
    BLOCKED,

    RECEIVING,
    ;

    /** Nothing is on its way, and the person can do something about it. */
    val stalled: Boolean get() = this == WAITING || this == UNREACHABLE || this == BLOCKED
}

/**
 * Brings the message history of the main device to a linked one, once, with nobody asking for it: right after the join, and where that
 * did not work in every open session after it until it is here ([HistoryArrival]). It follows the session: a lock ends the try at hand,
 * and the next PIN starts another. One try runs at a time.
 *
 * A try nobody waits for dials no mailbox (`docs/protocols/mailboxes.md`). The person can ask for one now ([tryNow]).
 */
@Singleton
class OwedHistory @Inject constructor(
    private val auth: AuthenticationStateManager,
    private val join: JoinProgress,
    private val devices: Lazy<DeviceBook>,
    private val users: Lazy<UserRepository>,
    private val arrival: Lazy<HistoryArrival>,
    private val fetch: Lazy<FetchHistoryUseCase>,
    private val maximum: Lazy<MaxAnonymityMode>,
    private val network: NetworkChanges,
    private val workHold: BackupWorkHold,
    @ApplicationScope private val scope: CoroutineScope,
) {
    private val started = AtomicBoolean(false)

    private val _state = MutableStateFlow<HistoryState?>(null)

    /** Null while it cannot be told: no session is open, or this device is still joining. */
    val state: StateFlow<HistoryState?> = _state.asStateFlow()

    /** Whether somebody waits for the history on the screen: the tries then follow each other closely. */
    @Volatile var awaited = false
        set(value) {
            val begins = value && !field
            field = value
            if (begins) tryNow()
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
            val outcome = try {
                tryOnce(byPerson = wished || awaited)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (e.isLockRefusal()) return
                Logger.w(TAG, "The history was not brought: ${e.javaClass.simpleName}")
                Outcome.Failed
            }
            _state.value = outcome.asState()
            if (_state.value == HistoryState.SETTLED) return
            wished = when {
                // An ask with no answer stands, so the next round only goes on waiting for it
                outcome == Outcome.MainAway -> false
                // The main device listens under its code for two minutes: a dial costs it nothing, and works from the moment the person let it through
                outcome.isCodeHeld && isHasty() -> pause(REDIAL_MS)
                else -> {
                    if (closely != awaited) failures = 0
                    closely = awaited
                    val pauses = if (closely) AWAITED_PAUSES_MS else PAUSES_MS
                    pause(pauses[failures++.coerceAtMost(pauses.lastIndex)])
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

    /** Whether somebody waits on the screen and nothing speaks against trying as often as it helps: at Maximum the tries keep their pace. */
    private fun isHasty(): Boolean = awaited && !(maximum.get().isLevelChosen && maximum.get().isOn())

    private suspend fun tryOnce(byPerson: Boolean): Outcome {
        if (!isOwed()) return Outcome.Done
        val first = _state.compareAndSet(null, HistoryState.TRYING)
        return coroutineScope {
            val hurrying = launch { for (wish in wishes) fetch.get().askNow() }
            try {
                // Each round sends an ask that still lies here again, so while somebody waits the rounds are short
                fetch.get()(if (first || isHasty()) FIRST_ANSWER_MS else ANSWER_MS, byPerson) { _state.value = HistoryState.RECEIVING }
            } finally {
                hurrying.cancel()
            }
        }
    }

    private suspend fun isOwed(): Boolean = !arrival.get().arrived &&
        users.get().isSetupComplete() &&
        devices.get().ownDevices().any { it.main && it.linkPeerDid.isNotEmpty() }

    /** Waits for [length], or until this device is on another network. True when the person ended it. */
    private suspend fun pause(length: Long): Boolean = coroutineScope {
        val least = minOf(length, LEAST_PAUSE_MS)
        val moved = async(start = CoroutineStart.UNDISPATCHED) { network.observe().first() }
        val waited = launch {
            delay(least)
            withTimeoutOrNull(length - least) { moved.await() }
        }
        val wished = select {
            wishes.onReceive { true }
            waited.onJoin { false }
        }
        waited.cancel()
        moved.cancel()
        wished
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
         * two minutes the same code is dialled again and nothing is asked ([REDIAL_MS] apart while somebody waits below Maximum), so even
         * the short pauses of the setup soon make an ask no more often than every two minutes, or every minute while the main device has
         * no network to listen on.
         */
        val AWAITED_PAUSES_MS = listOf(10_000L, 20_000L, 40_000L, 60_000L)
        val PAUSES_MS = listOf(60_000L, 5 * 60_000L, 15 * 60_000L, 60 * 60_000L)
    }
}
