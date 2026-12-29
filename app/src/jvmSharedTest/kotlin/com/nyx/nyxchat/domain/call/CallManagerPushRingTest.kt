package com.nyx.nyxchat.domain.call

import com.nyx.nyxchat.domain.call.model.CallDirection
import com.nyx.nyxchat.domain.call.model.CallEndReason
import com.nyx.nyxchat.domain.call.model.CallEnded
import com.nyx.nyxchat.domain.call.model.CallLogEntry
import com.nyx.nyxchat.domain.call.model.CallMedia
import com.nyx.nyxchat.domain.call.model.CallOutcome
import com.nyx.nyxchat.domain.call.model.CallPhase
import com.nyx.nyxchat.domain.call.model.CallPresentation
import com.nyx.nyxchat.domain.call.model.CallSignal
import com.nyx.nyxchat.domain.call.model.GroupHandOver
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The push-woken ring (`docs/protocols/calls.md`, "State machine"): a ring wake rings generically from
 * memory and dials nothing by itself; Answer leads through the PIN to `FETCHING`; the drained
 * offer is tied to the ring by time, and an outcome given without keys files the offer that
 * drains after the next PIN. Pure JVM on virtual time.
 */
class CallManagerPushRingTest {

    private val callId = CallIds.MID_ID

    /** A ring wake whose transit the network clock measures as [transitMs]. */
    private fun wake(transitMs: Long = 2_000, ringId: Long = 1L): CallEvent.RingWake = CallEvent.RingWake(sentTimeMs = 1_700_000_000_000, networkNowMs = 1_700_000_000_000 + transitMs, ringId = ringId)

    private fun lockedWithoutKeys(device: CallHarness) {
        device.environment.closeKeys()
        device.environment.keyguardLocked = true
        device.environment.inForeground = false
    }

    // the generic ring

    @Test
    fun `should ring generically from memory and touch nothing when a ring wake arrives without keys`() = runTest {
        // Given
        val device = CallHarness(this)
        lockedWithoutKeys(device)

        // When
        val taken = device.handle(wake())

        // Then
        assertTrue(taken)
        assertEquals(CallPhase.PENDING_UNLOCK, device.state.phase)
        assertNull("no offer, nothing to name", device.state.call)
        assertFalse(device.state.isEngaged)
        assertTrue(device.take().isEmpty())
        assertTrue(device.seen.marks.isEmpty())
    }

    @Test
    fun `should never dial from a ring wake except the foreground redial after 5 s with a usable session`() = runTest {
        for (keys in listOf(true, false)) {
            for (usable in listOf(true, false)) {
                for (keyguard in listOf(true, false)) {
                    for (foreground in listOf(true, false)) {
                        if (usable && !keys) continue
                        // Given
                        val device = CallHarness(this)
                        device.environment.keysOpen = keys
                        device.environment.sessionUsable = usable
                        device.environment.keyguardLocked = keyguard
                        device.environment.inForeground = foreground
                        val case = "keys=$keys usable=$usable keyguard=$keyguard foreground=$foreground"

                        // When
                        device.handle(wake())
                        val atOnce = device.take()
                        device.advance(CallConstants.FOREGROUND_REDIAL_MS)
                        val afterFiveSeconds = device.take()

                        // Then
                        assertTrue(case, atOnce.isEmpty())
                        val redials = if (foreground && usable) listOf<CallEffect>(CallEffect.FetchCallLane) else emptyList()
                        assertEquals(case, redials, afterFiveSeconds)
                    }
                }
            }
        }
    }

    @Test
    fun `should not redial when the offer arrives over the live socket within 5 s`() = runTest {
        // Given
        val device = CallHarness(this)
        device.handle(wake())

        // When
        device.advance(2_000)
        device.receive(offer(callId))
        device.advance(CallConstants.FOREGROUND_REDIAL_MS)

        // Then
        assertEquals(CallPhase.RINGING, device.state.phase)
        assertTrue(device.effects.none { it == CallEffect.FetchCallLane })
    }

    @Test
    fun `should end at the local deadline with a missed notification and remember it`() = runTest {
        for ((transit, deadline) in listOf(2_000L to 48_000L, 45_000L to 10_000L, -5_000L to 50_000L)) {
            // Given
            val device = CallHarness(this)
            lockedWithoutKeys(device)
            device.handle(wake(transit))

            // When
            device.advance(deadline - 1)
            val stillRinging = device.state.phase
            device.advance(1)

            // Then
            assertEquals("transit $transit", CallPhase.PENDING_UNLOCK, stillRinging)
            assertEquals("transit $transit", CallEnded(CallOutcome.MISSED, null, null), device.state.ended)
            assertEquals("transit $transit", listOf<CallEffect>(CallEffect.NotifyMissedCall), device.take())
        }
    }

    @Test
    fun `should ring 40 s when no network time is available`() = runTest {
        // Given
        val device = CallHarness(this)
        lockedWithoutKeys(device)
        device.handle(CallEvent.RingWake(sentTimeMs = 1_700_000_000_000, networkNowMs = null, ringId = 1L))

        // When
        device.advance(CallConstants.RING_WAKE_WITHOUT_NETWORK_TIME_MS - 1)
        val stillRinging = device.state.phase
        device.advance(1)

        // Then
        assertEquals(CallPhase.PENDING_UNLOCK, stillRinging)
        assertEquals(CallPhase.ENDED, device.state.phase)
    }

    @Test
    fun `should ignore a second ring wake while one rings and during an engaged call`() = runTest {
        // Given
        val ringing = CallHarness(this)
        ringing.handle(wake())
        val engaged = CallHarness(this)
        engaged.callUntilOffered()

        // When
        val second = ringing.handle(wake())
        val duringCall = engaged.handle(wake())

        // Then
        assertFalse(second)
        assertFalse(duringCall)
        assertEquals(CallPhase.OFFERED, engaged.state.phase)
    }

    @Test
    fun `should refuse a system answer while the ring needs the PIN and raise the full-screen ring`() = runTest {
        // Given
        val device = CallHarness(this)
        lockedWithoutKeys(device)
        device.handle(wake())

        // When
        val answered = device.handle(CallEvent.SystemAnswer)

        // Then
        assertFalse(answered)
        assertEquals(CallPhase.PENDING_UNLOCK, device.state.phase)
        assertEquals(listOf<CallEffect>(CallEffect.RaiseFullScreenRing), device.take())
    }

    // Answer, the PIN and FETCHING

    @Test
    fun `should go through the PIN to FETCHING and ring named with the first fresh offer`() = runTest {
        // Given
        val device = CallHarness(this)
        lockedWithoutKeys(device)
        device.handle(wake())

        // When
        device.handle(CallEvent.AnswerTapped)
        val unlocking = device.state
        device.handle(CallEvent.PinVerified)
        val fetching = device.state.phase
        val dial = device.take()
        device.environment.openKeys()
        device.handle(CallEvent.SessionOpened)
        device.handle(CallEvent.Authenticated)
        device.receive(offer(callId, CallMedia.VIDEO), ageMs = 9_000)

        // Then
        assertEquals(CallPhase.UNLOCKING, unlocking.phase)
        assertTrue(unlocking.pinRequested)
        assertEquals(CallPhase.FETCHING, fetching)
        assertEquals(listOf<CallEffect>(CallEffect.FetchCallLane), dial)
        assertEquals("Answer asked for the PIN, so the drained offer is answered", CallPhase.ACCEPTING, device.state.phase)
        val view = requireNotNull(device.state.call)
        assertEquals("the PIN names it over the keyguard", CallPresentation.NAMED, view.presentation)
        assertEquals(CallMedia.VIDEO, view.requestedMedia)
        assertEquals(CallMedia.AUDIO, view.localMedia)
    }

    @Test
    fun `should skip the PIN and fetch at once when Answer is tapped with a usable session and the keyguard unlocked`() = runTest {
        // Given
        val device = CallHarness(this)
        device.environment.inForeground = false
        device.handle(wake())

        // When
        device.handle(CallEvent.AnswerTapped)
        val fetching = device.state
        val dial = device.take()
        device.handle(CallEvent.SessionOpened)
        device.handle(CallEvent.Authenticated)
        device.receive(offer(callId, CallMedia.VIDEO), ageMs = 9_000)

        // Then
        assertEquals(CallPhase.FETCHING, fetching.phase)
        assertFalse(fetching.pinRequested)
        assertEquals(listOf<CallEffect>(CallEffect.FetchCallLane), dial)
        assertEquals("Answer was the consent, so the fetched offer is answered", CallPhase.ACCEPTING, device.state.phase)
        assertEquals(CallMedia.AUDIO, device.state.call?.localMedia)
    }

    @Test
    fun `should ring named instead of answering the fetched offer while the microphone is not granted`() = runTest {
        // Given - Answer on a generic push ring, on an open phone
        val device = CallHarness(this)
        device.environment.microphoneGranted = false
        device.handle(wake())
        device.handle(CallEvent.AnswerTapped)

        // When
        device.receive(offer(callId))

        // Then
        assertEquals(CallPhase.RINGING, device.state.phase)
        assertEquals(CallPresentation.NAMED, device.state.call?.presentation)
        assertTrue(device.state.ringsAloud)
    }

    @Test
    fun `should want the way to the mediator from the person's Answer on, and not once the ring is over or locked`() = runTest {
        data class End(val name: String, val end: suspend CallHarness.() -> Unit)
        listOf(
            End("declined") { handle(CallEvent.Decline) },
            End("cancelled") { handle(CallEvent.RingCancelled(1)) },
            End("ran out") { advance(CallConstants.CALLER_RING_TIMEOUT_MS) },
            End("locked") { handle(CallEvent.AppLocked) },
            End("nothing found") {
                environment.openKeys()
                handle(CallEvent.PinVerified)
                assertTrue("while it is fetched", state.wantsRoute)
                advance(CallConstants.FETCH_WAIT_MS)
            },
            End("read") {
                environment.openKeys()
                handle(CallEvent.PinVerified)
                receive(offer(callId))
            },
        ).forEach { (name, end) ->
            val device = CallHarness(this, FakeCallEnvironment().apply { closeKeys() })
            device.handle(wake())
            device.handle(CallEvent.SystemAnswer)
            assertFalse("$name: it only rings, whoever but the person answers", device.state.wantsRoute)

            device.handle(CallEvent.AnswerTapped)
            assertTrue("$name: answered", device.state.wantsRoute)
            device.end()

            assertFalse(name, device.state.wantsRoute)
        }
    }

    @Test
    fun `should wait 30 s for a connection over Tor and 15 s after it`() = runTest {
        val device = CallHarness(this)
        device.environment.usesTor = true
        device.handle(wake())
        device.handle(CallEvent.AnswerTapped)

        device.advance(CallConstants.FETCH_WAIT_TOR_MS - 1)
        device.handle(CallEvent.Authenticated)
        device.advance(CallConstants.FETCH_WAIT_MS - 1)
        assertEquals(CallPhase.FETCHING, device.state.phase)

        device.advance(1)
        assertEquals(CallPhase.ENDED, device.state.phase)
    }

    @Test
    fun `should end FETCHING as missed 15 s after AUTH without an offer and file a late offer queued before it`() = runTest {
        // Given
        val device = CallHarness(this)
        device.environment.inForeground = false
        device.handle(wake())
        device.handle(CallEvent.AnswerTapped)
        device.advance(5_000)
        device.handle(CallEvent.Authenticated)
        device.take()

        // When
        device.advance(CallConstants.FETCH_WAIT_MS - 1)
        val stillFetching = device.state.phase
        device.advance(1)
        val endedEffects = device.take()
        device.advance(1_000)
        device.receive(offer(callId), ageMs = 30_000)

        // Then
        assertEquals(CallPhase.FETCHING, stillFetching)
        assertTrue("the screen says Call ended; no notification", endedEffects.isEmpty())
        assertEquals(CallPhase.ENDED, device.state.phase)
        assertEquals(
            listOf<CallEffect>(CallEffect.LogCall(CallLogEntry(callId, "conv-bob", CallDirection.INCOMING, CallMedia.AUDIO, CallOutcome.MISSED, connected = false))),
            device.take(),
        )
    }

    @Test
    fun `should end FETCHING as missed when the drained offer is stale, and still ring a fresh one after it`() = runTest {
        // Given
        val device = CallHarness(this)
        device.environment.inForeground = false
        device.handle(wake(transitMs = 58_000))
        device.handle(CallEvent.AnswerTapped)
        device.take()

        // When
        device.receive(offer(callId), ageMs = 60_000)
        val afterStale = device.state
        val staleEffects = device.take()
        device.receive(offer(CallIds.OTHER_ID), from = CAROL, ageMs = 3_000)
        device.advance(CallConstants.QUEUED_OFFER_HOLD_MS)

        // Then
        assertEquals(CallPhase.ENDED, afterStale.phase)
        assertEquals(CallOutcome.MISSED, afterStale.ended?.outcome)
        assertEquals(
            listOf<CallEffect>(CallEffect.LogCall(CallLogEntry(callId, "conv-bob", CallDirection.INCOMING, CallMedia.AUDIO, CallOutcome.MISSED, connected = false))),
            staleEffects,
        )
        assertEquals(CallPhase.RINGING, device.state.phase)
        assertEquals(CallIds.OTHER_ID, device.state.call?.callId)
    }

    @Test
    fun `should answer the first of two fresh drained offers and make the second call waiting`() = runTest {
        // Given
        val device = CallHarness(this)
        device.environment.inForeground = false
        device.handle(wake())
        device.handle(CallEvent.AnswerTapped)

        // When
        device.receive(offer(callId), ageMs = 8_000)
        device.receive(offer(CallIds.OTHER_ID), from = CAROL, ageMs = 4_000)

        // Then
        assertEquals(CallPhase.ACCEPTING, device.state.phase)
        assertEquals(callId, device.state.call?.callId)
        assertEquals(CallIds.OTHER_ID, device.state.waiting?.callId)
    }

    @Test
    fun `should go back to the generic ring when the session closes during FETCHING`() = runTest {
        // Given
        val device = CallHarness(this)
        device.environment.inForeground = false
        device.handle(wake())
        device.handle(CallEvent.AnswerTapped)

        // When
        device.environment.closeKeys()
        device.handle(CallEvent.SessionClosed)

        // Then
        assertEquals(CallPhase.PENDING_UNLOCK, device.state.phase)
        device.advance(48_000)
        assertEquals("the wake's own deadline still holds", CallPhase.ENDED, device.state.phase)
    }

    // the caller's cancel

    private fun missedLog(): CallEffect = CallEffect.LogCall(CallLogEntry(callId, "conv-bob", CallDirection.INCOMING, CallMedia.AUDIO, CallOutcome.MISSED, connected = false))

    @Test
    fun `should end the ring with one notice when its id is cancelled and file the offer drained later without a second`() = runTest {
        // Given
        val device = CallHarness(this)
        lockedWithoutKeys(device)
        device.handle(wake(ringId = 5L))
        device.advance(3_000)

        // When
        val taken = device.handle(CallEvent.RingCancelled(5L))
        val effects = device.take()
        device.advance(20_000)
        device.environment.openKeys()
        device.handle(CallEvent.SessionOpened)
        device.receive(offer(callId), ageMs = 23_000)

        // Then
        assertTrue(taken)
        assertEquals(CallEnded(CallOutcome.MISSED, null, null), device.state.ended)
        assertEquals(listOf<CallEffect>(CallEffect.NotifyMissedCall), effects)
        assertEquals(listOf(missedLog()), device.take())
    }

    @Test
    fun `should end a ring that waits for the PIN when its id is cancelled`() = runTest {
        // Given
        val device = CallHarness(this)
        lockedWithoutKeys(device)
        device.handle(wake(ringId = 5L))
        device.handle(CallEvent.AnswerTapped)

        // When
        device.handle(CallEvent.RingCancelled(5L))

        // Then
        assertEquals(CallPhase.ENDED, device.state.phase)
        assertEquals(CallEnded(CallOutcome.MISSED, null, null), device.state.ended)
    }

    @Test
    fun `should keep ringing when another id is cancelled`() = runTest {
        val device = CallHarness(this)
        lockedWithoutKeys(device)
        device.handle(wake(ringId = 5L))

        device.handle(CallEvent.RingCancelled(6L))

        assertEquals(CallPhase.PENDING_UNLOCK, device.state.phase)
        assertTrue(device.take().isEmpty())
    }

    @Test
    fun `should keep ringing until every wake id of the ring is cancelled`() = runTest {
        // Given
        val device = CallHarness(this)
        lockedWithoutKeys(device)
        device.handle(wake(ringId = 5L))
        device.handle(wake(ringId = 6L))

        // When
        device.handle(CallEvent.RingCancelled(5L))
        val afterFirst = device.state.phase
        device.handle(CallEvent.RingCancelled(6L))

        // Then
        assertEquals(CallPhase.PENDING_UNLOCK, afterFirst)
        assertEquals(CallPhase.ENDED, device.state.phase)
        assertEquals(listOf<CallEffect>(CallEffect.NotifyMissedCall), device.take())
    }

    @Test
    fun `should ring until the latest deadline of the wakes whose caller still calls`() = runTest {
        // The transits put a wake's own deadline at 50 s after it came, or at 10 s
        class Case(val name: String, val second: CallEvent.RingWake, val secondAt: Long, val cancelled: Long?, val pinPad: Boolean = false, val endsAt: Long)
        val cases = listOf(
            Case("both call", wake(0, ringId = 6), secondAt = 40_000, cancelled = null, endsAt = 90_000),
            Case("both call, under the PIN pad", wake(0, ringId = 6), secondAt = 40_000, cancelled = null, pinPad = true, endsAt = 100_000),
            Case("the first gave up", wake(0, ringId = 6), secondAt = 40_000, cancelled = 5, endsAt = 90_000),
            Case("the second gave up", wake(0, ringId = 6), secondAt = 40_000, cancelled = 6, endsAt = 50_000),
            Case("the second ends sooner", wake(40_000, ringId = 6), secondAt = 20_000, cancelled = null, endsAt = 50_000),
            Case("the second ends sooner and the first gave up", wake(40_000, ringId = 6), secondAt = 20_000, cancelled = 5, endsAt = 30_000),
        )
        for (case in cases) {
            // Given
            val device = CallHarness(this)
            lockedWithoutKeys(device)
            val start = device.now
            device.handle(wake(0, ringId = 5))
            if (case.pinPad) device.handle(CallEvent.AnswerTapped)

            // When
            device.advance(case.secondAt)
            device.handle(case.second)
            device.advance(1_000)
            case.cancelled?.let { device.handle(CallEvent.RingCancelled(it)) }
            device.advance(start + case.endsAt - 1 - device.now)
            val before = device.state.phase
            device.advance(1)

            // Then
            assertEquals(case.name, if (case.pinPad) CallPhase.UNLOCKING else CallPhase.PENDING_UNLOCK, before)
            assertEquals(case.name, CallPhase.ENDED, device.state.phase)
        }
    }

    @Test
    fun `should end an answered ring only for a stale offer of its own last caller`() = runTest {
        class Case(val name: String, val offerAge: Long, val second: Boolean = false, val cancelled: Long? = null, val ends: Boolean)
        // The first wake came 60 s ago and the second 20 s ago
        val cases = listOf(
            Case("its own", offerAge = 60_000, ends = true),
            Case("its own, given up", offerAge = 60_000, cancelled = 5, ends = true),
            Case("one from hours before", offerAge = 6 * 3_600_000, ends = false),
            Case("the first caller's, and a second calls", offerAge = 60_000, second = true, ends = false),
            Case("the first caller's who gave up, and a second calls", offerAge = 60_000, second = true, cancelled = 5, ends = false),
        )
        for (case in cases) {
            // Given
            val device = CallHarness(this)
            device.environment.inForeground = false
            device.handle(wake(0, ringId = 5))
            device.advance(40_000)
            if (case.second) device.handle(wake(0, ringId = 6))
            device.handle(CallEvent.AnswerTapped)
            case.cancelled?.let { device.handle(CallEvent.RingCancelled(it)) }
            device.advance(14_000)
            device.handle(CallEvent.Authenticated)
            device.advance(6_000)
            device.take()

            // When
            device.receive(offer(callId), ageMs = case.offerAge)
            val phase = device.state.phase
            val notices = device.take().count { it is CallEffect.NotifyMissedCall }
            device.receive(offer(CallIds.OTHER_ID), from = CAROL, ageMs = 1_000)

            // Then
            assertEquals(case.name, if (case.ends) CallPhase.ENDED else CallPhase.FETCHING, phase)
            assertEquals("${case.name}: the screen says it, or a notice", if (case.ends) 0 else 1, notices)
            assertEquals("${case.name}: the live call needs no second Answer", if (case.ends) CallPhase.RINGING else CallPhase.ACCEPTING, device.state.phase)
        }
    }

    @Test
    fun `should not ring a wake whose id was cancelled before it arrived, until the id is forgotten`() = runTest {
        // Given
        val device = CallHarness(this)
        lockedWithoutKeys(device)
        device.handle(CallEvent.RingCancelled(5L))

        // When
        val early = device.handle(wake(ringId = 5L))
        device.advance(CallConstants.SETTLED_RING_KEPT_MS + 1)
        val late = device.handle(wake(ringId = 5L))

        // Then
        assertFalse(early)
        assertTrue(late)
        assertEquals(CallPhase.PENDING_UNLOCK, device.state.phase)
    }

    @Test
    fun `should not ring a replayed wake of a ring that ended`() = runTest {
        val device = CallHarness(this)
        lockedWithoutKeys(device)
        device.handle(wake(ringId = 5L))
        device.handle(CallEvent.Decline)
        device.take()

        val replayed = device.handle(wake(ringId = 5L))

        assertFalse(replayed)
        assertEquals(CallPhase.ENDED, device.state.phase)
    }

    @Test
    fun `should leave FETCHING to the lane when its id is cancelled`() = runTest {
        val device = CallHarness(this)
        device.environment.inForeground = false
        device.handle(wake(ringId = 5L))
        device.handle(CallEvent.AnswerTapped)

        device.handle(CallEvent.RingCancelled(5L))

        assertEquals(CallPhase.FETCHING, device.state.phase)
    }

    @Test
    fun `should leave a ringing offer to the lane when its wake id is cancelled`() = runTest {
        val device = CallHarness(this)
        device.handle(wake(ringId = 5L))
        device.receive(offer(callId))

        device.handle(CallEvent.RingCancelled(5L))

        assertEquals(CallPhase.RINGING, device.state.phase)
    }

    @Test
    fun `should send nothing and post nothing when the ring was declined and its id is cancelled`() = runTest {
        val device = CallHarness(this)
        lockedWithoutKeys(device)
        device.handle(wake(ringId = 5L))
        device.handle(CallEvent.Decline)
        device.take()

        device.handle(CallEvent.RingCancelled(5L))

        assertEquals(CallEnded(CallOutcome.DECLINED, null, null), device.state.ended)
        assertTrue(device.take().isEmpty())
    }

    // matching without a token

    @Test
    fun `should file an offer queued before a decline as declined and ring one queued after it`() = runTest {
        // Given: a generic ring without keys, declined at t = 10 s
        val device = CallHarness(this, ids = emptyList())
        lockedWithoutKeys(device)
        device.handle(wake())
        device.advance(10_000)
        device.handle(CallEvent.Decline)
        val declineEffects = device.take()
        val afterDecline = device.state.ended

        // When: the next PIN at t = 25 s, and the call lane drains
        device.advance(15_000)
        device.environment.openKeys()
        device.environment.keyguardLocked = false
        device.handle(CallEvent.SessionOpened)
        device.receive(offer(callId), ageMs = 16_000)
        val queuedBefore = device.state.phase
        val filed = device.take()
        device.receive(offer(CallIds.OTHER_ID), from = CAROL, ageMs = 14_000)
        device.advance(CallConstants.QUEUED_OFFER_HOLD_MS)

        // Then
        assertTrue("a decline without keys sends and writes nothing", declineEffects.isEmpty())
        assertEquals(CallEnded(CallOutcome.DECLINED, null, null), afterDecline)
        assertEquals(CallPhase.ENDED, queuedBefore)
        assertEquals(
            listOf<CallEffect>(CallEffect.LogCall(CallLogEntry(callId, "conv-bob", CallDirection.INCOMING, CallMedia.AUDIO, CallOutcome.DECLINED, connected = false))),
            filed,
        )
        assertTrue("nothing is sent for a decline filed later", device.sent().isEmpty())
        assertEquals(CallSeenMark.ENDED, device.seen.marks[callId])
        assertEquals(CallPhase.RINGING, device.state.phase)
        assertEquals(CallIds.OTHER_ID, device.state.call?.callId)
    }

    @Test
    fun `should file an offer queued before a ring that reached its deadline as missed`() = runTest {
        // Given: the ring runs out at t = 48 s
        val device = CallHarness(this)
        lockedWithoutKeys(device)
        device.handle(wake())
        device.advance(48_000)
        device.take()

        // When: the next PIN 2 min later; the offer is still in the queue and stale by then
        device.advance(120_000)
        device.environment.openKeys()
        device.handle(CallEvent.SessionOpened)
        device.receive(offer(callId), ageMs = 169_000)

        // Then
        assertEquals(
            listOf<CallEffect>(CallEffect.LogCall(CallLogEntry(callId, "conv-bob", CallDirection.INCOMING, CallMedia.AUDIO, CallOutcome.MISSED, connected = false))),
            device.take(),
        )
    }

    @Test
    fun `should forget the outcome on a process death so a fresh drained offer rings again`() = runTest {
        // Given: a decline without keys, then the process dies
        val first = CallHarness(this)
        lockedWithoutKeys(first)
        first.handle(wake())
        first.handle(CallEvent.Decline)
        val restarted = CallHarness(this, seen = first.seen)

        // When
        restarted.receive(offer(callId), ageMs = 5_000)
        restarted.advance(CallConstants.QUEUED_OFFER_HOLD_MS)

        // Then
        assertEquals(CallPhase.RINGING, restarted.state.phase)
    }

    // an offer over a live socket

    @Test
    fun `should keep ringing without a gap when the offer arrives over a live socket while the keyguard is locked`() = runTest {
        // Given
        val device = CallHarness(this)
        device.environment.keyguardLocked = true
        device.environment.inForeground = false
        device.handle(wake())
        device.advance(3_000)

        // When
        device.receive(offer(callId), ageMs = 5_000)

        // Then
        assertEquals(CallPhase.RINGING, device.state.phase)
        assertEquals(CallPresentation.GENERIC, device.state.call?.presentation)
        device.advance(44_999)
        assertEquals("the offer's deadline: receipt + 50 000 − age_ms", CallPhase.RINGING, device.state.phase)
        device.advance(1)
        assertEquals(CallPhase.ENDED, device.state.phase)
    }

    @Test
    fun `should hold an offer that arrives during the PIN and ring it named after the PIN`() = runTest {
        // Given
        val device = CallHarness(this)
        device.environment.keyguardLocked = true
        device.environment.inForeground = false
        device.handle(wake())
        device.handle(CallEvent.AnswerTapped)

        // When
        device.receive(offer(callId))
        val duringPin = device.state
        device.handle(CallEvent.PinVerified)

        // Then
        assertEquals(CallPhase.UNLOCKING, duringPin.phase)
        assertEquals(CallPresentation.GENERIC, duringPin.call?.presentation)
        assertEquals("Answer asked for the PIN, so the held offer is answered", CallPhase.ACCEPTING, device.state.phase)
        assertEquals(CallPresentation.NAMED, device.state.call?.presentation)
        assertTrue(device.effects.none { it == CallEffect.FetchCallLane })
    }

    @Test
    fun `an answered call is taken for as long as its caller rings, and one nobody answered only until 50 s`() = runTest {
        data class Case(val answered: Boolean, val pinAtAgeMs: Long, val readAtAgeMs: Long, val phase: CallPhase)
        val wakeTransitMs = 3_000L
        for (case in listOf(
            Case(answered = true, pinAtAgeMs = 49_000, readAtAgeMs = 50_000, phase = CallPhase.ACCEPTING),
            Case(answered = true, pinAtAgeMs = 55_000, readAtAgeMs = 55_000, phase = CallPhase.ACCEPTING),
            Case(answered = true, pinAtAgeMs = 59_999, readAtAgeMs = 59_999, phase = CallPhase.ACCEPTING),
            Case(answered = true, pinAtAgeMs = 59_000, readAtAgeMs = 60_000, phase = CallPhase.ENDED),
            Case(answered = true, pinAtAgeMs = 60_000, readAtAgeMs = 60_000, phase = CallPhase.ENDED),
            Case(answered = false, pinAtAgeMs = 49_000, readAtAgeMs = 49_999, phase = CallPhase.RINGING),
            Case(answered = false, pinAtAgeMs = 49_000, readAtAgeMs = 50_000, phase = CallPhase.ENDED),
            Case(answered = false, pinAtAgeMs = 50_000, readAtAgeMs = 50_000, phase = CallPhase.ENDED),
        )) {
            val device = CallHarness(this)
            lockedWithoutKeys(device)
            device.handle(wake(wakeTransitMs))
            if (case.answered) device.handle(CallEvent.AnswerTapped)

            device.advance(case.pinAtAgeMs - wakeTransitMs)
            device.handle(CallEvent.PinVerified)
            device.environment.openKeys()
            device.handle(CallEvent.SessionOpened)
            device.handle(CallEvent.Authenticated)
            device.advance(case.readAtAgeMs - case.pinAtAgeMs)
            device.receive(offer(callId), ageMs = case.readAtAgeMs)

            assertEquals("$case", case.phase, device.state.phase)
        }
    }

    // a wake after its offer

    private val wakeWithoutNetworkTime = CallEvent.RingWake(sentTimeMs = 1_700_000_000_000, networkNowMs = null, ringId = 1L)

    /** The keyguard is locked and the socket is live: an offer that rings over it at t = 0, queued 400 ms before. */
    private suspend fun ringOverLiveSocket(device: CallHarness) {
        device.environment.keyguardLocked = true
        device.environment.inForeground = false
        check(device.receive(offer(callId), ageMs = 400))
    }

    @Test
    fun `should ignore a ring wake that arrives after its call rang over the live socket and ended`() = runTest {
        for (declined in listOf(true, false)) {
            for (networkTime in listOf(true, false)) {
                // Given: the call rings, then the user declines or the caller cancels
                val device = CallHarness(this)
                ringOverLiveSocket(device)
                device.advance(1_000)
                if (declined) device.handle(CallEvent.Decline) else device.receive(CallSignal.End(callId, 2, CallEndReason.CANCELLED))
                val ended = device.state.ended
                device.take()

                // When: FCM delivers the offer's wake 2 s later
                device.advance(2_000)
                val taken = device.handle(if (networkTime) wake(transitMs = 2_500) else wakeWithoutNetworkTime)
                device.advance(CallConstants.RING_WAKE_MAX_MS)

                // Then: no second ring, no second missed call, and no outcome kept to file an offer
                // queued while that ring would have run
                val case = "declined: $declined, network time: $networkTime"
                assertFalse(case, taken)
                assertEquals(case, CallPhase.ENDED, device.state.phase)
                assertEquals(case, ended, device.state.ended)
                assertTrue(case, device.take().isEmpty())
                device.receive(offer(CallIds.OTHER_ID), from = CAROL, ageMs = 12_000)
                device.advance(CallConstants.QUEUED_OFFER_HOLD_MS)
                assertEquals(case, CallPhase.RINGING, device.state.phase)
            }
        }
    }

    @Test
    fun `should ring a wake that left after the last delivered offer's wake could have`() = runTest {
        for (networkTime in listOf(true, false)) {
            // Given: a call rang over the live socket and was declined
            val device = CallHarness(this)
            ringOverLiveSocket(device)
            device.handle(CallEvent.Decline)

            // When: a wake arrives 9 s on, 1 s after it left: past the 6 s presence check and the 2 s margin
            device.advance(9_000)
            val taken = device.handle(if (networkTime) wake(transitMs = 1_000) else wakeWithoutNetworkTime)

            // Then
            val case = "network time: $networkTime"
            assertTrue(case, taken)
            assertEquals(case, CallPhase.PENDING_UNLOCK, device.state.phase)
        }
    }

    @Test
    fun `should tell by the network time that a wake FCM held left with an ended call, and ring it without one`() = runTest {
        for (networkTime in listOf(true, false)) {
            // Given: a call rang over the live socket and was declined
            val device = CallHarness(this)
            ringOverLiveSocket(device)
            device.handle(CallEvent.Decline)

            // When: its wake, sent at once, arrives 20 s later
            device.advance(20_000)
            val taken = device.handle(if (networkTime) wake(transitMs = 19_600) else wakeWithoutNetworkTime)

            // Then: without a network time it may as well be another call's
            assertEquals("network time: $networkTime", !networkTime, taken)
        }
    }

    // the next call within seconds

    /** The wake of [ringId], sent now, with the network time or without one. */
    private fun wakeNow(ringId: Long, networkTime: Boolean) = if (networkTime) wake(transitMs = 0, ringId = ringId) else CallEvent.RingWake(sentTimeMs = 0, networkNowMs = null, ringId = ringId)

    private suspend fun CallHarness.shutSession() {
        lockedWithoutKeys(this)
        handle(CallEvent.AppLocked)
        handle(CallEvent.SessionClosed)
    }

    @Test
    fun `should ring for the next call seconds after one that was declined, missed, ended or taken back, with the session shut since`() = runTest {
        val firsts = mapOf<String, suspend CallHarness.(Boolean) -> Unit>(
            "woken, read at once" to { networkTime ->
                handle(wakeNow(1, networkTime))
                advance(400)
                receive(offer(callId), ageMs = 400)
            },
            "woken, read 4 s later" to { networkTime ->
                handle(wakeNow(1, networkTime))
                advance(4_000)
                receive(offer(callId), ageMs = 4_000)
            },
            "read 4 s later, woken while it rings" to { networkTime ->
                advance(4_000)
                receive(offer(callId), ageMs = 4_000)
                advance(CallConstants.QUEUED_OFFER_HOLD_MS)
                handle(wakeNow(1, networkTime))
            },
        )
        val endings = mapOf<String, suspend CallHarness.() -> Unit>(
            "declined" to { handle(CallEvent.Decline) },
            "missed" to { advance(CallConstants.ANSWERABLE_OFFER_AGE_MS) },
            "ended" to {
                handle(CallEvent.Accept(CallMedia.AUDIO, warned = false))
                receive(CallSignal.End(callId, 2, CallEndReason.HANGUP))
            },
            "taken back" to { receive(CallSignal.End(callId, 2, CallEndReason.CANCELLED)) },
        )
        for ((first, reads) in firsts) {
            for ((ending, end) in endings) {
                for (gap in listOf(3_000L, 10_000L, 30_000L)) {
                    for (caller in listOf(BOB, CAROL)) {
                        for (networkTime in listOf(true, false)) {
                            val case = "$first, $ending, ${caller.conversationId} $gap ms later, network time: $networkTime"
                            val device = CallHarness(this)
                            device.reads(networkTime)
                            check(device.state.call?.callId == callId) { case }
                            device.advance(250)
                            device.end()
                            check(device.state.phase == CallPhase.ENDED) { case + device.state.phase }
                            device.shutSession()
                            device.advance(gap)

                            // No push is delivered again after a minute, when its id is forgotten
                            if (gap == 3_000L) assertFalse("$case, the first wake again", device.handle(wakeNow(1, networkTime)))
                            assertTrue(case, device.handle(wakeNow(2, networkTime)))
                            device.environment.openKeys()
                            device.handle(CallEvent.SessionOpened)
                            device.advance(1_000)
                            device.receive(offer(CallIds.OTHER_ID), from = caller, ageMs = 1_000)

                            assertEquals(case, CallIds.OTHER_ID, device.state.call?.callId)
                            assertEquals(case, CallPhase.RINGING, device.state.phase)
                        }
                    }
                }
            }
        }
    }

    @Test
    fun `should drop one late wake for an offer the socket delivered, also when that is delivered again, and ring for the next`() = runTest {
        for (networkTime in listOf(true, false)) {
            val device = CallHarness(this)
            device.advance(4_000)
            repeat(2) { device.receive(offer(callId), ageMs = 4_000) }
            device.advance(CallConstants.QUEUED_OFFER_HOLD_MS)
            device.handle(CallEvent.Decline)
            device.shutSession()

            assertFalse("the late wake, network time: $networkTime", device.handle(wakeNow(1, networkTime)))
            assertTrue("the next, network time: $networkTime", device.handle(wakeNow(2, networkTime)))
        }
    }

    @Test
    fun `should ring for the next call 3 s after one that was read before the mediator would have woken for it`() = runTest {
        val device = CallHarness(this)
        device.receive(offer(callId), ageMs = 400)
        device.handle(CallEvent.Decline)
        device.shutSession()
        device.advance(3_000)

        assertTrue(device.handle(wakeNow(2, networkTime = true)))
    }

    @Test
    fun `should not ring for a declined call that the mediator wakes for after its check, and ring for the next`() = runTest {
        for (networkTime in listOf(true, false)) {
            val device = CallHarness(this)
            device.receive(offer(callId), ageMs = 400)
            device.handle(CallEvent.Decline)
            device.shutSession()
            device.advance(6_000)

            assertFalse("network time: $networkTime", device.handle(wakeNow(1, networkTime)))
            assertTrue("the next, network time: $networkTime", device.handle(wakeNow(2, networkTime)))
        }
    }

    @Test
    fun `should ring for the next call seconds after one that a locked phone rang for and never read, and answer it`() = runTest {
        val endings = mapOf<String, suspend CallHarness.() -> Unit>(
            "declined" to { handle(CallEvent.Decline) },
            "missed" to { advance(CallConstants.RING_WAKE_MAX_MS) },
            "taken back" to { handle(CallEvent.RingCancelled(1)) },
        )
        for ((ending, end) in endings) {
            for (gap in listOf(3_000L, 10_000L, 30_000L)) {
                for (caller in listOf(BOB, CAROL)) {
                    val case = "$ending, ${caller.conversationId} $gap ms later"
                    val device = CallHarness(this)
                    lockedWithoutKeys(device)
                    val began = device.now
                    device.handle(wakeNow(1, networkTime = true))
                    device.advance(1_000)
                    device.end()
                    device.advance(gap)

                    assertTrue(case, device.handle(wakeNow(2, networkTime = true)))
                    device.handle(CallEvent.AnswerTapped)
                    device.environment.openKeys()
                    device.handle(CallEvent.PinVerified)
                    device.advance(1_000)
                    device.receive(offer(callId), ageMs = device.now - began)
                    device.receive(offer(CallIds.OTHER_ID), from = caller, ageMs = 1_000)

                    assertEquals(case, CallIds.OTHER_ID, device.state.call?.callId)
                    assertEquals(case, CallPhase.ACCEPTING, device.state.phase)
                }
            }
        }
    }

    // the lock while ringing

    @Test
    fun `should drop a ringing call to the generic ring with its offer held when the session closes`() = runTest {
        // Given
        val device = CallHarness(this)
        device.receive(offer(callId, CallMedia.VIDEO), ageMs = 10_000)

        // When
        device.environment.closeKeys()
        device.handle(CallEvent.SessionClosed)
        val held = device.state
        device.handle(CallEvent.AnswerTapped)
        val unlocking = device.state.phase
        device.environment.openKeys()
        device.handle(CallEvent.PinVerified)
        device.handle(CallEvent.SessionOpened)

        // Then
        assertEquals(CallPhase.PENDING_UNLOCK, held.phase)
        assertEquals(CallPresentation.GENERIC, held.call?.presentation)
        assertEquals(CallPhase.UNLOCKING, unlocking)
        assertEquals(CallPhase.ACCEPTING, device.state.phase)
        assertEquals(CallPresentation.NAMED, device.state.call?.presentation)
        assertEquals(CallMedia.AUDIO, device.state.call?.localMedia)
    }

    @Test
    fun `should send nothing for a decline of a held offer and file it when the keys open`() = runTest {
        // Given
        val device = CallHarness(this)
        device.receive(offer(callId))
        device.environment.closeKeys()
        device.handle(CallEvent.SessionClosed)
        device.take()

        // When
        device.handle(CallEvent.Decline)
        val whileLocked = device.take()
        device.environment.openKeys()
        device.handle(CallEvent.SessionOpened)

        // Then
        assertTrue(whileLocked.isEmpty())
        assertEquals(CallSeenMark.ENDED, device.seen.marks[callId])
        assertEquals(
            listOf<CallEffect>(CallEffect.LogCall(CallLogEntry(callId, "conv-bob", CallDirection.INCOMING, CallMedia.AUDIO, CallOutcome.DECLINED, connected = false))),
            device.take(),
        )
        assertTrue(device.sent().isEmpty())
    }

    @Test
    fun `should ring a held offer again when the user unlocks the app itself`() = runTest {
        // Given
        val device = CallHarness(this)
        device.receive(offer(callId))
        device.environment.closeKeys()
        device.handle(CallEvent.SessionClosed)

        // When
        device.environment.openKeys()
        device.handle(CallEvent.SessionOpened)

        // Then
        assertEquals(CallPhase.RINGING, device.state.phase)
        assertEquals(CallPresentation.NAMED, device.state.call?.presentation)
    }

    @Test
    fun `should file the caller's end that drains after the PIN as missed`() = runTest {
        // Given
        val device = CallHarness(this)
        device.environment.inForeground = false
        device.handle(wake())
        device.handle(CallEvent.AnswerTapped)

        // When: the caller had cancelled; its offer and its end drain in order
        device.receive(offer(callId), ageMs = 20_000)
        device.receive(CallSignal.End(callId, 2, CallEndReason.CANCELLED), ageMs = 5_000)

        // Then
        assertEquals(CallEnded(CallOutcome.MISSED, CallEndReason.CANCELLED, null), device.state.ended)
        assertTrue(device.sent().isEmpty())
    }

    @Test
    fun `should keep the peer named on the ended screen when a push ring resolved its offer and the user ends the call`() = runTest {
        // Given - a push ring answered through the PIN until its offer drained and the call is named
        val device = CallHarness(this)
        lockedWithoutKeys(device)
        device.handle(wake())
        device.handle(CallEvent.AnswerTapped)
        device.handle(CallEvent.PinVerified)
        device.environment.openKeys()
        device.handle(CallEvent.SessionOpened)
        device.handle(CallEvent.Authenticated)
        device.receive(offer(callId), ageMs = 9_000)
        val named = requireNotNull(device.state.call)

        // When
        device.handle(CallEvent.HangUp)

        // Then
        assertEquals(CallPhase.ENDED, device.state.phase)
        assertNull(device.state.call)
        assertEquals(named.conversationId, device.state.shownCall?.conversationId)
        assertEquals(CallPresentation.NAMED, device.state.shownCall?.presentation)
    }

    @Test
    fun `should show no peer on the ended screen of a push ring that never had an offer`() = runTest {
        // Given
        val device = CallHarness(this)
        lockedWithoutKeys(device)
        device.handle(wake())

        // When
        device.handle(CallEvent.Decline)

        // Then
        assertEquals(CallPhase.ENDED, device.state.phase)
        assertNull(device.state.shownCall)
    }

    @Test
    fun `should drop the name of an ended call when the app locks`() = runTest {
        // Given - a call answered through the PIN, ended and still shown named
        val device = CallHarness(this)
        lockedWithoutKeys(device)
        device.handle(wake())
        device.handle(CallEvent.AnswerTapped)
        device.handle(CallEvent.PinVerified)
        device.environment.openKeys()
        device.handle(CallEvent.SessionOpened)
        device.handle(CallEvent.Authenticated)
        device.receive(offer(callId), ageMs = 9_000)
        device.handle(CallEvent.HangUp)
        assertEquals(CallPresentation.NAMED, device.state.shownCall?.presentation)

        // When
        device.environment.keyguardLocked = true
        device.handle(CallEvent.AppLocked)

        // Then
        assertEquals(CallPresentation.GENERIC, device.state.shownCall?.presentation)
        assertNull(device.state.shownCall?.conversationId)
    }

    // the IP warning of an answered push ring

    /** A closed app whose ring is answered with the PIN, up to the fetch. */
    private suspend fun answered(device: CallHarness) {
        lockedWithoutKeys(device)
        device.handle(wake())
        device.handle(CallEvent.AnswerTapped)
        device.environment.openKeys()
        device.handle(CallEvent.PinVerified)
    }

    @Test
    fun `should ask about the address right after the PIN and answer the call with that word, once`() = runTest {
        class Row(val case: String, val phase: CallPhase, val asks: Boolean = false, val tor: Boolean = true, val asksAtOnce: Boolean = tor, val steps: suspend CallHarness.() -> Unit)
        listOf(
            Row("confirmed before the offer", CallPhase.ACCEPTING) {
                assertTrue(handle(CallEvent.AddressConfirmed))
                assertEquals(CallPhase.FETCHING, state.phase)
                receive(offer(callId))
            },
            Row("confirmed after the offer", CallPhase.ACCEPTING) {
                receive(offer(callId))
                assertTrue(state.asksAddress)
                assertFalse("it was answered, so it sounds no more", state.ringsAloud)
                assertFalse("a headset does not answer for the person", handle(CallEvent.SystemAnswer))
                handle(CallEvent.AddressConfirmed)
            },
            Row("declined before the offer", CallPhase.ENDED) {
                handle(CallEvent.Decline)
                receive(offer(callId), ageMs = 1_000)
            },
            Row("the ring is over before the person says it", CallPhase.ENDED) {
                advance(CallConstants.FETCH_WAIT_TOR_MS)
                assertFalse(handle(CallEvent.AddressConfirmed))
            },
            Row("the caller hangs up while it is asked", CallPhase.ENDED) {
                receive(offer(callId))
                receive(CallSignal.End(callId, 2, CallEndReason.CANCELLED))
            },
            Row("confirmed, and the app locks before the offer", CallPhase.FETCHING, asks = true) {
                handle(CallEvent.AddressConfirmed)
                environment.closeKeys()
                handle(CallEvent.AppLocked)
                handle(CallEvent.SessionClosed)
                assertFalse(state.asksAddress)
                handle(CallEvent.AnswerTapped)
                environment.openKeys()
                handle(CallEvent.PinVerified)
            },
            Row("asked, and the phone locks: it rings again", CallPhase.RINGING) {
                environment.keyguardLocked = false
                receive(offer(callId))
                environment.keyguardLocked = true
                handle(CallEvent.LockStateChanged)
                assertTrue(state.ringsAloud)
            },
            Row("confirmed for a group call's ring that an offer takes", CallPhase.RINGING, asks = true) {
                claimed()
                handle(CallEvent.AddressConfirmed)
                receive(offer(callId))
            },
            Row("confirmed without the microphone: the named ring asks for that alone", CallPhase.RINGING) {
                environment.microphoneGranted = false
                handle(CallEvent.AddressConfirmed)
                receive(offer(callId))
                assertEquals(false, state.call?.warns)
            },
            Row("a level that needs no question", CallPhase.ACCEPTING, tor = false) { receive(offer(callId)) },
            Row("a mailbox chat on a lower level: the named ring asks", CallPhase.RINGING, tor = false) {
                receive(offer(callId), from = BOB.copy(mailbox = true))
                assertEquals(true, state.call?.warns)
            },
        ).forEach { row ->
            val device = CallHarness(this)
            device.environment.usesTor = row.tor
            answered(device)
            assertEquals(row.case, row.asksAtOnce, device.state.asksAddress)

            row.steps(device)

            assertEquals(row.case, row.phase, device.state.phase)
            assertEquals(row.case, row.asks, device.state.asksAddress)
            assertEquals("${row.case}: nothing goes out before the answer", row.phase == CallPhase.ACCEPTING, device.take().any { it is CallEffect.RequestIceServers })
        }
    }

    // a group call's ring wake

    /** The generic ring, claimed for a group call that reached the queue now. */
    private suspend fun CallHarness.claimed(): GenericRingPort.Ring = checkNotNull(manager.claim(now))

    @Test
    fun `should end a ring a group call claimed without a notice, and ring an offer that drains after it`() = runTest {
        for (answered in listOf(false, true)) {
            // Given
            val device = CallHarness(this)
            device.handle(wake(transitMs = 0))
            if (answered) device.handle(CallEvent.AnswerTapped)
            val ring = device.claimed()
            val seen = device.manager.look(ring, device.now)
            assertEquals(if (answered) GenericRing.ANSWERED else GenericRing.WAITING, seen)
            device.take()

            // When
            assertTrue(device.handle(CallEvent.GroupRingSettled(ring, seen, over = false)))

            // Then
            assertEquals(CallPhase.IDLE, device.state.phase)
            assertNull("nothing to say has ended", device.state.ended)
            assertTrue(device.take().isEmpty())
            device.receive(offer(callId), ageMs = 1_000)
            assertEquals("answered=$answered", CallPhase.RINGING, device.state.phase)
        }
    }

    @Test
    fun `should hand an answered ring over to the group call it joins, take a hang-up in between once, and forget it with the next ring`() = runTest {
        val device = CallHarness(this)
        device.handle(wake(transitMs = 0))
        device.handle(CallEvent.AnswerTapped)
        val ring = device.claimed()
        assertTrue(device.handle(CallEvent.GroupRingSettled(ring, GenericRing.ANSWERED, over = false, joins = "group call")))
        assertEquals(GroupHandOver("group call"), device.state.handOver)

        assertTrue(device.handle(CallEvent.HangUp))
        assertEquals(GroupHandOver("group call", hungUp = true), device.state.handOver)
        assertFalse(device.handle(CallEvent.HangUp))

        device.receive(offer(callId), ageMs = 1_000)
        assertEquals(CallPhase.RINGING, device.state.phase)
        assertNull(device.state.handOver)
    }

    @Test
    fun `should let an offer take a claimed ring, after which the group call settles nothing`() = runTest {
        for (answered in listOf(false, true)) {
            // Given
            val device = CallHarness(this)
            device.handle(wake(transitMs = 0))
            if (answered) device.handle(CallEvent.AnswerTapped)
            val ring = device.claimed()
            val seen = device.manager.look(ring, device.now)

            // When
            device.receive(offer(callId))
            val phase = device.state.phase
            device.take()

            // Then
            assertEquals(if (answered) CallPhase.ACCEPTING else CallPhase.RINGING, phase)
            assertEquals(GenericRing.TAKEN, device.manager.look(ring, device.now))
            assertFalse(device.handle(CallEvent.GroupRingSettled(ring, seen, over = false)))
            assertEquals(phase, device.state.phase)
            assertEquals(callId, device.state.call?.callId)
            assertTrue(device.take().isEmpty())
        }
    }

    @Test
    fun `should keep a claimed ring when a stale offer drains, and end it when no group call has it`() = runTest {
        for ((claimed, ageMs) in listOf(false to 60_000L, true to 51_000L)) {
            val device = CallHarness(this)
            device.handle(wake(transitMs = 0))
            if (claimed) device.claimed()
            device.advance(ageMs - 14_000)
            device.handle(CallEvent.AnswerTapped)
            device.advance(14_000)

            device.receive(offer(callId), ageMs = ageMs)

            assertEquals("claimed=$claimed", if (claimed) CallPhase.FETCHING else CallPhase.ENDED, device.state.phase)
        }
    }

    @Test
    fun `should keep an answered ring waiting for as long as a group call looks at it, and no longer`() = runTest {
        // Given
        val device = CallHarness(this)
        device.handle(wake(transitMs = 0))
        device.handle(CallEvent.AnswerTapped)
        val queuedAt = device.now
        val ring = device.claimed()

        // When
        repeat(40) {
            device.advance(500)
            assertEquals(GenericRing.ANSWERED, device.manager.look(ring, queuedAt))
        }

        // Then
        assertEquals(CallPhase.FETCHING, device.state.phase)
        device.advance(CallConstants.CLAIM_HOLD_MS)
        assertEquals(CallPhase.ENDED, device.state.phase)
    }

    @Test
    fun `should give a ring only to a group call whose wake can have started it`() = runTest {
        data class Case(val name: String, val transitMs: Long?, val callAfterMs: Long, val claims: Boolean)
        listOf(
            Case("sent at once", transitMs = 3_000, callAfterMs = -3_000, claims = true),
            Case("sent after the presence check", transitMs = 0, callAfterMs = -8_000, claims = true),
            Case("sent long after the call began", transitMs = 0, callAfterMs = -8_001, claims = false),
            Case("sent before the call began", transitMs = 0, callAfterMs = 5_001, claims = false),
            Case("no send time, 30 s late", transitMs = null, callAfterMs = -38_000, claims = true),
            Case("no send time, before the call began", transitMs = null, callAfterMs = 5_001, claims = false),
        ).forEach { case ->
            val device = CallHarness(this)
            device.advance(60_000)
            device.handle(case.transitMs?.let { wake(it) } ?: CallEvent.RingWake(0, null, 1))

            assertEquals(case.name, case.claims, device.manager.claim(device.now + case.callAfterMs) != null)
        }
    }

    @Test
    fun `should give one ring to one group call`() = runTest {
        val device = CallHarness(this)
        device.handle(wake(transitMs = 0))
        device.claimed()

        assertNull(device.manager.claim(device.now))
    }

    @Test
    fun `should tell a group call how a ring that ended before it was read came to its end`() = runTest {
        data class Case(val name: String, val seen: GenericRing, val lateMs: Long = 1_000, val end: suspend CallHarness.() -> Unit)
        listOf(
            Case("declined", GenericRing.OVER) { handle(CallEvent.Decline) },
            Case("ran out", GenericRing.MISSED) { advance(CallConstants.RING_WAKE_MAX_MS) },
            Case("cancelled", GenericRing.MISSED) { handle(CallEvent.RingCancelled(1)) },
            Case("answered, nothing found", GenericRing.CONSENTED) {
                handle(CallEvent.AnswerTapped)
                advance(CallConstants.FETCH_WAIT_MS)
            },
            Case("answered, nothing found, over a minute ago", GenericRing.MISSED, lateMs = 60_001) {
                handle(CallEvent.AnswerTapped)
                advance(CallConstants.FETCH_WAIT_MS)
            },
            Case("answered, nothing found, locked since", GenericRing.MISSED) {
                handle(CallEvent.AnswerTapped)
                advance(CallConstants.FETCH_WAIT_MS)
                handle(CallEvent.AppLocked)
            },
        ).forEach { case ->
            val device = CallHarness(this)
            val queuedAt = device.now
            device.handle(wake(transitMs = 0))
            case.end(device)
            device.advance(case.lateMs)

            val ring = checkNotNull(device.manager.claim(queuedAt)) { case.name }

            assertEquals(case.name, case.seen, device.manager.look(ring, queuedAt))
        }
    }

    @Test
    fun `should leave a ring that ended to the offer that explains it`() = runTest {
        val device = CallHarness(this)
        device.handle(wake(transitMs = 0))
        device.handle(CallEvent.Decline)
        assertTrue(device.manager.besideStart(device.now) != null)

        device.advance(1_000)
        device.receive(offer(callId), ageMs = 1_000)

        assertNull(device.manager.besideStart(device.now))
    }

    @Test
    fun `should take back the missed-call notice of a ring that was a group call's, once`() = runTest {
        val device = CallHarness(this)
        val queuedAt = device.now
        device.handle(wake(transitMs = 0))
        device.handle(CallEvent.RingCancelled(1))
        assertEquals(listOf<CallEffect>(CallEffect.NotifyMissedCall), device.take())
        val ring = checkNotNull(device.manager.claim(queuedAt))

        assertTrue(device.handle(CallEvent.GroupRingSettled(ring, GenericRing.MISSED, over = false)))
        assertFalse(device.handle(CallEvent.GroupRingSettled(ring, GenericRing.MISSED, over = false)))

        assertEquals(listOf<CallEffect>(CallEffect.ClearMissedCall), device.take())
    }

    @Test
    fun `should leave the notice of an ended ring to an offer that may have been its own, whichever was read first`() = runTest {
        for (settledFirst in listOf(false, true)) {
            // Given
            val device = CallHarness(this)
            device.advance(60_000)
            val queuedAt = device.now
            device.handle(wake(transitMs = 0))
            device.handle(CallEvent.RingCancelled(1))
            val ring = checkNotNull(device.manager.claim(queuedAt))

            // When
            if (settledFirst) device.handle(CallEvent.GroupRingSettled(ring, GenericRing.MISSED, over = false))
            device.advance(60_000)
            device.receive(offer(callId), ageMs = 60_000)
            val settledLast = device.handle(CallEvent.GroupRingSettled(ring, GenericRing.MISSED, over = false))

            // Then
            assertFalse(settledLast)
            val notices = device.take().filter { it == CallEffect.NotifyMissedCall || it == CallEffect.ClearMissedCall }
            val expected = if (settledFirst) listOf(CallEffect.NotifyMissedCall, CallEffect.ClearMissedCall, CallEffect.NotifyMissedCall) else listOf(CallEffect.NotifyMissedCall)
            assertEquals("settled first: $settledFirst", expected, notices)
        }
    }

    @Test
    fun `should ring for a wake after a group call's ring was read unless it can be that call's, and never while one holds the phone`() = runTest {
        data class Case(val name: String, val readMs: Long, val wakeMs: Long, val rings: Boolean, val engaged: Boolean = false)
        listOf(
            Case("read at once, the wake was sent at once", readMs = 0, wakeMs = 2_000, rings = false),
            Case("read at once, so none was sent later", readMs = 3_999, wakeMs = 4_000, rings = true),
            Case("read late, the wake was sent after the presence check", readMs = 4_000, wakeMs = 8_000, rings = false),
            Case("read late, and another caller's wake", readMs = 4_000, wakeMs = 8_001, rings = true),
            Case("another caller's while a group call is on", readMs = 0, wakeMs = 20_000, rings = false, engaged = true),
        ).forEach { case ->
            val device = CallHarness(this)
            val queuedAt = device.now
            device.advance(case.readMs)
            assertNull(device.manager.claim(queuedAt))
            device.advance(case.wakeMs - case.readMs)
            device.environment.otherCallEngaged = case.engaged

            assertEquals(case.name, case.rings, device.handle(wake(transitMs = 0)))
        }
    }

    @Test
    fun `should take one wake for the late one of a group call, and ring for the next`() = runTest {
        val device = CallHarness(this)
        val queuedAt = device.now
        device.advance(4_000)
        assertNull(device.manager.claim(queuedAt))

        val late = List(2) { device.handle(CallEvent.RingWake(0, null, ringId = 1)) }

        assertEquals("the late wake and its replay", listOf(false, false), late)
        assertTrue(device.handle(CallEvent.RingWake(0, null, ringId = 2)))
    }
}
