package com.nyx.nyxchat.data.gcall

import com.nyx.nyxchat.data.call.webrtc.WebRtcRuntime
import com.nyx.nyxchat.domain.gcall.GroupCallFailure
import com.nyx.nyxchat.domain.gcall.GroupCallGrant
import com.nyx.nyxchat.domain.gcall.GroupCallMediaEvent
import io.livekit.android.events.EventListenable
import io.livekit.android.events.RoomEvent
import io.livekit.android.room.Room
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import livekit.org.webrtc.RTCStatsCollectorCallback
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.concurrent.ExecutionException

/** The native side of [LiveKitGroupCallMedia]: nothing native is touched before the call library is loaded. */
@RunWith(RobolectricTestRunner::class)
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
}
