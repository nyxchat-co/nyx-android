package com.nyx.nyxchat.data.websocket

import com.nyx.nyxchat.constants.AppConstants
import com.nyx.nyxchat.data.diag.DiagLog
import com.nyx.nyxchat.data.websocket.WebSocketManager.Companion.TAG
import com.nyx.nyxchat.utils.logging.Logger
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.getAndUpdate
import uniffi.navia_core.DiagCode
import uniffi.navia_core.DiagKey
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs

/**
 * Whether this phone's clock is the likely reason frames fail Navia's time check. [raised] is true
 * after:
 * - the mediator's own direct frame (its AUTH ACK first) refused as expired or not yet valid;
 * - [AppConstants.WebSocket.CLOCK_FAULT_TIME_VERDICTS] queued frames in a row refused that way on
 *   an authenticated connection;
 * - a time verdict after the clock was set by more than
 *   [AppConstants.WebSocket.CLOCK_MOVED_AFTER_AUTH_MS] since the AUTH;
 * - the `Date` of the reply to the upgrade request more than
 *   [AppConstants.WebSocket.CLOCK_FAULT_SKEW_MS] from the phone's clock ([noteMediatorDate]).
 *
 * The next frame that unpacks lowers it ([noteFrameUnpacked]), and so does [reset]. The clock
 * screen reads it.
 *
 * @param wallClockMs the wall clock the AUTH anchor and the check against it read, in epoch milliseconds
 * @param elapsedRealtimeMs the monotonic clock the anchor reads; it ignores a clock set by hand
 * @param authenticatedOn whether a connection is the current, authenticated one
 */
internal class ClockFault(
    private val wallClockMs: () -> Long,
    private val elapsedRealtimeMs: () -> Long,
    private val authenticatedOn: (generation: Int) -> Boolean,
) {
    private val _raised = MutableStateFlow(false)
    val raised: StateFlow<Boolean> = _raised.asStateFlow()

    /**
     * Both clocks as they read when the AUTH ACK of connection [generation] was accepted, which
     * proves the wall clock was right then. The wall clock running away from the monotonic one
     * afterwards is a clock set by hand ([clockMovedSinceAuth]).
     */
    private class Anchor(val generation: Int, val wallMs: Long, val elapsedMs: Long)

    @Volatile
    private var anchor: Anchor? = null

    /** Frames refused as expired or not yet valid since the last frame that unpacked. */
    private val consecutiveTimeVerdicts = AtomicInteger(0)

    /** The AUTH ACK of connection [generation] was accepted: both clocks are noted. */
    fun onAuthenticated(generation: Int) {
        anchor = Anchor(generation, wallClockMs(), elapsedRealtimeMs())
    }

    /** A time verdict met a clock that was set by hand since the AUTH ([clockMovedSinceAuth]). */
    fun raise() {
        _raised.value = true
    }

    /**
     * Raises [raised] for a frame Navia refused as expired or not yet valid. A direct frame is the
     * mediator's, stamped with the mediator's time, so one refused on the time check says the
     * phone's clock is wrong at once, the AUTH ACK of a phone that never authenticates included. A
     * queued frame may be its sender's clock, so it counts only on an authenticated connection of
     * [generation], and [AppConstants.WebSocket.CLOCK_FAULT_TIME_VERDICTS] in a row raise it.
     */
    fun noteTimeVerdict(mediatorFrame: Boolean, generation: Int) {
        val run = consecutiveTimeVerdicts.incrementAndGet()
        val raise = mediatorFrame || (authenticatedOn(generation) && run >= AppConstants.WebSocket.CLOCK_FAULT_TIME_VERDICTS)
        if (raise && !_raised.getAndUpdate { true }) {
            Logger.w(TAG, "This phone's clock looks wrong: frames fail the time check")
        }
    }

    /**
     * Raises [raised] when the mediator's `Date` ([serverTime]) and this phone's clock ([now]) are
     * further apart than [AppConstants.WebSocket.CLOCK_FAULT_SKEW_MS]. A phone more than a day
     * ahead has every frame dropped by the mediator, its AUTH included, and one more than 30 days
     * behind has an AUTH that is already expired, so neither receives a frame that fails the time
     * check; the header is the evidence that does not need one. A close clock changes nothing: the
     * next frame that unpacks lowers the fault.
     */
    fun noteMediatorDate(serverTime: Long, now: Long) {
        if (abs(now - serverTime) > AppConstants.WebSocket.CLOCK_FAULT_SKEW_MS && !_raised.getAndUpdate { true }) {
            Logger.w(TAG, "This phone's clock looks wrong: it is far from the mediator's")
            DiagLog.event(DiagCode.CLOCK_SKEW, DiagKey.BUCKET to DiagLog.bucket(abs(now - serverTime) / MS_PER_S))
        }
    }

    /** A frame unpacked, so its time fields passed: ends the run [noteTimeVerdict] counts and lowers [raised]. */
    fun noteFrameUnpacked() {
        consecutiveTimeVerdicts.set(0)
        _raised.value = false
    }

    /**
     * Whether the wall clock has run away from the monotonic one by more than
     * [AppConstants.WebSocket.CLOCK_MOVED_AFTER_AUTH_MS] since the AUTH of the connection of
     * [generation] was accepted: only a clock set by hand does that. False when that connection
     * has no anchor.
     */
    fun clockMovedSinceAuth(generation: Int): Boolean {
        val anchor = anchor?.takeIf { it.generation == generation } ?: return false
        val wallElapsed = wallClockMs() - anchor.wallMs
        val monotonicElapsed = elapsedRealtimeMs() - anchor.elapsedMs
        return abs(wallElapsed - monotonicElapsed) > AppConstants.WebSocket.CLOCK_MOVED_AFTER_AUTH_MS
    }

    /** The session ended: no fault carries into the next one. */
    fun reset() {
        _raised.value = false
        consecutiveTimeVerdicts.set(0)
    }
}

private const val MS_PER_S = 1_000L
