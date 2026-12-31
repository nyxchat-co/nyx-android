package com.nyx.nyxchat.domain.call

import com.nyx.nyxchat.domain.call.model.CallEndReason
import com.nyx.nyxchat.domain.call.model.CallId
import com.nyx.nyxchat.domain.call.model.CallOutcome
import com.nyx.nyxchat.domain.call.model.CallPhase
import com.nyx.nyxchat.domain.call.model.CallSignal
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** A ring handled on one device of the person, as that device tells it and as another one takes it. */
@OptIn(ExperimentalCoroutinesApi::class)
class CallManagerHandledElsewhereTest {

    private val callId = CallIds.HIGH_ID
    private val otherId = CallIds.OTHER_ID

    private class Told(val case: String, val told: List<Pair<CallId, Long>>, val steps: suspend CallHarness.() -> Unit)

    private suspend fun CallHarness.rings(age: Long = 2_000) {
        receive(offer(CallIds.HIGH_ID), ageMs = age)
        advance(CallConstants.QUEUED_OFFER_HOLD_MS)
    }

    private suspend fun CallHarness.wakesLocked() {
        environment.closeKeys()
        environment.keyguardLocked = true
        environment.inForeground = false
        handle(CallEvent.RingWake(1_700_000_000_000, 1_700_000_000_000, 1))
    }

    private suspend fun CallHarness.unlocks() {
        environment.openKeys()
        environment.keyguardLocked = false
        handle(CallEvent.SessionOpened)
    }

    @Test
    fun `a decline of the person is told to their other devices once, and nothing else is`() {
        val cases = listOf(
            Told("Decline of the ring", listOf(callId to 5_000L)) {
                rings()
                advance(3_000 - CallConstants.QUEUED_OFFER_HOLD_MS)
                handle(CallEvent.Decline)
            },
            Told("Decline of the waiting call", listOf(otherId to 0L)) {
                rings(0)
                receive(offer(otherId), from = CAROL)
                handle(CallEvent.DeclineWaiting)
            },
            Told("hang-up while accepting, before the answer is out", listOf(callId to 0L)) {
                receive(offer(callId))
                handle(CallEvent.Accept(com.nyx.nyxchat.domain.call.model.CallMedia.AUDIO))
                handle(CallEvent.HangUp)
            },
            Told("the system ends it while accepting", emptyList()) {
                receive(offer(callId))
                handle(CallEvent.Accept(com.nyx.nyxchat.domain.call.model.CallMedia.AUDIO))
                handle(CallEvent.SystemEnded)
            },
            Told("the system ends the ring", emptyList()) {
                receive(offer(callId))
                handle(CallEvent.SystemEnded)
            },
            Told("nobody answers", emptyList()) {
                receive(offer(callId))
                advance(CallConstants.ANSWERABLE_OFFER_AGE_MS)
            },
            Told("hang-up of a connected call", emptyList()) {
                answerUntilActive(callId)
                handle(CallEvent.HangUp)
            },
            Told("Decline before the call was known", listOf(callId to 3_000L)) {
                wakesLocked()
                handle(CallEvent.Decline)
                unlocks()
                receive(offer(callId), ageMs = 3_000, ringId = 1)
            },
        )

        for (row in cases) {
            runTest {
                val device = CallHarness(this)

                row.steps(device)

                assertEquals(row.case, row.told, device.effects.filterIsInstance<CallEffect.TellDeclined>().map { it.callId to it.ageMs })
            }
        }
    }

    private class Elsewhere(val case: String, val outcome: CallOutcome?, val phase: CallPhase, val before: suspend CallHarness.() -> Unit, val after: suspend CallHarness.() -> Unit = {})

    @Test
    fun `a decline on another device ends what rings or waits here as declined, and leaves what was answered here`() {
        val cases = listOf(
            Elsewhere("rings", CallOutcome.DECLINED, CallPhase.ENDED, { receive(offer(callId)) }),
            Elsewhere("its offer is held in the queue", CallOutcome.DECLINED, CallPhase.IDLE, {
                receive(offer(callId), ageMs = 3_000)
            }, { advance(CallConstants.QUEUED_OFFER_HOLD_MS) }),
            Elsewhere("heard before the offer", CallOutcome.DECLINED, CallPhase.IDLE, {}, { receive(offer(callId)) }),
            Elsewhere("heard while the push ring has no offer", CallOutcome.DECLINED, CallPhase.ENDED, {
                wakesLocked()
                unlocks()
            }, { receive(offer(callId), ageMs = 3_000, ringId = 1) }),
            Elsewhere("answered here, the PIN pad up", null, CallPhase.UNLOCKING, {
                environment.keyguardLocked = true
                environment.sessionUsable = false
                receive(offer(callId))
                handle(CallEvent.AnswerTapped)
            }),
            Elsewhere("accepting", null, CallPhase.ACCEPTING, {
                receive(offer(callId))
                handle(CallEvent.Accept(com.nyx.nyxchat.domain.call.model.CallMedia.AUDIO))
            }),
        )

        for (row in cases) {
            runTest {
                val device = CallHarness(this)
                row.before(device)
                val before = device.effects.filterIsInstance<CallEffect.LogCall>().size

                device.handle(CallEvent.DeclinedElsewhere(callId, BOB.conversationId))
                row.after(device)

                assertEquals(row.case, row.phase, device.state.phase)
                val outcomes = device.effects.filterIsInstance<CallEffect.LogCall>().drop(before).map { it.entry.outcome }
                assertEquals(row.case, row.outcome, outcomes.lastOrNull())
                assertTrue(row.case, device.sent().isEmpty())
                assertTrue(row.case, device.effects.none { it is CallEffect.NotifyMissedCall || it is CallEffect.TellDeclined })
                assertTrue(row.case, CallEffect.WithdrawMissedCall(callId) in device.effects)
            }
        }
    }

    @Test
    fun `a decline on another device takes the waiting call alone, and no call of another chat`() = runTest {
        val device = CallHarness(this)
        device.rings(0)
        device.receive(offer(otherId), from = CAROL)

        device.handle(CallEvent.DeclinedElsewhere(callId, CAROL.conversationId))
        val rang = device.state.phase
        device.handle(CallEvent.DeclinedElsewhere(otherId, CAROL.conversationId))

        assertEquals(CallPhase.RINGING, rang)
        assertEquals(CallPhase.RINGING, device.state.phase)
        assertEquals(null, device.state.waiting)
    }

    @Test
    fun `an offer declined elsewhere is kept with its candidates for a call back, and still settles a glare`() {
        runTest {
            // Their id is the lower, so the call back answers theirs
            val device = CallHarness(this, ids = listOf(CallIds.HIGH_ID))
            device.receive(offer(CallIds.LOW_ID), ageMs = 3_000)
            device.receive(CallSignal.Ice(CallIds.LOW_ID, 2, "peer", listOf(candidate(1)), complete = false))
            device.handle(CallEvent.DeclinedElsewhere(CallIds.LOW_ID, BOB.conversationId))
            device.take()

            assertTrue(device.handle(CallEvent.StartCall(BOB, com.nyx.nyxchat.domain.call.model.CallMedia.AUDIO)))
            device.handle(CallEvent.IceServersGranted(device.lastGrantToken(), grant()))
            device.handle(CallEvent.LocalDescriptionReady(CallIds.LOW_ID, device.lastOp(), sdp("ours")))

            assertEquals(CallPhase.ACCEPTING, device.state.phase)
            assertEquals(listOf(candidate(1)), device.effects.filterIsInstance<CallEffect.AddRemoteCandidates>().flatMap { it.candidates })
        }
        runTest {
            val device = CallHarness(this)
            device.callUntilOffered()
            device.take()

            device.handle(CallEvent.DeclinedElsewhere(CallIds.LOW_ID, BOB.conversationId))
            device.receive(offer(CallIds.LOW_ID))

            assertEquals(CallPhase.ACCEPTING, device.state.phase)
            assertFalse(device.sent().any { it is CallSignal.End && it.reason != CallEndReason.GLARE })
        }
    }

    @Test
    fun `a word comes before the offer of a ring that ended here, and the call is filed as declined`() {
        val ends = listOf<Pair<String, suspend CallHarness.() -> Unit>>(
            "cancelled by its caller" to { handle(CallEvent.RingCancelled(1)) },
            "run out here" to { advance(CallConstants.ANSWERABLE_OFFER_AGE_MS) },
        )
        for ((case, end) in ends) {
            runTest {
                val device = CallHarness(this)
                device.wakesLocked()
                device.end()
                device.unlocks()
                device.take()

                device.handle(CallEvent.DeclinedElsewhere(callId, BOB.conversationId))
                device.receive(offer(callId), ageMs = 3_000, ringId = 1)

                assertEquals(case, listOf(CallOutcome.DECLINED), device.effects.filterIsInstance<CallEffect.LogCall>().map { it.entry.outcome })
                assertTrue(case, device.effects.none { it is CallEffect.NotifyMissedCall || it is CallEffect.TellDeclined })
            }
        }
    }

    private class Kept(val case: String, val call: CallId, val outcome: CallOutcome?, val steps: suspend CallHarness.() -> Unit)

    /** A named offer rings on a locked app, Answer is tapped, and the PIN pad is up. */
    private suspend fun CallHarness.answersBehindThePad() {
        receive(offer(CallIds.HIGH_ID))
        environment.keyguardLocked = true
        environment.sessionUsable = false
        check(handle(CallEvent.AnswerTapped))
    }

    @Test
    fun `a word that finds an Answer on its way holds once that Answer is taken back, and not once the call is answered`() {
        val cases = listOf(
            Kept("the pad closed", callId, CallOutcome.DECLINED) {
                answersBehindThePad()
                handle(CallEvent.DeclinedElsewhere(callId, BOB.conversationId))
                assertEquals(CallPhase.UNLOCKING, state.phase)
                handle(CallEvent.AnswerTakenBack)
            },
            Kept("the app locked", callId, CallOutcome.DECLINED) {
                answersBehindThePad()
                handle(CallEvent.DeclinedElsewhere(callId, BOB.conversationId))
                handle(CallEvent.AppLocked)
            },
            Kept("the second caller's card", otherId, CallOutcome.DECLINED) {
                rings(0)
                receive(offer(otherId), from = CAROL)
                check(handle(CallEvent.AnswerWaitingTapped(otherId)))
                handle(CallEvent.DeclinedElsewhere(otherId, CAROL.conversationId))
                assertEquals(otherId, state.waiting?.callId)
                handle(CallEvent.AnswerTakenBack)
            },
            Kept("the generic ring, its offer read behind the pad", callId, CallOutcome.DECLINED) {
                wakesLocked()
                handle(CallEvent.AnswerTapped)
                handle(CallEvent.DeclinedElsewhere(callId, BOB.conversationId))
                environment.keysOpen = true
                receive(offer(callId), ageMs = 3_000, ringId = 1)
                handle(CallEvent.AnswerTakenBack)
            },
            Kept("answered, the microphone still to be granted", callId, null) {
                environment.microphoneGranted = false
                answersBehindThePad()
                handle(CallEvent.DeclinedElsewhere(callId, BOB.conversationId))
                environment.sessionUsable = true
                environment.keyguardLocked = false
                handle(CallEvent.PinVerified)
                assertEquals(CallPhase.RINGING, state.phase)
            },
        )

        for (row in cases) {
            runTest {
                val device = CallHarness(this)

                row.steps(device)

                val filed = device.effects.filterIsInstance<CallEffect.LogCall>().lastOrNull { it.entry.callId == row.call && it.entry.outcome == CallOutcome.DECLINED }
                assertEquals(row.case, row.outcome, filed?.entry?.outcome)
                assertEquals(row.case, null, device.state.waiting)
            }
        }
    }

    @Test
    fun `a word of another chat is not of the offer that comes`() = runTest {
        val device = CallHarness(this)

        device.handle(CallEvent.DeclinedElsewhere(callId, CAROL.conversationId))
        device.receive(offer(callId))

        assertEquals(CallPhase.RINGING, device.state.phase)
    }
}
