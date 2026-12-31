package com.nyx.nyxchat.data.gcall

import android.os.Looper
import com.nyx.nyxchat.data.call.webrtc.WebRtcRuntime
import com.nyx.nyxchat.domain.gcall.GroupCallFailure
import com.nyx.nyxchat.domain.gcall.GroupCallGrant
import com.nyx.nyxchat.domain.gcall.GroupCallMediaEvent
import io.livekit.android.events.EventListenable
import io.livekit.android.events.RoomEvent
import io.livekit.android.renderer.SurfaceViewRenderer
import io.livekit.android.room.Room
import io.livekit.android.room.participant.Participant
import io.livekit.android.room.participant.RemoteParticipant
import io.livekit.android.room.track.RemoteAudioTrack
import io.livekit.android.room.track.RemoteTrackPublication
import io.livekit.android.room.track.RemoteVideoTrack
import io.livekit.android.room.track.Track
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import livekit.LivekitModels
import livekit.org.webrtc.AudioTrack
import livekit.org.webrtc.RTCStats
import livekit.org.webrtc.RTCStatsCollectorCallback
import livekit.org.webrtc.RTCStatsReport
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito
import org.mockito.kotlin.any
import org.mockito.kotlin.atLeastOnce
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.doThrow
import org.mockito.kotlin.inOrder
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.math.BigInteger
import java.util.concurrent.ExecutionException

/** The native side of [LiveKitGroupCallMedia]: nothing native is touched before the call library is loaded. */
@RunWith(RobolectricTestRunner::class)
@OptIn(ExperimentalCoroutinesApi::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class LiveKitGroupCallMediaTest {

    @Test
    fun `a group call that is the first call since start loads the library before its key provider, and ends when that fails`() = runTest(UnconfinedTestDispatcher()) {
        // LiveKit hands on what its own set-up threw as an ExecutionException
        for (failure in listOf(UnsatisfiedLinkError("not loaded"), ExecutionException(UnsatisfiedLinkError("not loaded")))) {
            // No native library on the JVM: anything native that runs before the load fails as on a fresh process
            val runtime: WebRtcRuntime = mock { on { prepareLiveKit() } doAnswer { throw failure } }
            val media = LiveKitGroupCallMedia(RuntimeEnvironment.getApplication(), runtime, mock())
            val dropped = backgroundScope.launch { assertEquals(GroupCallMediaEvent.Dropped(GroupCallFailure.MEDIA), media.events.first()) }

            media.connect(grant, "pid", "call".toByteArray()) { true }

            dropped.join()
        }
    }

    private val grant = GroupCallGrant("wss://sfu.example.org", "token", emptyList(), 60)

    /** A room that joins at once and whose transports never show the pair they selected, so the relay guard looks for 15 s. */
    private fun room(): Room = mock {
        on { events } doReturn object : EventListenable<RoomEvent> {
            override val events = MutableSharedFlow<RoomEvent>()
        }
        on { state } doReturn Room.State.CONNECTED
        on { getPublisherRTCStats(any()) } doAnswer { it.getArgument<RTCStatsCollectorCallback>(0).onStatsDelivered(null) }
        on { getSubscriberRTCStats(any()) } doAnswer { it.getArgument<RTCStatsCollectorCallback>(0).onStatsDelivered(null) }
    }

    private fun keyed(room: Room) = LiveKitGroupCallMedia.KeyedRoom(room, mock())

    @Test
    fun `an attempt whose room was lost while it was looked at says nothing more and leaves the room that is open now alone`() = runTest(UnconfinedTestDispatcher()) {
        for (next in listOf(room(), null)) {
            val lost = room()
            val rooms = ArrayDeque(listOfNotNull(lost, next))
            val media = LiveKitGroupCallMedia(mock()) { _, _ -> keyed(rooms.removeFirst()) }
            val said = mutableListOf<GroupCallMediaEvent>()
            val listener = backgroundScope.launch { media.events.toList(said) }
            backgroundScope.launch { media.connect(grant, "pid-1", ByteArray(0)) { true } }
            advanceTimeBy(5_000)

            whenever(lost.state).thenReturn(Room.State.DISCONNECTED)
            if (next != null) backgroundScope.launch { media.connect(grant, "pid-2", ByteArray(0)) { true } }
            advanceTimeBy(12_000)

            assertEquals("another room: ${next != null}", emptyList<GroupCallMediaEvent>(), said)
            next?.let { verify(it, never()).disconnect() }
            listener.cancel()
        }
    }

    @Test
    fun `a room that was made after its attempt was given up is let go and never entered`() = runTest(UnconfinedTestDispatcher()) {
        val late = room()
        var attempt: Job? = null
        val media = LiveKitGroupCallMedia(mock()) { _, _ ->
            attempt!!.cancel()
            keyed(late)
        }
        attempt = launch(start = CoroutineStart.LAZY) { media.connect(grant, "pid", ByteArray(0)) { true } }
        attempt.start()
        attempt.join()

        verify(late).release()
        verify(late, never()).connect(any(), any(), any())
        media.setMicrophone(true)
        verify(late, never()).localParticipant
    }

    /** A participant of a room with the publications a test gives it, and the events the room tells of them. */
    private class Peer(val pid: String = "pid-bob") {
        val publications = LinkedHashMap<String, RemoteTrackPublication>()
        val participant: RemoteParticipant = mock {
            on { identity } doReturn Participant.Identity(pid)
            on { sid } doReturn Participant.Sid("PA_$pid")
            on { trackPublications } doAnswer { LinkedHashMap<String, io.livekit.android.room.track.TrackPublication>(publications) }
        }
        val events = MutableSharedFlow<RoomEvent>(extraBufferCapacity = 8)

        /** The others in this one's room, told of after it. */
        val others = mutableListOf<Peer>()
        val room: Room = mock {
            on { this.events } doReturn object : EventListenable<RoomEvent> {
                override val events = this@Peer.events
            }
            on { state } doReturn Room.State.CONNECTED
            on { remoteParticipants } doAnswer { (listOf(this@Peer) + others).associate { Participant.Identity(it.pid) to it.participant } }
        }

        /** A publication of [source] that has its [track], subscribed as long as that was the last thing asked. */
        fun publishes(
            source: Track.Source,
            track: Track = mock<RemoteAudioTrack>(),
            encryption: LivekitModels.Encryption.Type = LivekitModels.Encryption.Type.GCM,
        ): RemoteTrackPublication {
            var asked = false
            val trackSid = "TR_${publications.size}"
            val publication: RemoteTrackPublication = mock {
                on { sid } doReturn trackSid
                on { this.source } doReturn source
                on { encryptionType } doReturn encryption
                on { this.track } doReturn track
                on { subscribed } doAnswer { asked }
                on { setSubscribed(any()) } doAnswer { asked = it.getArgument(0) }
            }
            publications[trackSid] = publication
            return publication
        }
    }

    /** The media in [peer]'s room, with its events heard. */
    private suspend fun TestScope.inRoom(peer: Peer): LiveKitGroupCallMedia {
        val media = LiveKitGroupCallMedia(mock(), UnconfinedTestDispatcher(testScheduler)) { _, _ -> keyed(peer.room) }
        backgroundScope.launch { media.connect(grant, "pid-ours", ByteArray(0)) { true } }
        runCurrent()
        return media
    }

    private fun TestScope.says(peer: Peer, event: RoomEvent) {
        peer.events.tryEmit(event)
        shadowOf(Looper.getMainLooper()).idle()
        runCurrent()
    }

    private fun TestScope.settled(block: () -> Unit) {
        block()
        shadowOf(Looper.getMainLooper()).idle()
        runCurrent()
    }

    @Test
    fun `a track that arrives outside the rule is switched off and its subscription is taken back`() = runTest(UnconfinedTestDispatcher()) {
        class Case(val name: String, val proven: Boolean, val encryption: LivekitModels.Encryption.Type, val plays: Boolean, val published: Boolean = true)
        listOf(
            Case("nobody proved under the pseudonym", proven = false, LivekitModels.Encryption.Type.GCM, plays = false),
            Case("published with no encryption", proven = true, LivekitModels.Encryption.Type.NONE, plays = false),
            Case("unpublished by the time it arrives", proven = true, LivekitModels.Encryption.Type.GCM, plays = false, published = false),
            Case("inside the rule", proven = true, LivekitModels.Encryption.Type.GCM, plays = true),
        ).forEach { case ->
            val peer = Peer()
            val media = inRoom(peer)
            if (case.proven) settled { media.frameKeys.setKey(peer.pid, ByteArray(32), 0) }
            val track: RemoteAudioTrack = mock()
            val publication = peer.publishes(Track.Source.MICROPHONE, track, case.encryption)
            if (!case.published) peer.publications.clear()

            says(peer, RoomEvent.TrackSubscribed(peer.room, track, publication, peer.participant))

            verify(track).enabled = case.plays
            verify(track, never()).enabled = !case.plays
            verify(publication).setSubscribed(case.plays)
            media.disconnect()
        }
    }

    @Test
    fun `a track switched off for a withdrawn proof is switched on when the pseudonym is proven again`() = runTest(UnconfinedTestDispatcher()) {
        val peer = Peer()
        val media = inRoom(peer)
        val track: RemoteAudioTrack = mock()
        peer.publishes(Track.Source.MICROPHONE, track)

        settled { media.frameKeys.setKey(peer.pid, ByteArray(32), 0) }
        settled { media.frameKeys.dropKey(peer.pid) }
        settled { media.frameKeys.setKey(peer.pid, ByteArray(32), 0) }

        inOrder(track) {
            verify(track).enabled = true
            verify(track).enabled = false
            verify(track).enabled = true
        }
        media.disconnect()
    }

    @Test
    fun `the rule is read again once a track is on, nothing unpublished is switched on, and a failed unsubscribe stops nothing`() = runTest(UnconfinedTestDispatcher()) {
        // The proof is withdrawn while the track is being switched on
        val withdrawn = Peer()
        val first = inRoom(withdrawn)
        val track: RemoteAudioTrack = mock()
        withdrawn.publishes(Track.Source.MICROPHONE, track)
        doAnswer { if (it.getArgument<Boolean>(0)) first.frameKeys.dropKey(withdrawn.pid) }.whenever(track).enabled = true
        settled { first.frameKeys.setKey(withdrawn.pid, ByteArray(32), 0) }
        verify(track, atLeastOnce()).enabled = false
        first.disconnect()

        // The publication goes while the pass over the ones that were there runs
        val gone = Peer()
        val second = inRoom(gone)
        val late: RemoteAudioTrack = mock()
        val microphone: RemoteAudioTrack = mock()
        gone.publishes(Track.Source.MICROPHONE, microphone)
        val unpublished = gone.publishes(Track.Source.SCREEN_SHARE_AUDIO, late)
        doAnswer { gone.publications.values.remove(unpublished) }.whenever(microphone).enabled = true
        settled { second.frameKeys.setKey(gone.pid, ByteArray(32), 0) }
        verify(late, never()).enabled = true
        second.disconnect()

        // Taking a subscription back throws
        val failing = Peer()
        val third = inRoom(failing)
        val one: RemoteAudioTrack = mock()
        val two: RemoteAudioTrack = mock()
        val publications = listOf(failing.publishes(Track.Source.MICROPHONE, one), failing.publishes(Track.Source.SCREEN_SHARE_AUDIO, two))
        settled { third.frameKeys.setKey(failing.pid, ByteArray(32), 0) }
        publications.forEach { doThrow(IllegalStateException()).whenever(it).setSubscribed(false) }
        settled { third.frameKeys.dropKey(failing.pid) }
        verify(one).enabled = false
        verify(two).enabled = false
        third.disconnect()
    }

    @Test
    fun `a tile draws only a camera and a screen inside the rule, and lets go of one that leaves it`() = runTest(UnconfinedTestDispatcher()) {
        val peer = Peer()
        val media = inRoom(peer)
        val camera: RemoteVideoTrack = mock()
        val screen: RemoteVideoTrack = mock()
        peer.publishes(Track.Source.CAMERA, camera)
        peer.publishes(Track.Source.SCREEN_SHARE, screen)
        Mockito.mockConstruction(SurfaceViewRenderer::class.java).use {
            val context = RuntimeEnvironment.getApplication()
            media.showVideoOf(setOf(peer.pid), peer.pid)

            // Nobody has proved under the pseudonym
            val early = media.createView(context, peer.pid) as SurfaceViewRenderer
            val earlyScreen = media.createScreenView(context, peer.pid) as SurfaceViewRenderer
            verify(camera, never()).addRenderer(early)
            verify(screen, never()).addRenderer(earlyScreen)

            settled { media.frameKeys.setKey(peer.pid, ByteArray(32), 0) }
            verify(camera).addRenderer(early)
            verify(screen).addRenderer(earlyScreen)

            settled { media.frameKeys.dropKey(peer.pid) }
            verify(camera).removeRenderer(early)
            verify(screen).removeRenderer(earlyScreen)
        }
        media.disconnect()
    }

    /** A statistics report: the relayed pair the guard asks for, and the inbound audio [streams]. */
    private fun report(streams: List<Stream>): RTCStatsReport {
        val entries = mutableListOf(
            RTCStats(0, "transport", "T", mapOf("selectedCandidatePairId" to "P")),
            RTCStats(0, "candidate-pair", "P", mapOf("localCandidateId" to "L")),
            RTCStats(0, "local-candidate", "L", mapOf("candidateType" to "relay", "relayProtocol" to "udp")),
        )
        streams.forEach {
            entries += RTCStats(0, "inbound-rtp", "IN-${it.track}", mapOf("kind" to "audio", "trackIdentifier" to it.track, "mid" to it.section, "packetsReceived" to BigInteger.valueOf(it.packets)))
        }
        return RTCStatsReport(0, entries.associateBy { it.id })
    }

    private class Stream(val track: String, val section: String, var packets: Long = 0, var sending: Boolean = true)

    /** The room's statistics give [streams] as they are at each reading, after one more packet on those that send. */
    private fun Peer.receives(streams: () -> List<Stream>) {
        whenever(room.getPublisherRTCStats(any())).thenAnswer { it.getArgument<RTCStatsCollectorCallback>(0).onStatsDelivered(report(emptyList())) }
        whenever(room.getSubscriberRTCStats(any())).thenAnswer {
            val now = streams()
            now.filter { stream -> stream.sending }.forEach { stream -> stream.packets++ }
            it.getArgument<RTCStatsCollectorCallback>(0).onStatsDelivered(report(now))
        }
    }

    @Test
    fun `a stream no track accounts for mutes the room while it receives, and ends the call when it lasts`() = runTest(UnconfinedTestDispatcher()) {
        class Case(val name: String, val then: (Peer, Stream) -> Unit, val ends: Boolean, val heardAgain: Boolean)
        listOf(
            Case("it goes on", then = { _, _ -> }, ends = true, heardAgain = false),
            Case("nothing more arrives on it", then = { _, stranger -> stranger.sending = false }, ends = false, heardAgain = true),
            Case("the room reconnects meanwhile", then = { peer, _ -> says(peer, RoomEvent.Reconnecting(peer.room)) }, ends = false, heardAgain = false),
        ).forEach { case ->
            val peer = Peer()
            val known: AudioTrack = mock { on { id() } doReturn "known" }
            val track: RemoteAudioTrack = mock { on { rtcTrack } doReturn known }
            peer.publishes(Track.Source.MICROPHONE, track)
            val owned = Stream("known", "0")
            val stranger = Stream("stranger", "1")
            var streams = listOf(owned)
            peer.receives { streams }
            val media = inRoom(peer)
            val said = mutableListOf<GroupCallMediaEvent>()
            val listener = backgroundScope.launch { media.events.toList(said) }
            advanceTimeBy(1_000)
            verify(peer.room, never()).setSpeakerMute(true)

            streams = listOf(owned, stranger)
            advanceTimeBy(300)
            verify(peer.room).setSpeakerMute(true)

            case.then(peer, stranger)
            advanceTimeBy(300)
            verify(peer.room, if (case.heardAgain) times(1) else never()).setSpeakerMute(false)
            advanceTimeBy(if (case.name == "the room reconnects meanwhile") 3_000 else 4_000)

            assertEquals(case.name, case.ends, GroupCallMediaEvent.Dropped(GroupCallFailure.MEDIA) in said)
            listener.cancel()
            media.disconnect()
        }
    }

    @Test
    fun `the stream of a track that has just left mutes nothing`() = runTest(UnconfinedTestDispatcher()) {
        val peer = Peer()
        val known: AudioTrack = mock { on { id() } doReturn "known" }
        val track: RemoteAudioTrack = mock { on { rtcTrack } doReturn known }
        val publication = peer.publishes(Track.Source.MICROPHONE, track)
        val owned = Stream("known", "0")
        peer.receives { listOf(owned) }
        val media = inRoom(peer)
        advanceTimeBy(1_000)

        peer.publications.values.remove(publication)
        advanceTimeBy(1_000)

        verify(peer.room, never()).setSpeakerMute(true)
        media.disconnect()
    }

    @Test
    fun `the track an event brings is switched off when the publication holds another`() = runTest(UnconfinedTestDispatcher()) {
        val peer = Peer()
        val media = inRoom(peer)
        settled { media.frameKeys.setKey(peer.pid, ByteArray(32), 0) }
        val held: RemoteAudioTrack = mock()
        val brought: RemoteAudioTrack = mock()
        val publication = peer.publishes(Track.Source.MICROPHONE, held)

        says(peer, RoomEvent.TrackSubscribed(peer.room, brought, publication, peer.participant))

        verify(brought).enabled = false
        verify(held).enabled = true
        media.disconnect()
    }

    @Test
    fun `a track kept from a subscription taken back leaves alone the one now in its place`() = runTest(UnconfinedTestDispatcher()) {
        listOf(true, false).forEach { keptFirst ->
            val name = if (keptFirst) "the kept track is gone over first" else "the track in its place is gone over first"
            val a = Peer("pid-a")
            val x = Peer("pid-x")
            val host = if (keptFirst) a else x
            host.others += if (keptFirst) x else a
            // Two wrappers of the one native track of a transceiver: what is written to either is read by both
            var on = false
            val kept: RemoteVideoTrack = mock()
            val inItsPlace: RemoteVideoTrack = mock()
            listOf(kept, inItsPlace).forEach { track -> doAnswer { on = it.getArgument(0) }.whenever(track).enabled = any() }
            val media = inRoom(host)
            Mockito.mockConstruction(SurfaceViewRenderer::class.java).use {
                val camera = a.publishes(Track.Source.CAMERA, kept)
                settled { media.frameKeys.setKey(a.pid, ByteArray(32), 0) }
                settled { media.frameKeys.setKey(x.pid, ByteArray(32), 0) }
                settled { media.showVideoOf(setOf(a.pid), a.pid) }
                val tile = media.createView(RuntimeEnvironment.getApplication(), a.pid) as SurfaceViewRenderer

                // A is paged away, and the server gives A's transceiver to the camera of X
                settled { media.showVideoOf(setOf(x.pid), x.pid) }
                val other = x.publishes(Track.Source.CAMERA, inItsPlace)
                on = true // The SDK starts a track as it arrives
                says(host, RoomEvent.TrackSubscribed(host.room, inItsPlace, other, x.participant))
                settled { media.frameKeys.setKey(a.pid, ByteArray(32) { 1 }, 0) }
                assertTrue(name, on)
                settled { media.showVideoOf(setOf(x.pid), x.pid) }
                assertTrue(name, on)

                // A is shown again: the kept track may still carry X, so the tile waits for A's own
                settled { media.showVideoOf(setOf(a.pid, x.pid), a.pid) }
                verify(kept, times(1)).addRenderer(tile)
                val fresh: RemoteVideoTrack = mock()
                doReturn(fresh).whenever(camera).track
                says(host, RoomEvent.TrackSubscribed(host.room, fresh, camera, a.participant))
                verify(fresh).addRenderer(tile)
                verify(fresh).enabled = true
            }
            media.disconnect()
        }
    }
}
