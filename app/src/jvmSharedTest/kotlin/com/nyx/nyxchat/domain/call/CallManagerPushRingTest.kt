package com.nyx.nyxchat.domain.call

import com.nyx.nyxchat.domain.call.model.CallDirection
import com.nyx.nyxchat.domain.call.model.CallEndReason
import com.nyx.nyxchat.domain.call.model.CallEnded
import com.nyx.nyxchat.domain.call.model.CallId
import com.nyx.nyxchat.domain.call.model.CallLogEntry
import com.nyx.nyxchat.domain.call.model.CallMedia
import com.nyx.nyxchat.domain.call.model.CallOutcome
import com.nyx.nyxchat.domain.call.model.CallPeer
import com.nyx.nyxchat.domain.call.model.CallPhase
import com.nyx.nyxchat.domain.call.model.CallPresentation
import com.nyx.nyxchat.domain.call.model.CallSignal
import com.nyx.nyxchat.domain.call.model.GroupHandOver
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The push-woken ring (`docs/protocols/calls.md`, "State machine"): a ring wake rings generically from
 * memory and dials nothing by itself; Answer leads through the PIN to `FETCHING`; the drained
 * offer is tied to the ring by its ring id, and an outcome given without keys files the offer that
 * drains after the next PIN. Pure JVM on virtual time.
 */
class CallManagerPushRingTest {

    private val callId = CallIds.MID_ID

    /** A ring wake whose transit the network clock measures as [transitMs]. */
    private fun wake(transitMs: Long = 2_000, ringId: Long = 1L, dismiss: DismissToken? = null): CallEvent.RingWake = CallEvent.RingWake(sentTimeMs = 1_700_000_000_000, networkNowMs = 1_700_000_000_000 + transitMs, ringId = ringId, dismiss = dismiss)

    private fun token(fill: Int) = DismissToken(ByteArray(16) { fill.toByte() })

    private val DismissToken.wiped: Boolean get() = bytes.all { it == 0.toByte() }

    private fun CallHarness.dismissed(): List<DismissToken> = effects.filterIsInstance<CallEffect.DismissRing>().map { it.token }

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
        device.receive(offer(callId, CallMedia.VIDEO), ageMs = 9_000, ringId = 1)

        // Then
        assertEquals(CallPhase.UNLOCKING, unlocking.phase)
        assertTrue(unlocking.pinRequested)
        assertEquals(CallPhase.FETCHING, fetching)
        assertEquals("no ring can sound before the keys open", listOf<CallEffect>(CallEffect.FetchCallLane), dial)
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
        device.receive(offer(callId, CallMedia.VIDEO), ageMs = 9_000, ringId = 1)

        // Then
        assertEquals(CallPhase.FETCHING, fetching.phase)
        assertFalse(fetching.pinRequested)
        assertEquals(listOf(CallEffect.MissGroupRings, CallEffect.FetchCallLane), dial)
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
        device.receive(offer(callId), ageMs = 30_000, ringId = 1)

        // Then
        assertEquals(CallPhase.FETCHING, stillFetching)
        assertEquals("the screen says Call ended, and a notice stays for who did not look", listOf<CallEffect>(CallEffect.NotifyMissedCall), endedEffects)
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
        device.receive(offer(callId), ageMs = 60_000, ringId = 1)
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
        device.receive(offer(callId), ageMs = 8_000, ringId = 1)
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
        device.receive(offer(callId), ageMs = 23_000, ringId = 5)
        device.advance(CallConstants.QUEUED_OFFER_HOLD_MS + 1)

        // Then
        assertTrue(taken)
        assertEquals(CallPhase.ENDED, device.state.phase)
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
        class Case(val name: String, val ringId: Long = 5, val second: Boolean = false, val cancelled: Long? = null, val ends: Boolean)
        val cases = listOf(
            Case("its own", ends = true),
            Case("its own, given up", cancelled = 5, ends = true),
            Case("one of another ring", ringId = 9, ends = false),
            Case("the first caller's, and a second calls", second = true, ends = false),
            Case("the first caller's who gave up, and a second calls", second = true, cancelled = 5, ends = false),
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
            device.receive(offer(callId), ageMs = 60_000, ringId = case.ringId)
            val phase = device.state.phase
            val notices = device.take().count { it is CallEffect.NotifyMissedCall }
            device.receive(
                offer(CallIds.OTHER_ID),
                from = CAROL,
                ageMs = 1_000,
                ringId = if (case.ends) {
                    null
                } else if (case.second) {
                    6
                } else {
                    5
                },
            )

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
        device.advance(CallConstants.OFFER_TTL_MS + 1)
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

    // a wake and its frame, tied by the ring id

    /** An offer read off the call lane, on the frame of the ring [ring]. */
    private suspend fun CallHarness.read(ring: Long?, ageMs: Long = 0, id: CallId = callId) = receive(offer(id), ageMs = ageMs, ringId = ring)

    @Test
    fun `should answer the other caller of a ring when the one who rang first had given up`() = runTest {
        // Given a ring for two callers, the first of whom gave up, answered without keys
        val device = CallHarness(this)
        lockedWithoutKeys(device)
        device.handle(wake(ringId = 5L))
        device.handle(wake(ringId = 6L))
        device.handle(CallEvent.RingCancelled(5L))
        device.handle(CallEvent.AnswerTapped)
        device.environment.openKeys()
        device.handle(CallEvent.PinVerified)

        // When the queue gives the first caller's offer and end, then the other's offer
        device.receive(offer(callId), ageMs = 3_000, ringId = 5)
        device.receive(CallSignal.End(callId, 2, CallEndReason.CANCELLED), ageMs = 2_000)
        val between = device.state.phase
        device.receive(offer(CallIds.OTHER_ID), from = CAROL, ageMs = 2_000, ringId = 6)

        // Then
        assertEquals(CallPhase.FETCHING, between)
        assertEquals(CallIds.OTHER_ID, device.state.call?.callId)
        assertEquals("the answer is for the one who still calls", CallPhase.ACCEPTING, device.state.phase)
    }

    @Test
    fun `should tie a wake to its frame by the ring id alone, in whichever order they come`() = runTest {
        class Row(val case: String, val phase: CallPhase, val filed: List<CallOutcome> = emptyList(), val notices: Int = 0, val steps: suspend CallHarness.() -> Unit)

        suspend fun CallHarness.wakes(ring: Long) = handle(wake(ringId = ring))

        /** A ring without keys that the person declines, with the keys open after it. */
        suspend fun CallHarness.declinedThenOpened() {
            lockedWithoutKeys(this)
            wakes(5)
            handle(CallEvent.Decline)
            environment.openKeys()
        }

        /** A generic ring without keys for the two callers of the rings 5 and 6, with the keys open after it. */
        suspend fun CallHarness.twoCallers() {
            lockedWithoutKeys(this)
            wakes(5)
            wakes(6)
            environment.openKeys()
        }
        listOf(
            Row("wake first: its offer takes the ring", CallPhase.RINGING) {
                wakes(5)
                read(5)
                assertFalse(wakes(5))
            },
            Row("frame first: its wake rings nothing, however late, and the next one rings", CallPhase.PENDING_UNLOCK, listOf(CallOutcome.DECLINED)) {
                read(5)
                handle(CallEvent.Decline)
                lockedWithoutKeys(this)
                advance(20_000)
                assertFalse(wakes(5))
                assertTrue(wakes(6))
            },
            Row("a frame read over a minute ago is forgotten", CallPhase.PENDING_UNLOCK, listOf(CallOutcome.DECLINED)) {
                read(5)
                handle(CallEvent.Decline)
                lockedWithoutKeys(this)
                advance(CallConstants.READ_RING_KEPT_MS + 1)
                assertTrue(wakes(5))
            },
            Row("a group frame first: its wake rings nothing", CallPhase.PENDING_UNLOCK) {
                assertNull(manager.claim(5))
                assertFalse(wakes(5))
                assertTrue(wakes(6))
            },
            Row("cancel first: the wake of that id rings nothing", CallPhase.PENDING_UNLOCK) {
                handle(CallEvent.RingCancelled(5))
                assertFalse(wakes(5))
                assertTrue(wakes(6))
            },
            Row("declined then read: filed as declined, with no notice", CallPhase.ENDED, listOf(CallOutcome.DECLINED)) {
                declinedThenOpened()
                read(5, ageMs = 1_000)
            },
            Row("declined, then its offer a day on: the outcome is forgotten with the offer's lifetime", CallPhase.ENDED, listOf(CallOutcome.MISSED), notices = 1) {
                declinedThenOpened()
                advance(CallConstants.OFFER_TTL_MS + 1)
                read(5, ageMs = CallConstants.OFFER_TTL_MS)
            },
            Row("a group frame of a ring declined before the last one: nothing more is said of its call", CallPhase.ENDED) {
                lockedWithoutKeys(this)
                wakes(5)
                handle(CallEvent.Decline)
                wakes(6)
                handle(CallEvent.Decline)
                assertEquals(GenericRing.OVER, manager.look(checkNotNull(manager.claim(5))))
            },
            Row("a group frame of a ring that ran out before the last one takes what is left of it", CallPhase.ENDED, notices = 1) {
                lockedWithoutKeys(this)
                wakes(5)
                advance(CallConstants.RING_WAKE_MAX_MS)
                wakes(6)
                handle(CallEvent.Decline)
                assertEquals(GenericRing.TAKEN, manager.look(checkNotNull(manager.claim(5))))
            },
            Row("cancelled, then read: the one notice stands", CallPhase.ENDED, listOf(CallOutcome.MISSED), notices = 1) {
                lockedWithoutKeys(this)
                wakes(5)
                handle(CallEvent.RingCancelled(5))
                environment.openKeys()
                read(5, ageMs = 3_000)
                advance(CallConstants.QUEUED_OFFER_HOLD_MS + 1)
            },
            Row("cancel first, then read: missed with its notice, and it never rings", CallPhase.IDLE, listOf(CallOutcome.MISSED), notices = 1) {
                handle(CallEvent.RingCancelled(5))
                read(5, ageMs = 3_000)
                advance(CallConstants.QUEUED_OFFER_HOLD_MS + 1)
            },
            Row("a caller who gave up before the other was declined still has a notice", CallPhase.ENDED, listOf(CallOutcome.MISSED, CallOutcome.DECLINED), notices = 1) {
                lockedWithoutKeys(this)
                wakes(5)
                wakes(6)
                handle(CallEvent.RingCancelled(5))
                handle(CallEvent.Decline)
                environment.openKeys()
                read(5, ageMs = 3_000)
                read(6, ageMs = 3_000, id = CallIds.OTHER_ID)
            },
            Row("a caller who gave up stays given up once the other's offer took the ring", CallPhase.RINGING, listOf(CallOutcome.MISSED), notices = 1) {
                twoCallers()
                handle(CallEvent.RingCancelled(5))
                read(6, id = CallIds.OTHER_ID)
                read(5)
                assertNull(state.waiting)
            },
            Row("and once a group call has settled the ring", CallPhase.IDLE, listOf(CallOutcome.MISSED), notices = 1) {
                twoCallers()
                handle(CallEvent.RingCancelled(5))
                val ring = checkNotNull(manager.claim(6))
                assertTrue(handle(CallEvent.GroupRingSettled(ring, GenericRing.WAITING, over = false)))
                read(5, ageMs = 3_000)
                advance(CallConstants.QUEUED_OFFER_HOLD_MS + 1)
            },
            Row("a group frame of a caller who gave up does not claim the other's ring", CallPhase.PENDING_UNLOCK) {
                lockedWithoutKeys(this)
                wakes(5)
                wakes(6)
                handle(CallEvent.RingCancelled(5))
                assertNull(manager.claim(5))
                assertNotNull(manager.claim(6))
            },
            Row("but a ring that fetches for that caller alone is still its own", CallPhase.FETCHING) {
                lockedWithoutKeys(this)
                wakes(5)
                handle(CallEvent.AnswerTapped)
                environment.openKeys()
                handle(CallEvent.PinVerified)
                handle(CallEvent.RingCancelled(5))
                assertNotNull(manager.claim(5))
            },
            Row("run out then read: the one notice stands", CallPhase.ENDED, listOf(CallOutcome.MISSED), notices = 1) {
                lockedWithoutKeys(this)
                wakes(5)
                advance(CallConstants.RING_WAKE_MAX_MS)
                environment.openKeys()
                read(5, ageMs = CallConstants.RING_WAKE_MAX_MS)
            },
            Row("a stale offer closes only its own id", CallPhase.PENDING_UNLOCK, listOf(CallOutcome.MISSED), notices = 1) {
                twoCallers()
                read(5, ageMs = 60_000)
            },
            Row("and the ring ends with its last open id", CallPhase.ENDED, listOf(CallOutcome.MISSED, CallOutcome.MISSED), notices = 2) {
                twoCallers()
                read(5, ageMs = 60_000)
                read(6, ageMs = 60_000, id = CallIds.OTHER_ID)
            },
            Row("a stale offer of another ring leaves it", CallPhase.PENDING_UNLOCK, listOf(CallOutcome.MISSED), notices = 1) {
                twoCallers()
                read(9, ageMs = 60_000)
            },
            Row("a stale offer of an answered ring explains it, so no start waits beside it", CallPhase.ENDED, listOf(CallOutcome.MISSED)) {
                environment.inForeground = false
                wakes(5)
                handle(CallEvent.AnswerTapped)
                read(5, ageMs = CallConstants.CALLER_RING_TIMEOUT_MS)
                assertNull(manager.besideStart())
            },
            Row("a second entry of one call: its wake rings nothing", CallPhase.ENDED, listOf(CallOutcome.DECLINED)) {
                read(5)
                handle(CallEvent.Decline)
                read(6)
                assertFalse(wakes(6))
            },
            Row("a second entry whose wake came first ends the ring it started, with no notice", CallPhase.ENDED, listOf(CallOutcome.DECLINED)) {
                read(5)
                handle(CallEvent.Decline)
                assertTrue(wakes(6))
                read(6)
            },
            Row("a group frame that rings nothing closes its own id", CallPhase.ENDED) {
                wakes(5)
                handle(CallEvent.RingRead(5))
            },
            Row("but not one of a ring a group call claimed", CallPhase.PENDING_UNLOCK) {
                wakes(5)
                checkNotNull(manager.claim(5))
                handle(CallEvent.RingRead(5))
            },
            Row("no id: a declined ring files nothing, so the offer rings by its freshness", CallPhase.RINGING) {
                declinedThenOpened()
                read(null)
            },
            Row("no id: the wake after it rings as an unknown call", CallPhase.PENDING_UNLOCK, listOf(CallOutcome.DECLINED)) {
                read(null)
                handle(CallEvent.Decline)
                lockedWithoutKeys(this)
                assertTrue(wakes(5))
            },
        ).forEach { row ->
            val device = CallHarness(this)

            row.steps(device)

            assertEquals(row.case, row.phase, device.state.phase)
            assertEquals(row.case, row.filed, device.effects.filterIsInstance<CallEffect.LogCall>().map { it.entry.outcome }.filter { it != CallOutcome.IN_PROGRESS })
            assertEquals(row.case, row.notices, device.effects.count { it == CallEffect.NotifyMissedCall })
        }
    }

    @Test
    fun `calling back the caller whose ring was declined still settles the two offers by call id`() = runTest {
        // Given a ring declined with the phone locked, then our call to that caller before the queued offer is read
        for ((theirs, cancelled) in listOf(CallIds.LOW_ID to false, CallIds.HIGH_ID to false, CallIds.LOW_ID to true)) {
            val device = CallHarness(this)
            declinedLocked(device)
            if (cancelled) device.handle(CallEvent.RingCancelled(1))
            device.callUntilOffered()

            // When
            device.receive(offer(theirs), ageMs = 20_000, ringId = 1)

            // Then the lower id wins on both devices: we answer theirs, or drop it and wait for their answer. A cancelled ring stays over
            val case = "$theirs, cancelled=$cancelled"
            val theyWin = theirs == CallIds.LOW_ID && !cancelled
            assertEquals(case, if (theyWin) CallPhase.ACCEPTING else CallPhase.OFFERED, device.state.phase)
            assertEquals(case, if (theyWin) theirs else CallIds.MID_ID, device.state.call?.callId)
        }
    }

    /** A push ring declined on the locked phone, which is then unlocked and Nyx opened. */
    private suspend fun declinedLocked(device: CallHarness) {
        lockedWithoutKeys(device)
        device.handle(wake())
        device.handle(CallEvent.Decline)
        device.environment.openKeys()
        device.environment.keyguardLocked = false
    }

    @Test
    fun `an Answer that a locking phone took back answers nothing once the phone is unlocked again`() = runTest {
        // Given an Answer with the session usable, so the call is being fetched
        val device = CallHarness(this)
        device.handle(wake())
        device.handle(CallEvent.AnswerTapped)

        // When the phone locks and is unlocked before the offer lands
        device.environment.keyguardLocked = true
        device.handle(CallEvent.LockStateChanged)
        device.environment.keyguardLocked = false
        device.handle(CallEvent.LockStateChanged)
        device.receive(offer(callId), ringId = 1)

        // Then
        assertEquals(CallPhase.RINGING, device.state.phase)
        assertTrue(device.state.ringsAloud)
    }

    @Test
    fun `a ring the system ends is missed with nothing sent, and a call that is on hangs up`() = runTest {
        class Row(val case: String, val outcome: CallOutcome = CallOutcome.MISSED, val sent: List<CallSignal> = emptyList(), val steps: suspend CallHarness.() -> Unit)
        listOf(
            Row("a push ring") { handle(wake()) },
            Row("an answered one that still fetches") {
                handle(wake())
                handle(CallEvent.AnswerTapped)
            },
            Row("a ringing offer") { receive(offer(callId)) },
            Row("an accepted call", CallOutcome.DECLINED, listOf(CallSignal.End(callId, 1, CallEndReason.DECLINED))) {
                receive(offer(callId))
                handle(CallEvent.Accept(CallMedia.AUDIO))
            },
        ).forEach { row ->
            val device = CallHarness(this)
            row.steps(device)

            assertTrue(row.case, device.handle(CallEvent.SystemEnded))

            assertEquals(row.case, row.outcome, device.state.ended?.outcome)
            assertEquals(row.case, row.sent, device.sent())
        }
    }

    @Test
    fun `a ring the system ended while it was being answered joins no group call`() = runTest {
        for (pinEntered in listOf(false, true)) {
            // Given a ring a group call claimed and the person answered: the PIN pad is up, or the call is being fetched
            val device = CallHarness(this)
            lockedWithoutKeys(device)
            device.handle(wake())
            val ring = device.claimed()
            device.handle(CallEvent.AnswerTapped)
            if (pinEntered) {
                device.environment.openKeys()
                device.handle(CallEvent.PinVerified)
            }

            // When
            device.handle(CallEvent.SystemEnded)

            // Then
            assertEquals("PIN entered: $pinEntered", GenericRing.MISSED, device.manager.look(ring))
        }
    }

    @Test
    fun `a real caller's dropped frame ends the ring with its notice, and leaves a wake that is still to come to ring`() = runTest {
        // Given a ring that is up
        val device = CallHarness(this)
        lockedWithoutKeys(device)
        device.handle(wake())
        device.take()

        // When
        device.handle(CallEvent.RingRead(1, missed = true))

        // Then
        assertEquals(CallPhase.ENDED, device.state.phase)
        assertTrue(CallEffect.NotifyMissedCall in device.take())

        // A frame read before its wake
        val early = CallHarness(this)
        early.handle(CallEvent.RingRead(2, missed = true))
        early.handle(wake(ringId = 2))
        assertEquals(CallPhase.PENDING_UNLOCK, early.state.phase)
    }

    @Test
    fun `a call back after the declined offer was read still settles the two offers by call id`() = runTest {
        class Row(
            val case: String,
            val answers: Boolean,
            val theirs: CallId = CallIds.LOW_ID,
            val ageMs: Long = 20_000,
            val callAfterMs: Long = 0,
            val from: CallPeer = BOB,
            val meanwhile: suspend CallHarness.() -> Unit = {},
        )
        val rows = listOf(
            Row("their id wins", answers = true),
            Row("ours wins", answers = false, theirs = CallIds.HIGH_ID),
            Row("their chat is muted", answers = true, from = BOB.copy(muted = true)),
            Row("still answerable", answers = true, callAfterMs = 29_999),
            Row("past the answerable window", answers = false, callAfterMs = 30_000),
            Row("read too late", answers = false, ageMs = 50_000),
            Row("they gave up", answers = false) { receive(CallSignal.End(CallIds.LOW_ID, 2, CallEndReason.CANCELLED)) },
            Row("another device took it", answers = false) { receive(CallSignal.End(CallIds.LOW_ID, 2, CallEndReason.ELSEWHERE)) },
            Row("the session closed", answers = false) { handle(CallEvent.SessionClosed) },
        )
        for (row in rows) {
            // Given their offer, filed as declined, and a candidate that followed it
            val device = CallHarness(this)
            declinedLocked(device)
            device.receive(offer(row.theirs), from = row.from, ageMs = row.ageMs, ringId = 1)
            device.receive(CallSignal.Ice(row.theirs, 3, "peer", listOf(candidate(1)), complete = false), from = row.from)
            row.meanwhile(device)
            device.advance(row.callAfterMs)
            device.take()

            // When
            device.handle(CallEvent.StartCall(BOB, CallMedia.AUDIO))

            // Then
            assertEquals(row.case, if (row.answers) CallPhase.ACCEPTING else CallPhase.PREPARING, device.state.phase)
            assertEquals(row.case, if (row.answers) row.theirs else CallIds.MID_ID, device.state.call?.callId)
            if (!row.answers) continue
            device.handle(CallEvent.IceServersGranted(device.lastGrantToken(), grant()))
            device.handle(CallEvent.LocalDescriptionReady(row.theirs, device.lastOp(), sdp("ours")))
            assertEquals("${row.case}: only the answer goes out", listOf(row.theirs), device.sent().filterIsInstance<CallSignal.Answer>().map { it.callId })
            assertEquals(row.case, 1, device.sent().size)
            assertTrue("${row.case}: the candidate is kept", device.effects.any { it is CallEffect.AddRemoteCandidates })
            assertEquals("${row.case}: one row", setOf(row.theirs), device.effects.filterIsInstance<CallEffect.LogCall>().map { it.entry.callId }.toSet())
        }
    }

    @Test
    fun `a call back on a mailbox chat answers nothing before the IP warning`() = runTest {
        // Given their declined offer on a mailbox chat
        val mailbox = BOB.copy(mailbox = true)
        val device = CallHarness(this)
        declinedLocked(device)
        device.receive(offer(CallIds.LOW_ID), from = mailbox, ringId = 1)
        device.take()

        // Then
        assertFalse(device.handle(CallEvent.StartCall(mailbox, CallMedia.AUDIO)))
        assertEquals(emptyList<CallEffect>(), device.take())
        assertTrue(device.handle(CallEvent.StartCall(mailbox, CallMedia.AUDIO, warned = true)))
        assertEquals(CallPhase.ACCEPTING, device.state.phase)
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
        device.receive(offer(callId), ringId = 1)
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
            device.receive(offer(callId), ageMs = case.readAtAgeMs, ringId = 1)

            assertEquals("$case", case.phase, device.state.phase)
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
                receive(offer(callId), ringId = 1)
            },
            Row("confirmed after the offer", CallPhase.ACCEPTING) {
                receive(offer(callId), ringId = 1)
                assertTrue(state.asksAddress)
                assertFalse("it was answered, so it sounds no more", state.ringsAloud)
                assertFalse("a headset does not answer for the person", handle(CallEvent.SystemAnswer))
                handle(CallEvent.AddressConfirmed)
            },
            Row("declined before the offer", CallPhase.ENDED) {
                handle(CallEvent.Decline)
                receive(offer(callId), ageMs = 1_000, ringId = 1)
            },
            Row("the ring is over before the person says it", CallPhase.ENDED) {
                advance(CallConstants.FETCH_WAIT_TOR_MS)
                assertFalse(handle(CallEvent.AddressConfirmed))
            },
            Row("the caller hangs up while it is asked", CallPhase.ENDED) {
                receive(offer(callId), ringId = 1)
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
                receive(offer(callId), ringId = 1)
                environment.keyguardLocked = true
                handle(CallEvent.LockStateChanged)
                assertTrue(state.ringsAloud)
            },
            Row("confirmed for a group call's ring that an offer takes", CallPhase.RINGING, asks = true) {
                claimed()
                handle(CallEvent.AddressConfirmed)
                receive(offer(callId), ringId = 1)
            },
            Row("confirmed without the microphone: the named ring asks for that alone", CallPhase.RINGING) {
                environment.microphoneGranted = false
                handle(CallEvent.AddressConfirmed)
                receive(offer(callId), ringId = 1)
                assertEquals(false, state.call?.warns)
            },
            Row("a level that needs no question", CallPhase.ACCEPTING, tor = false) { receive(offer(callId), ringId = 1) },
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

    // whose answer it is

    @Test
    fun `should give an answer to no caller but those who rang as it was given`() = runTest {
        class Row(val case: String, val phase: CallPhase, val after: suspend CallHarness.() -> Unit)

        suspend fun CallHarness.opened() {
            environment.openKeys()
            handle(CallEvent.PinVerified)
        }

        suspend fun CallHarness.offered(ring: Long?) = receive(offer(CallIds.OTHER_ID), from = CAROL, ageMs = 2_000, ringId = ring)
        val rows = listOf(
            Row("the answered ring's own offer", CallPhase.ACCEPTING) {
                opened()
                offered(5)
            },
            Row("a caller who rang after the answer", CallPhase.RINGING) {
                handle(wake(ringId = 6L))
                opened()
                offered(6)
            },
            Row("a ring id no wake named", CallPhase.RINGING) {
                opened()
                offered(7)
            },
            Row("an offer with no ring id", CallPhase.RINGING) {
                opened()
                offered(null)
            },
            Row("the answered caller gave up, and another rings on", CallPhase.PENDING_UNLOCK) {
                handle(wake(ringId = 6L))
                handle(CallEvent.RingCancelled(5L))
            },
            Row("its offer then asks for its own answer", CallPhase.RINGING) {
                handle(wake(ringId = 6L))
                handle(CallEvent.RingCancelled(5L))
                opened()
                offered(6)
            },
            Row("the answered caller's frame rang nothing", CallPhase.PENDING_UNLOCK) {
                handle(wake(ringId = 6L))
                handle(CallEvent.RingRead(5L))
            },
            Row("given up while the offer was fetched", CallPhase.RINGING) {
                opened()
                handle(CallEvent.RingCancelled(5L))
                handle(wake(ringId = 6L))
                offered(6)
            },
        )
        for (row in rows) {
            // Given a ring without keys that was answered
            val device = CallHarness(this)
            lockedWithoutKeys(device)
            device.handle(wake(ringId = 5L))
            device.handle(CallEvent.AnswerTapped)

            // When
            row.after(device)

            // Then
            assertEquals(row.case, row.phase, device.state.phase)
            assertFalse("${row.case}: no PIN pad is left up", device.state.pinRequested)
        }
    }

    @Test
    fun `should give a group call no answer that was given to another ring`() = runTest {
        // Given an answered ring that a second wake joined
        val device = CallHarness(this)
        device.handle(wake(transitMs = 0))
        device.handle(CallEvent.AnswerTapped)
        device.handle(wake(ringId = 2L))

        // Then the second caller's group call takes nothing, and the answer stays where it was given
        assertNull(device.manager.claim(2))
        assertEquals(GenericRing.ANSWERED, device.manager.look(device.claimed()))

        // Given the answered caller giving up before anything was read
        val other = CallHarness(this)
        other.handle(wake(transitMs = 0))
        other.handle(CallEvent.AnswerTapped)
        other.handle(wake(ringId = 2L))
        other.handle(CallEvent.RingCancelled(1L))

        // Then the other caller's group call finds a ring that nobody answered
        assertEquals(GenericRing.WAITING, other.manager.look(checkNotNull(other.manager.claim(2))))

        // Given a group call that claimed the answered ring
        val claimed = CallHarness(this)
        claimed.handle(wake(transitMs = 0))
        claimed.handle(CallEvent.AnswerTapped)
        claimed.claimed()

        // When a 1:1 offer of another ring comes
        claimed.receive(offer(callId), ageMs = 1_000, ringId = 9)

        // Then
        assertEquals(CallPhase.RINGING, claimed.state.phase)
    }

    @Test
    fun `should ring again, and say so at its deadline, when the answered caller calls anew while the offer is fetched`() = runTest {
        for (cancelFirst in listOf(true, false)) {
            // Given an answered ring whose offer is slow to come
            val device = CallHarness(this)
            lockedWithoutKeys(device)
            device.handle(wake(transitMs = 0, ringId = 5L))
            device.handle(CallEvent.AnswerTapped)
            device.handle(CallEvent.PinVerified)
            device.advance(5_000)

            // When the caller gives up and calls again
            if (cancelFirst) device.handle(CallEvent.RingCancelled(5L))
            device.handle(wake(transitMs = 0, ringId = 6L))
            if (!cancelFirst) device.handle(CallEvent.RingCancelled(5L))

            // Then it sounds again, until the new wake's deadline
            val case = "cancel first: $cancelFirst"
            assertEquals(case, CallPhase.PENDING_UNLOCK, device.state.phase)
            assertTrue(case, device.state.ringsAloud)
            device.take()
            device.advance(CallConstants.RING_WAKE_MAX_MS - 1)
            assertEquals(case, CallPhase.PENDING_UNLOCK, device.state.phase)
            device.advance(1)
            assertEquals(case, CallPhase.ENDED, device.state.phase)
            assertEquals(case, 1, device.take().count { it == CallEffect.NotifyMissedCall })
        }
    }

    @Test
    fun `should miss the group rings as the Answer is taken, over the PIN pad too, and once`() = runTest {
        for (offerFirst in listOf(false, true)) {
            // Given a ring on a phone behind its keyguard
            val device = CallHarness(this)
            device.environment.keyguardLocked = true
            device.environment.inForeground = false
            device.handle(wake())
            if (offerFirst) device.receive(offer(callId), ringId = 1)
            device.take()

            // When
            device.handle(CallEvent.AnswerTapped)
            val atTap = device.take().count { it == CallEffect.MissGroupRings }
            if (!offerFirst) device.receive(offer(callId), ringId = 1)
            device.handle(CallEvent.PinVerified)

            // Then
            val case = "offer before the tap: $offerFirst"
            assertEquals(case, 1, atTap)
            assertEquals(case, 0, device.take().count { it == CallEffect.MissGroupRings })
            assertEquals(case, CallPhase.ACCEPTING, device.state.phase)
        }
    }

    @Test
    fun `should give up only the answered caller when the fetch runs out, and ring on for who rang since`() = runTest {
        // Given an answered ring that is fetching with no socket, and a second caller's wake
        val device = CallHarness(this)
        lockedWithoutKeys(device)
        device.handle(wake(transitMs = 0, ringId = 5L))
        device.handle(CallEvent.AnswerTapped)
        device.handle(CallEvent.PinVerified)
        device.advance(5_000)
        device.handle(wake(transitMs = 0, ringId = 6L))
        device.take()

        // When
        device.advance(CallConstants.FETCH_WAIT_MS - 5_000)

        // Then the person who answered is told, and the other caller rings, unanswered, until their own deadline
        assertEquals(CallPhase.PENDING_UNLOCK, device.state.phase)
        assertTrue(device.state.ringsAloud)
        assertEquals(1, device.take().count { it == CallEffect.NotifyMissedCall })
        assertEquals("a late group call of the caller given up takes nothing of it", GenericRing.TAKEN, device.manager.look(checkNotNull(device.manager.claim(5))))
        assertEquals(GenericRing.WAITING, device.manager.look(checkNotNull(device.manager.claim(6))))
        device.advance(CallConstants.RING_WAKE_MAX_MS - (CallConstants.FETCH_WAIT_MS - 5_000) - 1)
        assertEquals(CallPhase.PENDING_UNLOCK, device.state.phase)
        device.advance(1)
        assertEquals(CallPhase.ENDED, device.state.phase)
    }

    @Test
    fun `should leave a missed call when a fetch runs out, unless a group call has the ring`() = runTest {
        class Row(val case: String, val notices: Int, val answer: Boolean = true, val claim: Boolean = false, val spentSecond: Boolean = false)
        for (row in listOf(Row("answered", 1), Row("only the app was unlocked", 1, answer = false), Row("a group call's", 0, claim = true), Row("a second caller whose time is up by then", 1, spentSecond = true))) {
            // Given
            val device = CallHarness(this)
            lockedWithoutKeys(device)
            device.handle(wake())
            if (row.answer) device.handle(CallEvent.AnswerTapped)
            if (row.claim) device.claimed()
            device.handle(CallEvent.PinVerified)
            if (row.spentSecond) device.handle(wake(transitMs = 45_000, ringId = 2L))
            device.take()

            // When
            device.advance(CallConstants.FETCH_WAIT_MS)

            // Then
            assertEquals(row.case, CallPhase.ENDED, device.state.phase)
            assertEquals(row.case, row.notices, device.take().count { it == CallEffect.NotifyMissedCall })
        }
    }

    @Test
    fun `should decline only the answered callers on a hang-up, and ring on for who rang since`() = runTest {
        for (fetching in listOf(true, false)) {
            // Given an answered ring, connecting or at its PIN pad, and a second caller's wake
            val device = CallHarness(this)
            lockedWithoutKeys(device)
            device.handle(wake(transitMs = 0, ringId = 5L))
            device.handle(CallEvent.AnswerTapped)
            if (fetching) device.handle(CallEvent.PinVerified)
            device.advance(5_000)
            device.handle(wake(transitMs = 0, ringId = 6L))
            device.take()

            // When
            device.handle(CallEvent.HangUp)

            // Then the other caller rings, unanswered
            val case = "fetching: $fetching"
            assertEquals(case, CallPhase.PENDING_UNLOCK, device.state.phase)
            assertTrue(case, device.state.ringsAloud)
            assertEquals(case, 0, device.take().count { it == CallEffect.NotifyMissedCall })
            assertEquals(case, GenericRing.OVER, device.manager.look(checkNotNull(device.manager.claim(5))))

            // And the declined call stays declined after the other ran out
            device.advance(CallConstants.RING_WAKE_MAX_MS)
            device.environment.openKeys()
            device.take()
            device.receive(offer(callId), ageMs = 40_000, ringId = 5)
            assertEquals(case, listOf(CallOutcome.DECLINED), device.take().filterIsInstance<CallEffect.LogCall>().map { it.entry.outcome })
        }
    }

    @Test
    fun `should decline all of a ring that nobody answered`() = runTest {
        // Given
        val device = CallHarness(this)
        lockedWithoutKeys(device)
        device.handle(wake(transitMs = 0, ringId = 5L))
        device.handle(wake(transitMs = 0, ringId = 6L))

        // When
        device.handle(CallEvent.Decline)

        // Then
        assertEquals(CallPhase.ENDED, device.state.phase)
    }

    @Test
    fun `should keep the outcome of a caller given up on once a group call takes the ring`() = runTest {
        // Given an answered caller given up on, while another rings on
        val device = CallHarness(this)
        lockedWithoutKeys(device)
        device.handle(wake(transitMs = 0, ringId = 5L))
        device.handle(CallEvent.AnswerTapped)
        device.handle(CallEvent.PinVerified)
        device.handle(wake(transitMs = 0, ringId = 6L))
        device.advance(CallConstants.FETCH_WAIT_MS)
        val ring = checkNotNull(device.manager.claim(6))

        // When
        assertTrue(device.handle(CallEvent.GroupRingSettled(ring, device.manager.look(ring), over = false)))
        device.environment.openKeys()
        device.take()
        device.receive(offer(callId), ageMs = 20_000, ringId = 5)
        device.advance(2_000)

        // Then the late offer is filed with it, rings nothing and tells the person nothing twice
        assertFalse(device.state.phase == CallPhase.RINGING)
        val effects = device.take()
        assertEquals(listOf(CallOutcome.MISSED), effects.filterIsInstance<CallEffect.LogCall>().map { it.entry.outcome })
        assertEquals(0, effects.count { it == CallEffect.NotifyMissedCall })
    }

    // a group call's ring wake

    /** The generic ring of the ring 1, claimed for a group call. */
    private suspend fun CallHarness.claimed(): GenericRingPort.Ring = checkNotNull(manager.claim(1))

    @Test
    fun `should end a ring a group call claimed without a notice, and ring an offer that drains after it`() = runTest {
        for (answered in listOf(false, true)) {
            // Given
            val device = CallHarness(this)
            device.handle(wake(transitMs = 0))
            if (answered) device.handle(CallEvent.AnswerTapped)
            val ring = device.claimed()
            val seen = device.manager.look(ring)
            assertEquals(if (answered) GenericRing.ANSWERED else GenericRing.WAITING, seen)
            device.take()

            // When
            assertTrue(device.handle(CallEvent.GroupRingSettled(ring, seen, over = false)))

            // Then
            assertEquals(CallPhase.IDLE, device.state.phase)
            assertNull("nothing to say has ended", device.state.ended)
            assertTrue(device.take().isEmpty())
            device.receive(offer(callId), ageMs = 1_000, ringId = 1)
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
            val seen = device.manager.look(ring)

            // When
            device.receive(offer(callId), ringId = 1)
            val phase = device.state.phase
            device.take()

            // Then
            assertEquals(if (answered) CallPhase.ACCEPTING else CallPhase.RINGING, phase)
            assertEquals(GenericRing.TAKEN, device.manager.look(ring))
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

            device.receive(offer(callId), ageMs = ageMs, ringId = 1)

            assertEquals("claimed=$claimed", if (claimed) CallPhase.FETCHING else CallPhase.ENDED, device.state.phase)
        }
    }

    @Test
    fun `should keep an answered ring waiting for as long as a group call looks at it, and no longer`() = runTest {
        // Given
        val device = CallHarness(this)
        device.handle(wake(transitMs = 0))
        device.handle(CallEvent.AnswerTapped)
        val ring = device.claimed()

        // When
        repeat(40) {
            device.advance(500)
            assertEquals(GenericRing.ANSWERED, device.manager.look(ring))
        }

        // Then
        assertEquals(CallPhase.FETCHING, device.state.phase)
        device.advance(CallConstants.CLAIM_HOLD_MS)
        assertEquals(CallPhase.ENDED, device.state.phase)
    }

    @Test
    fun `should give one ring to one group call`() = runTest {
        val device = CallHarness(this)
        device.handle(wake(transitMs = 0))
        assertNull("another ring's id", device.manager.claim(9))
        device.claimed()

        assertNull(device.manager.claim(1))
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
            device.handle(wake(transitMs = 0))
            case.end(device)
            device.advance(case.lateMs)

            val ring = checkNotNull(device.manager.claim(1)) { case.name }

            assertEquals(case.name, case.seen, device.manager.look(ring))
        }
    }

    @Test
    fun `should leave a ring that ended to the offer that explains it`() = runTest {
        val device = CallHarness(this)
        device.handle(wake(transitMs = 0))
        device.handle(CallEvent.Decline)
        assertTrue(device.manager.besideStart() != null)

        device.advance(1_000)
        device.receive(offer(callId), ageMs = 1_000, ringId = 1)

        assertNull(device.manager.besideStart())
    }

    @Test
    fun `should take back the missed-call notice of a ring that was a group call's, once`() = runTest {
        val device = CallHarness(this)
        device.handle(wake(transitMs = 0))
        device.handle(CallEvent.RingCancelled(1))
        assertEquals(listOf<CallEffect>(CallEffect.NotifyMissedCall), device.take())
        val ring = checkNotNull(device.manager.claim(1))

        assertTrue(device.handle(CallEvent.GroupRingSettled(ring, GenericRing.MISSED, over = false)))
        assertFalse(device.handle(CallEvent.GroupRingSettled(ring, GenericRing.MISSED, over = false)))

        assertEquals(listOf<CallEffect>(CallEffect.ClearMissedCall), device.take())
    }

    @Test
    fun `should leave the notice of an ended ring to an offer that may have been its own, whichever was read first`() = runTest {
        for (settledFirst in listOf(false, true)) {
            // Given
            val device = CallHarness(this)
            device.handle(wake(transitMs = 0))
            device.handle(CallEvent.RingCancelled(1))
            val ring = checkNotNull(device.manager.claim(1))

            // When
            if (settledFirst) device.handle(CallEvent.GroupRingSettled(ring, GenericRing.MISSED, over = false))
            device.advance(60_000)
            device.receive(offer(callId), ageMs = 60_000, ringId = 1)
            val settledLast = device.handle(CallEvent.GroupRingSettled(ring, GenericRing.MISSED, over = false))

            // Then
            assertFalse(settledLast)
            val notices = device.take().filter { it == CallEffect.NotifyMissedCall || it == CallEffect.ClearMissedCall }
            val expected = if (settledFirst) listOf(CallEffect.NotifyMissedCall, CallEffect.ClearMissedCall, CallEffect.NotifyMissedCall) else listOf(CallEffect.NotifyMissedCall)
            assertEquals("settled first: $settledFirst", expected, notices)
        }
    }

    // ring dismiss

    @Test
    fun `an explicit decline of the generic ring without keys posts the token of the wake that started the ring, once`() = runTest {
        // Given - a second caller's wake joins the ring
        val device = CallHarness(this)
        lockedWithoutKeys(device)
        val first = token(1)
        val later = token(2)
        device.handle(wake(ringId = 1, dismiss = first))
        device.handle(wake(ringId = 2, dismiss = later))

        // When
        device.handle(CallEvent.Decline)
        device.handle(CallEvent.Decline)

        // Then - whoever posts it wipes it, and the later caller's is gone at once: that caller rings out
        assertEquals(listOf(first), device.dismissed())
        assertFalse(first.wiped)
        assertTrue(later.wiped)
    }

    @Test
    fun `a decline of the generic ring posts the token while the keys are still open and no offer was read`() = runTest {
        // Given - between leaving the app and the lock deadline, with no socket to read the offer over
        val device = CallHarness(this)
        lockedWithoutKeys(device)
        device.environment.openKeys()
        val token = token(1)
        device.handle(wake(dismiss = token))

        // When
        device.handle(CallEvent.Decline)

        // Then
        assertEquals(listOf(token), device.dismissed())
    }

    @Test
    fun `the wait for a dismiss ends only once whoever posts it has wiped the token`() = runTest {
        // Given
        val device = CallHarness(this)
        lockedWithoutKeys(device)
        val token = token(1)
        device.handle(wake(dismiss = token))

        // When
        device.handle(CallEvent.Decline)
        val wait = backgroundScope.launch { device.manager.awaitRingDismiss() }
        runCurrent()

        // Then
        assertFalse(wait.isCompleted)
        token.wipe()
        runCurrent()
        assertTrue(wait.isCompleted)
    }

    @Test
    fun `no other end of the ring posts a dismiss, and the token is wiped`() = runTest {
        data class Case(val name: String, val act: suspend CallHarness.() -> Unit)
        val cases = listOf(
            Case("a hang-up, as the system and the app make one") { handle(CallEvent.HangUp) },
            Case("the system ended it") { handle(CallEvent.SystemEnded) },
            Case("it ran out") { advance(60_000) },
            Case("the caller cancelled") { handle(CallEvent.RingCancelled(1)) },
            Case("its frame was dropped") {
                handle(CallEvent.RingRead(1, missed = true))
                handle(CallEvent.Decline)
            },
            Case("answered, then declined") {
                handle(CallEvent.AnswerTapped)
                handle(CallEvent.Decline)
            },
            Case("answered, then hung up") {
                handle(CallEvent.AnswerTapped)
                handle(CallEvent.HangUp)
            },
            Case("the starting caller gave up and another rings on") {
                handle(wake(ringId = 2, dismiss = token(2)))
                handle(CallEvent.RingCancelled(1))
                handle(CallEvent.Decline)
            },
            Case("the offer came and the call was declined with a signed decline") {
                environment.openKeys()
                receive(offer(callId), ringId = 1)
                handle(CallEvent.Decline)
            },
        )
        for (case in cases) {
            // Given
            val device = CallHarness(this)
            lockedWithoutKeys(device)
            val token = token(7)
            device.handle(wake(ringId = 1, dismiss = token))

            // When
            case.act(device)

            // Then
            assertEquals(case.name, emptyList<DismissToken>(), device.dismissed())
            assertTrue(case.name, token.wiped)
        }
    }

    @Test
    fun `a wake that starts no ring has its token wiped at once`() = runTest {
        // Given
        val engaged = CallHarness(this)
        engaged.callUntilOffered()
        val whileEngaged = token(3)
        val cancelled = CallHarness(this)
        cancelled.handle(CallEvent.RingCancelled(1))
        val afterCancel = token(4)

        // When
        engaged.handle(wake(dismiss = whileEngaged))
        cancelled.handle(wake(dismiss = afterCancel))

        // Then
        assertTrue(whileEngaged.wiped)
        assertTrue(afterCancel.wiped)
    }

    @Test
    fun `a decline of a ring whose wake held no secret posts nothing`() = runTest {
        val device = CallHarness(this)
        lockedWithoutKeys(device)
        device.handle(wake())

        device.handle(CallEvent.Decline)

        assertEquals(emptyList<DismissToken>(), device.dismissed())
        assertEquals(CallOutcome.DECLINED, device.state.ended?.outcome)
    }
}
