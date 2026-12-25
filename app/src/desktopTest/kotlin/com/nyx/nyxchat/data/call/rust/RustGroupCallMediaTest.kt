package com.nyx.nyxchat.data.call.rust

import com.nyx.nyxchat.domain.gcall.GroupCallFailure
import com.nyx.nyxchat.domain.gcall.GroupCallGrant
import com.nyx.nyxchat.domain.gcall.GroupCallIceServer
import com.nyx.nyxchat.domain.gcall.GroupCallMediaEvent
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import uniffi.navia_call.CallException
import uniffi.navia_call.DropReason
import uniffi.navia_call.FrameKeysInterface
import uniffi.navia_call.IceServer
import uniffi.navia_call.RoomEvent
import uniffi.navia_call.RoomInterface
import uniffi.navia_call.RoomListener
import uniffi.navia_call.VideoSink

private class FakeKeys(val callId: String) : FrameKeysInterface {
    val set = mutableListOf<Triple<String, List<Byte>, Int>>()

    override fun setKey(pid: String, material: ByteArray, index: Int): Boolean {
        set += Triple(pid, material.toList(), index)
        return true
    }

    override fun ratchet(pid: String, index: Int): ByteArray? = if (set.any { it.first == pid }) byteArrayOf(9, index.toByte()) else null
}

private class FakeRoom : RoomInterface {
    val calls = mutableListOf<String>()
    val sinks = mutableMapOf<String?, VideoSink?>()
    val proven = mutableListOf<Set<String>>()
    var screenSink: VideoSink? = null
    var sent = true
    var screenFailure: CallException? = null

    override suspend fun disconnect() {
        calls += "disconnect"
    }

    override suspend fun sendData(pid: String, payload: ByteArray): Boolean {
        calls += "send $pid ${payload.size}"
        return sent
    }

    override suspend fun setCamera(enabled: Boolean) {
        calls += "camera $enabled"
    }

    override suspend fun setMicrophone(enabled: Boolean) {
        calls += "microphone $enabled"
    }

    override suspend fun setScreenShare(sourceId: String?) {
        screenFailure?.let { throw it }
        calls += "screen $sourceId"
    }

    override fun setScreenSink(sink: VideoSink?, maxEdge: UInt) {
        screenSink = sink
    }

    override fun setVideoSink(pid: String?, sink: VideoSink?, maxEdge: UInt) {
        sinks[pid] = sink
    }

    override fun setProven(pids: List<String>) {
        proven += pids.toSet()
    }

    override fun showVideoOf(visible: List<String>, focused: String?) {
        calls += "show $visible $focused"
    }
}

class RustGroupCallMediaTest {
    private val grant = GroupCallGrant("wss://sfu.example", "token", listOf(GroupCallIceServer(listOf("turns:t.example:443"), "u", null)), 600)
    private val room = FakeRoom()
    private var keys: FakeKeys? = null
    private var listener: RoomListener? = null
    private var servers: List<IceServer> = emptyList()
    private var failure: CallException? = null
    private var tor = false

    private val media = RustGroupCallMedia(
        connectRoom = { _, _, s, _, l ->
            failure?.let { throw it }
            servers = s
            listener = l
            room
        },
        newKeys = { FakeKeys(it).also { k -> keys = k } },
        torRoute = { tor },
    )

    @Test
    fun `while the route is Tor only a confirmed call connects`() = runBlocking {
        tor = true
        media.connect(grant, "me", "c".toByteArray()) { false }
        assertNull(listener)

        media.connect(grant, "me", "c".toByteArray()) { true }
        assertNotNull(listener)
    }

    @Test
    fun `the key provider is made for the call id and takes the keys set before it at index 0`() = runBlocking {
        media.frameKeys.setKey("pid-a", byteArrayOf(1, 2), 0)

        media.connect(grant, "me", "call-1234".toByteArray()) { true }
        media.frameKeys.setKey("pid-b", byteArrayOf(3), 0)

        val provider = checkNotNull(keys)
        assertEquals("call-1234", provider.callId)
        assertEquals(listOf(Triple("pid-a", listOf<Byte>(1, 2), 0), Triple("pid-b", listOf<Byte>(3), 0)), provider.set)
        assertArrayEquals(byteArrayOf(9, 0), media.frameKeys.ratchet("pid-a", 0))
        assertNull(media.frameKeys.ratchet("nobody", 0))
    }

    @Test
    fun `a reconnect fills the new provider with the latest key of every participant`() = runBlocking {
        media.connect(grant, "me", "c".toByteArray()) { true }
        val first = checkNotNull(keys)
        media.frameKeys.setKey("me", byteArrayOf(1), 0)
        media.frameKeys.setKey("me", byteArrayOf(2), 1)
        media.frameKeys.setKey("p", byteArrayOf(3), 0)

        media.connect(grant, "me", "c".toByteArray()) { true }

        val second = checkNotNull(keys)
        assertTrue(first !== second)
        assertEquals(setOf(Triple("me", listOf<Byte>(2), 1), Triple("p", listOf<Byte>(3), 0)), second.set.toSet())
    }

    @Test
    fun `the keys of an ended call are not handed to the next one`() = runBlocking {
        media.frameKeys.setKey("old", byteArrayOf(1), 0)
        media.connect(grant, "me", "c".toByteArray()) { true }
        media.disconnect()

        media.connect(grant, "me", "d".toByteArray()) { true }

        assertTrue(checkNotNull(keys).set.isEmpty())
    }

    @Test
    fun `the relay servers go to the room with empty names for missing credentials`() = runBlocking {
        media.connect(grant, "me", "c".toByteArray()) { true }

        assertEquals(listOf("turns:t.example:443"), servers.single().urls)
        assertEquals("", servers.single().credential)
    }

    @Test
    fun `a room that does not open is an event, and a refused relay guard is a media failure`() = runBlocking {
        val seen = mutableListOf<GroupCallMediaEvent>()
        val job = launch(UnconfinedTestDispatcher()) { media.events.toList(seen) }
        failure = CallException.Connect("fixed")
        media.connect(grant, "me", "c".toByteArray()) { true }
        failure = CallException.NotRelayed("fixed")
        media.connect(grant, "me", "c".toByteArray()) { true }
        job.cancel()

        assertEquals(listOf(GroupCallMediaEvent.Dropped(GroupCallFailure.UNAVAILABLE), GroupCallMediaEvent.Dropped(GroupCallFailure.MEDIA)), seen)
    }

    @Test
    fun `room events become the call's events`() = runTest(UnconfinedTestDispatcher()) {
        val seen = mutableListOf<GroupCallMediaEvent>()
        val job = launch { media.events.toList(seen) }
        media.connect(grant, "me", "c".toByteArray()) { true }
        val l = checkNotNull(listener)

        listOf(
            RoomEvent.Reconnecting,
            RoomEvent.Reconnected,
            RoomEvent.Dropped(DropReason.NOT_RELAYED),
            RoomEvent.Dropped(DropReason.UNAVAILABLE),
            RoomEvent.RemotePresent("p", "s1", true),
            RoomEvent.RemoteLeft("p", "s1"),
            RoomEvent.Speakers(listOf("p", "q")),
            RoomEvent.RemoteState("p", true, null),
            RoomEvent.FrameFailure("p", true),
            RoomEvent.RemoteScreen("p", true),
            RoomEvent.ScreenShareEnded,
        ).forEach(l::onEvent)
        l.onEvent(RoomEvent.Data("p", byteArrayOf(5)))
        job.cancel()

        val data = seen.last() as GroupCallMediaEvent.Data
        assertEquals("p", data.pid)
        assertArrayEquals(byteArrayOf(5), data.payload)
        assertEquals(
            listOf(
                GroupCallMediaEvent.Connected,
                GroupCallMediaEvent.Reconnecting,
                GroupCallMediaEvent.Reconnected,
                GroupCallMediaEvent.Dropped(GroupCallFailure.MEDIA),
                GroupCallMediaEvent.Dropped(GroupCallFailure.UNAVAILABLE),
                GroupCallMediaEvent.RemotePresent("p", true),
                GroupCallMediaEvent.RemoteLeft("p"),
                GroupCallMediaEvent.Speakers(setOf("p", "q")),
                GroupCallMediaEvent.RemoteState("p", muted = true, camera = null),
                GroupCallMediaEvent.FrameFailure("p", true),
                GroupCallMediaEvent.RemoteScreen("p", true),
                GroupCallMediaEvent.ScreenShareEnded,
            ),
            seen.dropLast(1),
        )
    }

    @Test
    fun `data and video subscriptions go to the room, video only of keyed pseudonyms, and nothing goes before it exists`() = runBlocking {
        assertFalse(media.sendData("p", byteArrayOf(1)))
        media.showVideoOf(setOf("p"), "p")

        media.connect(grant, "me", "c".toByteArray()) { true }
        room.sent = false
        media.frameKeys.setKey("q", byteArrayOf(1), 0)

        assertFalse(media.sendData("p", byteArrayOf(1, 2)))
        media.showVideoOf(setOf("p", "q"), "q")
        media.showVideoOf(setOf("p", "q"), "p")
        assertEquals(listOf("send p 2", "show [q] q", "show [q] null"), room.calls)
    }

    @Test
    fun `a dropped key is overwritten at every index of the ring, and its video is no longer asked for`() = runBlocking {
        media.connect(grant, "me", "c".toByteArray()) { true }
        media.frameKeys.setKey("p", byteArrayOf(1), 0)

        media.frameKeys.dropKey("p")
        media.showVideoOf(setOf("p"), "p")

        val provider = checkNotNull(keys)
        assertEquals((0 until 16).toList(), provider.set.drop(1).map { it.third })
        assertTrue(provider.set.drop(1).all { it.first == "p" && it.second.size == 32 })
        assertEquals(listOf("show [] null"), room.calls)
    }

    @Test
    fun `the keyed pseudonyms are proven to a room when it opens`() = runBlocking {
        media.frameKeys.setKey("a", byteArrayOf(1), 0)

        media.connect(grant, "me", "c".toByteArray()) { true }

        assertEquals(listOf(setOf("a")), room.proven)
    }

    @Test
    fun `a key set proves its pseudonym, and a dropped key takes the proof back`() = runBlocking {
        media.connect(grant, "me", "c".toByteArray()) { true }
        media.frameKeys.setKey("a", byteArrayOf(1), 0)
        media.frameKeys.setKey("b", byteArrayOf(2), 0)

        media.frameKeys.dropKey("a")

        assertEquals(listOf(emptySet(), setOf("a"), setOf("a", "b"), setOf("b")), room.proven)
    }

    @Test
    fun `the proven set is handed over again when a participant arrives`() = runBlocking {
        media.connect(grant, "me", "c".toByteArray()) { true }
        media.frameKeys.setKey("a", byteArrayOf(1), 0)
        room.proven.clear()

        checkNotNull(listener).onEvent(RoomEvent.RemotePresent("a", "s1", false))

        assertEquals(listOf(setOf("a")), room.proven)
    }

    @Test
    fun `a new session under a known pseudonym is a leave and a join and holds no proof`() = runTest(UnconfinedTestDispatcher()) {
        val seen = mutableListOf<GroupCallMediaEvent>()
        val job = launch { media.events.toList(seen) }
        media.connect(grant, "me", "c".toByteArray()) { true }
        val l = checkNotNull(listener)
        l.onEvent(RoomEvent.RemotePresent("a", "s1", true))
        media.frameKeys.setKey("a", byteArrayOf(1), 0)
        seen.clear()

        l.onEvent(RoomEvent.RemotePresent("a", "s2", true))
        job.cancel()

        assertEquals(listOf(GroupCallMediaEvent.RemoteLeft("a"), GroupCallMediaEvent.RemotePresent("a", false)), seen)
        assertEquals(emptySet<String>(), room.proven.last())
        assertEquals((0 until 16).toList(), checkNotNull(keys).set.drop(1).map { it.third })
    }

    @Test
    fun `the leave of a session that another one replaced is no leave`() = runTest(UnconfinedTestDispatcher()) {
        val seen = mutableListOf<GroupCallMediaEvent>()
        val job = launch { media.events.toList(seen) }
        media.connect(grant, "me", "c".toByteArray()) { true }
        val l = checkNotNull(listener)
        l.onEvent(RoomEvent.RemotePresent("a", "s1", false))
        l.onEvent(RoomEvent.RemotePresent("a", "s2", false))
        seen.clear()

        l.onEvent(RoomEvent.RemoteLeft("a", "s1"))
        job.cancel()

        assertTrue(seen.isEmpty())
        assertEquals(setOf("a"), media.participants())
    }

    @Test
    fun `the leave of a replaced session gives the live session its proof back`() = runBlocking {
        media.connect(grant, "me", "c".toByteArray()) { true }
        val l = checkNotNull(listener)
        l.onEvent(RoomEvent.RemotePresent("a", "s1", false))
        l.onEvent(RoomEvent.RemotePresent("a", "s2", false))
        media.frameKeys.setKey("a", byteArrayOf(1), 0)

        l.onEvent(RoomEvent.RemoteLeft("a", "s1"))

        assertEquals(setOf("a"), room.proven.last())
    }

    @Test
    fun `a participant that returns after a reconnect with the same session is a leave and a join`() = runTest(UnconfinedTestDispatcher()) {
        val seen = mutableListOf<GroupCallMediaEvent>()
        val job = launch { media.events.toList(seen) }
        media.connect(grant, "me", "c".toByteArray()) { true }
        val l = checkNotNull(listener)
        l.onEvent(RoomEvent.RemotePresent("a", "s1", false))
        seen.clear()

        l.onEvent(RoomEvent.RemoteLeft("a", "s1"))
        l.onEvent(RoomEvent.RemotePresent("a", "s1", false))
        job.cancel()

        assertEquals(listOf(GroupCallMediaEvent.RemoteLeft("a"), GroupCallMediaEvent.RemotePresent("a", false)), seen)
    }

    @Test
    fun `the same session announced twice is announced once`() = runTest(UnconfinedTestDispatcher()) {
        val seen = mutableListOf<GroupCallMediaEvent>()
        val job = launch { media.events.toList(seen) }
        media.connect(grant, "me", "c".toByteArray()) { true }
        val l = checkNotNull(listener)
        l.onEvent(RoomEvent.RemotePresent("a", "s1", false))
        seen.clear()
        room.proven.clear()

        l.onEvent(RoomEvent.RemotePresent("a", "s1", false))
        job.cancel()

        assertTrue(seen.isEmpty())
        assertTrue(room.proven.isEmpty())
    }

    @Test
    fun `every camera view is mirrored and a shared screen is not`() {
        val context = com.nyx.nyxchat.utils.PlatformContext(java.util.Locale.ENGLISH)

        assertTrue((media.createView(context, "p") as com.nyx.nyxchat.ui.platform.FrameView).mirrored)
        assertTrue((media.createView(context, null) as com.nyx.nyxchat.ui.platform.FrameView).mirrored)
        assertFalse((media.createScreenView(context, "p") as com.nyx.nyxchat.ui.platform.FrameView).mirrored)
    }

    @Test
    fun `a view made before the room opens is wired when it does, and released views are unwired`() = runBlocking {
        val view = media.createView(com.nyx.nyxchat.utils.PlatformContext(java.util.Locale.ENGLISH), "p")
        media.connect(grant, "me", "c".toByteArray()) { true }
        assertTrue(room.sinks["p"] != null)

        media.release(view)
        assertNull(room.sinks["p"])
    }

    @Test
    fun `sharing a screen goes to the room, and a capture that cannot start is reported as not started`() = runBlocking {
        assertFalse("no room yet", media.setScreenShare("screen-1"))
        media.connect(grant, "me", "c".toByteArray()) { true }

        assertTrue(media.setScreenShare("screen-1"))
        assertTrue(media.setScreenShare(null))
        room.screenFailure = CallException.ScreenPermission("fixed")
        assertFalse(media.setScreenShare("screen-1"))

        assertEquals(listOf("screen screen-1", "screen null"), room.calls)
    }

    @Test
    fun `the screen of a sharer is drawn whole through the room's one screen sink, and released with its view`() = runBlocking {
        val view = media.createScreenView(com.nyx.nyxchat.utils.PlatformContext(java.util.Locale.ENGLISH), "p") as com.nyx.nyxchat.ui.platform.FrameView
        media.connect(grant, "me", "c".toByteArray()) { true }
        val sink = checkNotNull(room.screenSink)

        sink.onFrame(uniffi.navia_call.VideoFrame(2u, 2u, 0.toUShort(), ByteArray(16)))

        assertTrue(view.whole)
        assertTrue(view.image != null)
        media.release(view)
        assertNull(room.screenSink)
    }

    @Test
    fun `disconnecting closes the room and drops the keys`() = runBlocking {
        media.connect(grant, "me", "c".toByteArray()) { true }
        media.disconnect()

        assertEquals(listOf("disconnect"), room.calls)
        assertNull(media.frameKeys.ratchet("pid-a", 0))
    }
}
