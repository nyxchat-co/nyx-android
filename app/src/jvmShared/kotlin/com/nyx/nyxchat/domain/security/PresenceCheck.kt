package com.nyx.nyxchat.domain.security

import com.nyx.nyxchat.di.ApplicationScope
import dagger.Lazy
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The presence check, "erase Nyx if it is not unlocked for the chosen time". It runs at every
 * process start, on the system alarm, on a return to the foreground and at each unlock; the
 * erase is the vault's crypto-erase first and then the duress erase ([DuressResponse]), with no
 * network call and no trace.
 *
 * The vault, the erase and the session lock are `dagger.Lazy`: a check that is off, or not yet
 * due, builds none of them, so the start before a PIN reaches no key. This class writes no log line.
 */
@Singleton
class PresenceCheck
@Inject
constructor(
    private val store: PresenceStateStore,
    private val clock: PresenceClock,
    private val alarm: PresenceAlarm,
    private val reminder: PresenceReminder,
    private val vault: Lazy<VaultDestroyer>,
    private val duress: Lazy<DuressResponse>,
    private val sessionLock: Lazy<SessionLock>,
    @ApplicationScope private val scope: CoroutineScope,
) {
    private val monitor = Any()
    private val erasing = AtomicBoolean(false)

    /**
     * True from the moment the check found itself due. Every entry point then returns, so one erase
     * runs however many look at the clocks, and the start-up screens wait for the restart instead
     * of reading the half-erased device as a fresh install.
     */
    val isErasing: Boolean get() = erasing.get()

    private val _unlockNotCounted = MutableSharedFlow<Unit>(extraBufferCapacity = 1)

    /** Emits when an unlock could not be written even after its retry, so the deadline did not move. */
    val unlockNotCounted: SharedFlow<Unit> = _unlockNotCounted.asSharedFlow()

    private sealed interface Verdict {
        data object Off : Verdict

        data object Due : Verdict

        data class Counting(val state: PresenceState, val stage: Int, val remind: Boolean) : Verdict
    }

    /** A process start: the first read of the clocks, on the main thread. Does one preferences read when the check is off. */
    fun checkAtStart() {
        if (!look()) return
        // The data is dead before any activity exists; the rest of the erase follows
        try {
            runBlocking { vault.get().destroy() }
        } catch (e: Exception) {
            // The Keystore refused: keep the state and let the next look retry
            erasing.set(false)
            return
        }
        scope.launch { if (!runDuress()) erasing.set(false) }
    }

    /** The alarm, boot, package replaced and a changed clock: the same look, and the erase is waited for. */
    suspend fun onTick() {
        if (look()) erase()
    }

    /** A return to the foreground, before the lock deadline is checked. */
    fun onForeground() = checkAtStart()

    /**
     * An unlock with the real PIN or biometrics. Before the deadline it restarts the count; after
     * it the erase wins and nothing is reset.
     *
     * @return true when the erase ran: the unlock must then be treated as failed
     */
    suspend fun confirm(): Boolean {
        var due = false
        var saved = false
        synchronized(monitor) {
            if (erasing.get()) return true
            val state = store.current()?.takeIf { it.enabled } ?: return false
            val now = clock.now()
            val advanced = PresencePolicy.advance(state, now)
            if (PresencePolicy.isDue(advanced)) {
                erasing.set(true)
                due = true
            } else {
                val confirmed = PresencePolicy.confirm(advanced, now)
                saved = store.save(confirmed, durable = true) || store.save(confirmed, durable = true)
            }
        }
        if (due) {
            erase()
            return true
        }
        // A write that failed twice still changed the preferences in memory, which the next checkpoint writes out whole; the reminder stays until a write has taken
        if (saved) reminder.cancel() else _unlockNotCounted.tryEmit(Unit)
        armNext()
        return false
    }

    /** Turns the check on, changes its interval or turns it off, after the PIN step-up. Counts as a confirmation. Returns false when the state could not be written. */
    fun configure(enabled: Boolean, interval: PresenceInterval): Boolean {
        val saved = synchronized(monitor) {
            val now = clock.now()
            val state = if (enabled) {
                PresenceState(true, interval.millis, 0, now.elapsedMs, now.boot, now.wallMs, 0)
            } else {
                PresenceState.OFF
            }
            store.save(state, durable = true)
        }
        reminder.cancel()
        if (enabled) armNext() else alarm.cancel()
        return saved
    }

    /** The state as the settings screen shows it: the interval and when the deadline falls on the wall clock; null when off. */
    fun status(): PresenceStatus? {
        val state = store.current()?.takeIf { it.enabled } ?: return null
        val now = clock.now()
        val advanced = PresencePolicy.advance(state, now)
        return PresenceStatus(PresenceInterval.fromMillisOrDefault(state.intervalMs), now.wallMs + (advanced.intervalMs - advanced.usedMs))
    }

    /**
     * One look at the clocks, whole under [monitor] so that an unlock cannot slip between the verdict
     * and the lock it asks for. Returns true when the check is due and this call won the erase.
     */
    private fun look(): Boolean = synchronized(monitor) {
        if (erasing.get()) return false
        when (val verdict = evaluate()) {
            Verdict.Off -> false
            Verdict.Due -> {
                erasing.set(true)
                true
            }
            is Verdict.Counting -> {
                proceed(verdict)
                false
            }
        }
    }

    private fun evaluate(): Verdict {
        val state = store.current()?.takeIf { it.enabled } ?: return Verdict.Off
        val now = clock.now()
        val advanced = PresencePolicy.advance(state, now)
        if (PresencePolicy.isDue(advanced)) return Verdict.Due
        val stage = PresencePolicy.stage(advanced)
        val checkpoint = advanced.copy(remindedStage = maxOf(advanced.remindedStage, stage))
        store.save(checkpoint, durable = false)
        // A restart takes a posted reminder off the screen, so the first look of a boot posts it again
        val gone = stage >= 1 && !PresencePolicy.sameBoot(state, now)
        return Verdict.Counting(checkpoint, stage, remind = gone || stage > advanced.remindedStage)
    }

    private fun proceed(verdict: Verdict.Counting) {
        if (verdict.remind) reminder.post()
        // The lock screen is the prompt: an open session goes to it once the first reminder is out
        if (verdict.stage >= 1) sessionLock.get().lockNow()
        alarm.arm(clock.now().elapsedMs + PresencePolicy.nextTickDelay(verdict.state))
    }

    private fun armNext() {
        val state = store.current()?.takeIf { it.enabled } ?: return
        alarm.arm(clock.now().elapsedMs + PresencePolicy.nextTickDelay(state))
    }

    /** Runs the erase; when a step fails the flag is cleared and the state kept, so the next look retries. */
    private suspend fun erase() {
        val done = withContext(NonCancellable) {
            try {
                vault.get().destroy()
                duress.get().run()
                true
            } catch (e: Exception) {
                false
            }
        }
        if (!done) erasing.set(false)
    }

    private suspend fun runDuress(): Boolean = try {
        duress.get().run()
        true
    } catch (e: Exception) {
        false
    }
}

/** What the settings screen shows of a running check. */
data class PresenceStatus(val interval: PresenceInterval, val deadlineWallMs: Long)
