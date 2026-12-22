package com.nyx.nyxchat.data.call

import com.nyx.nyxchat.domain.call.BOB
import com.nyx.nyxchat.domain.call.CallEffect
import com.nyx.nyxchat.domain.call.CallIds
import com.nyx.nyxchat.domain.call.model.CallEndReason
import com.nyx.nyxchat.domain.call.model.CallFailure
import com.nyx.nyxchat.domain.call.model.CallMedia
import com.nyx.nyxchat.domain.call.model.CallSignal
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class CallSendLanesTest {
    private val offer = CallEffect.SendSignal(BOB, CallSignal.Offer(CallIds.LOW_ID, 1, CallMedia.AUDIO, "sdp"))
    private val ice = CallEffect.SendSignal(BOB, CallSignal.Ice(CallIds.LOW_ID, 2, "ufrag", emptyList(), complete = true))
    private val end = CallEffect.SendSignal(BOB, CallSignal.End(CallIds.LOW_ID, 3, CallEndReason.CANCELLED))
    private val otherOffer = CallEffect.SendSignal(BOB, CallSignal.Offer(CallIds.HIGH_ID, 1, CallMedia.AUDIO, "sdp"))

    private val cancelled = RelayOutcome.Failed(CallFailure.UNAVAILABLE, mayHaveBeenQueued = true)
    private val skipped = RelayOutcome.Failed(CallFailure.UNAVAILABLE, mayHaveBeenQueued = false)

    @Test
    fun `should cut the offer still going out before its hang-up is sent, and skip what is queued behind it`() = runTest {
        val held = CompletableDeferred<RelayOutcome>()
        val log = mutableListOf<String>()
        val reports = mutableListOf<Pair<CallSignal, RelayOutcome>>()
        val lanes = CallSendLanes(
            TestScope(StandardTestDispatcher(testScheduler)),
            send = { effect ->
                log += "send ${effect.signal.seq}"
                try {
                    if (effect === offer) held.await() else RelayOutcome.Acked
                } finally {
                    log += "done ${effect.signal.seq}"
                }
            },
            report = { effect, outcome -> reports += effect.signal to outcome },
        )

        lanes.submit(offer)
        lanes.submit(ice)
        runCurrent()
        lanes.submit(end)
        runCurrent()

        assertEquals(listOf("send 1", "done 1", "send 3", "done 3"), log)
        assertEquals(setOf(offer.signal to cancelled, ice.signal to skipped, end.signal to RelayOutcome.Acked), reports.toSet())
        assertEquals(3, reports.size)
    }

    @Test
    fun `should not hold a hang-up back behind another call's offer`() = runTest {
        val held = CompletableDeferred<RelayOutcome>()
        val sent = mutableListOf<CallSignal>()
        val reports = mutableListOf<CallSignal>()
        val lanes = CallSendLanes(
            TestScope(StandardTestDispatcher(testScheduler)),
            send = { effect ->
                sent += effect.signal
                if (effect === otherOffer) held.await() else RelayOutcome.Acked
            },
            report = { effect, _ -> reports += effect.signal },
        )

        lanes.submit(otherOffer)
        runCurrent()
        lanes.submit(end)
        runCurrent()

        assertEquals(listOf(otherOffer.signal, end.signal), sent)
        assertEquals(listOf(end.signal), reports)
        held.complete(RelayOutcome.Acked)
        runCurrent()
        assertEquals(listOf(end.signal, otherOffer.signal), reports)
    }
}
