package com.nyx.nyxchat.desktop.call

import com.nyx.nyxchat.data.call.follow
import com.nyx.nyxchat.desktop.shell.FocusState
import com.nyx.nyxchat.desktop.shell.LockWatcher
import com.nyx.nyxchat.desktop.shell.NotificationSink
import com.nyx.nyxchat.desktop.shell.WindowFocus
import com.nyx.nyxchat.domain.call.CallEffect
import com.nyx.nyxchat.domain.call.CallEnvironment
import com.nyx.nyxchat.domain.call.CallEvent
import com.nyx.nyxchat.domain.call.CallManager
import com.nyx.nyxchat.domain.call.CallSeenMark
import com.nyx.nyxchat.domain.call.CallSeenStore
import com.nyx.nyxchat.domain.call.model.CallEndReason
import com.nyx.nyxchat.domain.call.model.CallId
import com.nyx.nyxchat.domain.call.model.CallMedia
import com.nyx.nyxchat.domain.call.model.CallPeer
import com.nyx.nyxchat.domain.call.model.CallPhase
import com.nyx.nyxchat.domain.call.model.CallSignal
import com.nyx.nyxchat.domain.gcall.GroupCall
import com.nyx.nyxchat.domain.gcall.GroupCallMedia
import com.nyx.nyxchat.domain.gcall.GroupCallStatus
import com.nyx.nyxchat.ui.inapp.InAppNotifier
import com.nyx.nyxchat.ui.inapp.NyxNotice
import java.util.Locale
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest

/** What a call does on the desktop: the ring and its notices, and that the session stays open for as long as a call holds it. */
@OptIn(ExperimentalCoroutinesApi::class)
class DesktopCallsTest {
    private class RecordingSink : NotificationSink {
        val shown = mutableListOf<Pair<Int, String>>()
        val cancelled = mutableListOf<Int>()

        override fun show(id: Int, text: String) {
            shown += id to text
        }

        override fun cancel(id: Int) {
            cancelled += id
        }
    }

    private class RecordingTone : Ringtone {
        var playing = false

        override fun start() {
            playing = true
        }

        override fun stop() {
            playing = false
        }
    }

    private class Seen : CallSeenStore {
        private val marks = HashMap<CallId, CallSeenMark>()

        override suspend fun lookup(callId: CallId): CallSeenMark? = marks[callId]

        override suspend fun record(callId: CallId, ended: Boolean) {
            marks[callId] = if (ended) CallSeenMark.ENDED else CallSeenMark.SEEN
        }
    }

    private class Open : CallEnvironment {
        override fun keysOpen() = true

        override fun sessionUsable() = true

        override fun keyguardLocked() = false

        override fun inForeground() = false

        override fun usesTor() = false
    }

    private val callId = requireNotNull(CallId.parse("50000000-0000-4000-8000-000000000002"))
    private val sdp = "v=0\r\no=- 1 2 IN IP4 127.0.0.1\r\ns=-\r\nt=0 0\r\na=group:BUNDLE 0 1\r\nm=audio 9 UDP/TLS/RTP/SAVPF 111\r\na=ice-ufrag:peer\r\na=ice-pwd:password\r\na=mid:0\r\n"
    private val bob = CallPeer(conversationId = "conv-bob", ourDid = "did:peer:2.us", peerDid = "did:peer:2.bob")

    private val sink = RecordingSink()
    private val tone = RecordingTone()
    private var focus = FocusState.OFF
    private var foreground = false
    private var raised = 0
    private val window = WindowFocus()

    /** One device: the real call state machine, with the desktop surface following it as the runtime makes it. */
    private inner class Device(scope: TestScope) {
        val manager = CallManager({ scope.testScheduler.currentTime }, Open(), Seen(), scope.backgroundScope)
        val surface = DesktopCallSurface(sink, { focus }, { foreground }, window::arrivals, { Locale.ENGLISH }, tone, { raised++ }, {})

        init {
            scope.backgroundScope.launch(UnconfinedTestDispatcher(scope.testScheduler)) {
                manager.effects.collect { effect -> if (effect is CallEffect.NotifyMissedCall) surface.postMissedCall(effect.callId) }
            }
            scope.backgroundScope.launch(UnconfinedTestDispatcher(scope.testScheduler)) {
                manager.state.collect { surface.follow(it) }
            }
        }

        val state get() = manager.state.value

        suspend fun receive(signal: CallSignal, from: CallPeer = bob) = manager.handle(CallEvent.SignalReceived(from, signal, 0))
    }

    private fun offer() = CallSignal.Offer(callId, 1, CallMedia.AUDIO, sdp)

    @Test
    fun `a missed call another device of ours handled takes its notification back, and a group ring its banner and its own`() = runTest {
        val device = Device(this)
        device.surface.postMissedCall(callId)

        device.surface.withdrawMissedCall(callId)

        assertEquals(listOf(MISSED), sink.cancelled)

        val notifier = InAppNotifier()
        val withdrawn = mutableListOf<NyxNotice>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { notifier.withdrawals.collect { withdrawn += it } }
        val ringer = DesktopGroupCallRinger(notifier, sink, { focus }, { foreground }, { Locale.ENGLISH }, {})
        val call = GroupCall("c1", "g1", "did:peer:2.starter", GroupCallMedia.AUDIO, GroupCallStatus.LIVE, null, 0, 0, null, ownStart = false, joinedAtMs = null)
        sink.cancelled.clear()
        ringer.ring(call)

        ringer.missed("c1")
        assertTrue(withdrawn.isEmpty())
        ringer.stop("another")
        assertTrue(sink.cancelled.isEmpty())
        ringer.stop("c1")

        assertEquals(1, withdrawn.size)
        assertEquals(1, sink.cancelled.size)
    }

    @Test
    fun `a missed call seen when the window came to the front no longer keeps a later one up`() = runTest {
        val device = Device(this)
        val later = requireNotNull(CallId.parse("60000000-0000-4000-8000-000000000003"))
        device.surface.postMissedCall(callId)

        window.active = true
        window.active = false
        device.surface.postMissedCall(later)
        device.surface.withdrawMissedCall(later)

        assertEquals(listOf(MISSED), sink.cancelled)
    }

    @Test
    fun `an incoming call rings aloud with the generic text, and accepting then hanging up quiets it`() = runTest {
        val device = Device(this)

        device.receive(offer())

        assertEquals(CallPhase.RINGING, device.state.phase)
        assertTrue(tone.playing)
        assertEquals(listOf(RING to "Incoming call"), sink.shown)

        assertTrue(device.manager.handle(CallEvent.Accept(CallMedia.AUDIO)))

        assertFalse(tone.playing)
        assertEquals(listOf(RING), sink.cancelled)
        assertTrue(device.state.holdsSession)

        assertTrue(device.manager.handle(CallEvent.HangUp))

        assertEquals(CallPhase.ENDED, device.state.phase)
        assertFalse(tone.playing)
    }

    @Test
    fun `an aloud ring raises the window once, however often the ring is raised again`() = runTest {
        val device = Device(this)

        device.surface.raiseRing(aloud = true)
        device.surface.raiseRing(aloud = true)

        assertEquals(1, raised)
    }

    @Test
    fun `a ring leaves the window alone under Do Not Disturb, in a muted chat and while the window is in front`() = runTest {
        val device = Device(this)

        focus = FocusState.ON
        device.surface.raiseRing(aloud = true)
        focus = FocusState.OFF
        device.surface.raiseRing(aloud = false)
        device.surface.clearRing()
        foreground = true
        device.surface.raiseRing(aloud = true)

        assertEquals(0, raised)
    }

    @Test
    fun `a ring that is playing stops when Do Not Disturb turns on`() = runTest {
        val device = Device(this)
        device.surface.raiseRing(aloud = true)
        assertTrue(tone.playing)

        focus = FocusState.ON
        device.surface.raiseRing(aloud = true)

        assertFalse(tone.playing)
    }

    @Test
    fun `the ring's own tone follows what the system says about Focus`() = runTest {
        val table = mapOf(
            FocusState.OFF to true,
            FocusState.UNKNOWN to false,
            FocusState.ON to false,
        )
        for ((state, plays) in table) {
            focus = state
            val device = Device(this)

            device.surface.raiseRing(aloud = true)

            assertEquals(plays, tone.playing, "Focus $state")
            device.surface.clearRing()
        }
    }

    @Test
    fun `a call rings through the notification sound when Focus is unknown and not at all when it is on`() = runTest {
        focus = FocusState.UNKNOWN
        Device(this).surface.raiseRing(aloud = true)
        assertEquals(listOf(RING to "Incoming call"), sink.shown)

        sink.shown.clear()
        focus = FocusState.ON
        Device(this).surface.raiseRing(aloud = true)
        assertEquals(emptyList(), sink.shown)
    }

    @Test
    fun `an unknown Focus rings through the system in front of the window too`() = runTest {
        focus = FocusState.UNKNOWN
        foreground = true

        Device(this).surface.raiseRing(aloud = true)

        assertEquals(listOf(RING to "Incoming call"), sink.shown)
        assertEquals(0, raised)
    }

    @Test
    fun `a call another device of the account answered stops the ring and leaves no missed call`() = runTest {
        val device = Device(this)
        device.receive(offer())

        device.receive(CallSignal.End(callId, 2, CallEndReason.ELSEWHERE))

        assertEquals(CallPhase.ENDED, device.state.phase)
        assertFalse(tone.playing)
        assertEquals(listOf(RING), sink.cancelled)
        assertNull(sink.shown.firstOrNull { it.first == MISSED })
    }

    @Test
    fun `a caller who gives up leaves a missed call notice`() = runTest {
        val device = Device(this)
        device.receive(offer())

        device.receive(CallSignal.End(callId, 2, CallEndReason.CANCELLED))

        assertEquals(MISSED to "Missed call", sink.shown.last())
    }

    @Test
    fun `a muted chat rings silently and a missed call from it posts nothing`() = runTest {
        val device = Device(this)

        device.receive(offer(), from = bob.copy(muted = true))

        assertEquals(CallPhase.RINGING, device.state.phase)
        assertFalse(tone.playing)
        assertEquals(listOf(RING to "Incoming call"), sink.shown)

        device.receive(CallSignal.End(callId, 2, CallEndReason.CANCELLED), from = bob.copy(muted = true))

        assertEquals(listOf(RING to "Incoming call"), sink.shown)
    }

    @Test
    fun `Do Not Disturb silences the ring and posts nothing, for a ring and a missed call alike`() = runTest {
        focus = FocusState.ON
        val device = Device(this)

        device.receive(offer())
        device.receive(CallSignal.End(callId, 2, CallEndReason.CANCELLED))

        assertFalse(tone.playing)
        assertEquals(emptyList(), sink.shown)
    }

    @Test
    fun `the session is never locked while an answered call holds it`() = runTest {
        val device = Device(this)
        var locks = 0
        val watcher = LockWatcher({ 10 * 60_000L }, { false }, { true }, { device.state.holdsSession }, { 60_000L }, { 0L }, { 0L }, { locks++ })
        device.receive(offer())
        device.manager.handle(CallEvent.Accept(CallMedia.AUDIO))

        watcher.check()

        assertEquals(0, locks)
    }

    private companion object {
        const val RING = 2001
        const val MISSED = 2002
    }
}
