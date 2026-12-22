package com.nyx.nyxchat.data.call

import com.nyx.nyxchat.domain.call.CallEffect
import com.nyx.nyxchat.domain.call.model.CallFailure
import com.nyx.nyxchat.domain.call.model.CallId
import com.nyx.nyxchat.domain.call.model.CallSignal
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Sends the call signals one at a time, and a hang-up on a lane of its own (`docs/protocols/calls.md`, "On the device").
 *
 * An `end` never overtakes a signal of its own call: the mediator refuses a non-ring relay before the callee has taken the ring,
 * so an `end` ahead of its offer is lost and the offer then rings. The send of that call still going out is cancelled and
 * awaited first, which cuts a dial, a funding or a backoff at once; a frame it already wrote stays ahead of the `end` on the
 * same socket. What is still queued for the call is never sent.
 *
 * Every submitted signal is reported exactly once: with its outcome, or as failed when it was cancelled or skipped.
 */
class CallSendLanes(
    scope: CoroutineScope,
    private val send: suspend (CallEffect.SendSignal) -> RelayOutcome,
    private val report: suspend (CallEffect.SendSignal, RelayOutcome) -> Unit,
) {
    private val endEffects = Channel<CallEffect.SendSignal>(Channel.UNLIMITED)
    private val otherEffects = Channel<CallEffect.SendSignal>(Channel.UNLIMITED)

    private val lock = Any()
    private val endedCalls = LinkedHashSet<CallId>()
    private var inFlight: InFlight? = null

    private class InFlight(val callId: CallId, val job: Job)

    init {
        scope.launch {
            for (effect in endEffects) {
                stopSending(effect.signal.callId)
                deliver(effect)
            }
        }
        scope.launch {
            for (effect in otherEffects) {
                var outcome: RelayOutcome = RelayOutcome.Failed(CallFailure.UNAVAILABLE, mayHaveBeenQueued = true)
                val job = synchronized(lock) {
                    if (effect.signal.callId in endedCalls) return@synchronized null
                    launch { outcome = send(effect) }.also { inFlight = InFlight(effect.signal.callId, it) }
                }
                if (job == null) {
                    reportFinally(effect, RelayOutcome.Failed(CallFailure.UNAVAILABLE, mayHaveBeenQueued = false))
                    continue
                }
                try {
                    job.join()
                } finally {
                    synchronized(lock) { if (inFlight?.job === job) inFlight = null }
                    reportFinally(effect, outcome)
                }
            }
        }
    }

    fun submit(effect: CallEffect.SendSignal) {
        (if (effect.signal is CallSignal.End) endEffects else otherEffects).trySend(effect)
    }

    private suspend fun stopSending(callId: CallId) {
        val sending = synchronized(lock) {
            endedCalls.remove(callId)
            endedCalls.add(callId)
            if (endedCalls.size > MAX_ENDED_CALLS) endedCalls.remove(endedCalls.first())
            inFlight?.takeIf { it.callId == callId }?.job
        }
        sending?.cancelAndJoin()
    }

    private suspend fun deliver(effect: CallEffect.SendSignal) {
        var outcome: RelayOutcome = RelayOutcome.Failed(CallFailure.UNAVAILABLE, mayHaveBeenQueued = true)
        try {
            outcome = send(effect)
        } finally {
            reportFinally(effect, outcome)
        }
    }

    private suspend fun reportFinally(effect: CallEffect.SendSignal, outcome: RelayOutcome) = withContext(NonCancellable) { report(effect, outcome) }

    private companion object {
        /** Calls whose `end` went out and whose queued signals are dropped; a call is seldom ended twice in a row of this length. */
        const val MAX_ENDED_CALLS = 16
    }
}
