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
import kotlinx.coroutines.test.advanceTimeBy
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
            send = { effect, _ ->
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
    fun `no end goes behind an answer the relay did not take`() = runTest {
        val answer = CallEffect.SendSignal(BOB, CallSignal.Answer(CallIds.LOW_ID, 1, 1L, CallMedia.AUDIO, "sdp"), answersRing = true)
        class Row(val case: String, val outcome: RelayOutcome?, val hungUpWhileItGoes: Boolean, val sent: List<CallEffect.SendSignal>, val written: Boolean = true)
        for (row in listOf(
            Row("taken, hung up while it goes", RelayOutcome.Acked, true, listOf(answer, end)),
            Row("perhaps taken, hung up while it goes", cancelled, true, listOf(answer, end)),
            Row("refused, hung up while it goes", skipped, true, listOf(answer)),
            Row("written, no word from the relay yet, hung up while it goes", null, true, listOf(answer, end)),
            Row("never written, hung up while it goes", null, true, listOf(answer), written = false),
            Row("taken, hung up after", RelayOutcome.Acked, false, listOf(answer, ice, end)),
            Row("perhaps taken, ended after", cancelled, false, listOf(answer, end)),
            Row("refused, ended after", skipped, false, listOf(answer)),
        )) {
            val held = CompletableDeferred<RelayOutcome>()
            val sent = mutableListOf<CallEffect.SendSignal>()
            val reports = mutableListOf<CallSignal>()
            val lanes = CallSendLanes(
                TestScope(StandardTestDispatcher(testScheduler)),
                send = { effect, mayBeOut ->
                    sent += effect
                    if (effect !== answer) return@CallSendLanes RelayOutcome.Acked
                    if (row.written) mayBeOut(true)
                    held.await().also { if (it == skipped) mayBeOut(false) }
                },
                report = { effect, _ -> reports += effect.signal },
            )

            lanes.submit(answer)
            if (!row.hungUpWhileItGoes) lanes.submit(ice)
            runCurrent()
            if (row.hungUpWhileItGoes) lanes.submit(end)
            runCurrent()
            if (row.outcome != null) held.complete(row.outcome) else advanceTimeBy(5_001)
            runCurrent()
            if (!row.hungUpWhileItGoes) lanes.submit(end)
            runCurrent()

            assertEquals(row.case, row.sent, sent)
            // Every submitted signal is reported once, sent or not
            val submitted = listOfNotNull(answer, ice.takeUnless { row.hungUpWhileItGoes }, end).map { it.signal }
            assertEquals(row.case, submitted.size, reports.size)
            assertEquals(row.case, submitted.toSet(), reports.toSet())
        }
    }

    @Test
    fun `the end of a call that connected goes, with no word on its answer`() = runTest {
        val answer = CallEffect.SendSignal(BOB, CallSignal.Answer(CallIds.LOW_ID, 1, 1L, CallMedia.AUDIO, "sdp"), answersRing = true)
        val hangUp = CallEffect.SendSignal(BOB, CallSignal.End(CallIds.LOW_ID, 3, CallEndReason.HANGUP), connected = true)
        val sent = mutableListOf<CallEffect.SendSignal>()
        val lanes = CallSendLanes(
            TestScope(StandardTestDispatcher(testScheduler)),
            send = { effect, _ ->
                sent += effect
                if (effect === answer) CompletableDeferred<RelayOutcome>().await() else RelayOutcome.Acked
            },
            report = { _, _ -> },
        )

        lanes.submit(answer)
        runCurrent()
        lanes.submit(hangUp)
        runCurrent()

        assertEquals(listOf(answer, hangUp), sent)
    }

    @Test
    fun `neither an answer still waiting its turn nor its hang-up goes`() = runTest {
        val answer = CallEffect.SendSignal(BOB, CallSignal.Answer(CallIds.LOW_ID, 1, 1L, CallMedia.AUDIO, "sdp"), answersRing = true)
        val held = CompletableDeferred<RelayOutcome>()
        val sent = mutableListOf<CallEffect.SendSignal>()
        val lanes = CallSendLanes(
            TestScope(StandardTestDispatcher(testScheduler)),
            send = { effect, _ ->
                sent += effect
                if (effect === otherOffer) held.await() else RelayOutcome.Acked
            },
            report = { _, _ -> },
        )

        lanes.submit(otherOffer)
        lanes.submit(answer)
        runCurrent()
        lanes.submit(end)
        runCurrent()
        held.complete(RelayOutcome.Acked)
        runCurrent()

        assertEquals(listOf(otherOffer), sent)
    }

    @Test
    fun `should not hold a hang-up back behind another call's offer`() = runTest {
        val held = CompletableDeferred<RelayOutcome>()
        val sent = mutableListOf<CallSignal>()
        val reports = mutableListOf<CallSignal>()
        val lanes = CallSendLanes(
            TestScope(StandardTestDispatcher(testScheduler)),
            send = { effect, _ ->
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
