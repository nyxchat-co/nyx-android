package com.nyx.nyxchat.data.call.rust

import com.nyx.nyxchat.data.call.MediaPlan
import com.nyx.nyxchat.data.call.PeerLinkException
import com.nyx.nyxchat.data.call.RelayPeerConfig
import com.nyx.nyxchat.data.call.RelayStatsGuard
import com.nyx.nyxchat.data.call.SdpType
import com.nyx.nyxchat.data.call.TransceiverDirection
import com.nyx.nyxchat.domain.call.model.CallMedia
import com.nyx.nyxchat.domain.call.model.IceCandidate
import com.nyx.nyxchat.domain.call.model.IceServer
import com.nyx.nyxchat.domain.call.model.IceServersGrant
import com.nyx.nyxchat.ui.call.CallDeviceSelector
import com.nyx.nyxchat.ui.call.DeviceKind
import com.nyx.nyxchat.ui.call.MediaDevice
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import uniffi.navia_call.CandidateType
import uniffi.navia_call.SelectedPair
import uniffi.navia_call.VideoSlot

internal object NoDevices : CallDeviceSelector {
    override fun devices(kind: DeviceKind): List<MediaDevice> = emptyList()

    override fun selected(kind: DeviceKind): String? = null

    override fun select(kind: DeviceKind, id: String) = Unit
}

class RustPeerLinkTest {
    private val native = FakeNativePeer()
    private val video = RustCallVideo(NoDevices) { 0L }
    private val link = RustPeerLink(native, video)
    private val ours = "203.0.113.5:49000"
    private val relay = SelectedPair(CandidateType.RELAY, "udp", ours, CandidateType.RELAY, "198.51.100.9:50000")

    private fun verdict(pair: SelectedPair?, allocations: Set<String> = setOf(ours)): RelayStatsGuard.Verdict {
        native.pair = pair
        return RelayStatsGuard.check(runBlocking { link.stats() }, allocations, emptySet())
    }

    @Test
    fun `descriptions and candidates reach the library in its own types`() = runBlocking {
        assertEquals("offer", link.createOffer(iceRestart = true))
        link.setRemoteDescription(SdpType.ROLLBACK, "sdp")
        assertTrue(link.addRemoteCandidate(IceCandidate("candidate:1", null, 1)))

        assertEquals(listOf("createOffer(true)", "setRemote(ROLLBACK)", "addRemote(, 1)"), native.calls)
    }

    @Test
    fun `a refused call is a link exception that holds no description`() {
        native.fail += "setRemote"

        val e = assertThrows(PeerLinkException::class.java) { runBlocking { link.setRemoteDescription(SdpType.OFFER, "v=0 secret") } }

        assertEquals("setRemoteDescription failed", e.message)
    }

    @Test
    fun `the plan sets both directions and a refusal is a link exception`() {
        link.applyPlan(MediaPlan(TransceiverDirection.SEND_RECV, TransceiverDirection.RECV_ONLY))
        native.fail += "applyPlan"

        assertThrows(PeerLinkException::class.java) { link.applyPlan(MediaPlan.forCall(CallMedia.AUDIO)) }
        assertEquals("applyPlan(SEND_RECV, RECV_ONLY)", native.calls.first())
    }

    @Test
    fun `a relay pair of our own allocation passes the relay guard`() {
        assertEquals(RelayStatsGuard.Verdict.Pass, verdict(relay))
    }

    @Test
    fun `a direct pair ends the call`() {
        val direct = SelectedPair(CandidateType.HOST, "", "192.168.1.4:5000", CandidateType.HOST, "192.168.1.9:5000")

        assertEquals(RelayStatsGuard.Verdict.Fail(RelayStatsGuard.Rule.LOCAL_NOT_RELAY), verdict(direct, setOf("192.168.1.4:5000")))
    }

    @Test
    fun `a relay we did not allocate ends the call`() {
        assertEquals(RelayStatsGuard.Verdict.Fail(RelayStatsGuard.Rule.LOCAL_NOT_OUR_ALLOCATION), verdict(relay, setOf("203.0.113.6:49000")))
    }

    @Test
    fun `a peer address that is neither relay nor signalled ends the call`() {
        val reflexive = SelectedPair(CandidateType.RELAY, "udp", ours, CandidateType.SRFLX, "198.51.100.9:50000")

        assertEquals(RelayStatsGuard.Verdict.Fail(RelayStatsGuard.Rule.REMOTE_NOT_RELAY), verdict(reflexive))
    }

    @Test
    fun `no pair yet asks for another look`() {
        assertTrue(verdict(null) is RelayStatsGuard.Verdict.Recheck)
    }

    @Test
    fun `the servers go over with their credentials`() {
        val grant = IceServersGrant(listOf(IceServer(listOf("turns:turn.example:443?transport=tcp"), "user", "secret")), 600)

        val servers = RelayPeerConfig.from(grant)!!.toNative()

        assertEquals(listOf("turns:turn.example:443?transport=tcp"), servers.single().urls)
        assertEquals("secret", servers.single().credential)
    }

    @Test
    fun `closing hangs up and releases once`() {
        link.close()
        link.close()

        assertEquals(listOf("hangUp"), native.calls)
        assertEquals(1, native.closed)
    }

    @Test
    fun `the camera follows the engine only while the window is up and the call is not held`() {
        video.attach(native)
        link.setCameraEnabled(true)
        video.setScreenVisible(false)
        video.setOnHold(true)
        video.setScreenVisible(true)
        video.setOnHold(false)
        Thread.sleep(300)

        assertEquals("camera(true)", native.calls.last { it.startsWith("camera") })
        assertTrue(video.localVideo.value)
    }

    @Test
    fun `camera requests run one at a time and the newest one is the last`() {
        native.cameraDelayMs = 50
        video.attach(native)

        repeat(10) { link.setCameraEnabled(it % 2 == 0) }
        link.setCameraEnabled(false)
        Thread.sleep(500)

        assertFalse(native.camerasOverlapped)
        assertEquals("camera(false)", native.calls.last { it.startsWith("camera") })
        assertFalse(video.localVideo.value)
    }

    @Test
    fun `no camera request reaches the library after the link is closed`() {
        native.cameraDelayMs = 50
        video.attach(native)
        link.setCameraEnabled(true)
        Thread.sleep(20)
        link.close()
        link.setCameraEnabled(false)
        link.setCameraEnabled(true)
        val before = native.calls.count { it.startsWith("camera") }
        Thread.sleep(200)

        assertEquals(before, native.calls.count { it.startsWith("camera") })
    }

    @Test
    fun `a frame whose buffer does not match its size is dropped and does not throw`() {
        val view = video.createView(com.nyx.nyxchat.utils.PlatformContext(java.util.Locale.ENGLISH), com.nyx.nyxchat.domain.call.VideoSlot.REMOTE) as com.nyx.nyxchat.ui.platform.FrameView
        video.attach(native)
        val sink = checkNotNull(native.sinks[VideoSlot.REMOTE])

        sink.onFrame(uniffi.navia_call.VideoFrame(4u, 4u, 0.toUShort(), ByteArray(10)))
        assertEquals(null, view.image)

        sink.onFrame(uniffi.navia_call.VideoFrame(2u, 2u, 0.toUShort(), ByteArray(16)))
        assertTrue(view.image != null)
    }

    @Test
    fun `a camera the library cannot open leaves the local picture off`() {
        native.fail += "camera"
        video.attach(native)

        link.setCameraEnabled(true)
        Thread.sleep(300)

        assertFalse(video.localVideo.value)
    }

    @Test
    fun `the screen is switched on the library's own sender, and a refusal is a link exception`() {
        runBlocking {
            link.setScreenShare("window-3")
            link.setScreenShare(null)
        }
        native.fail += "screen"

        assertEquals(listOf("screen(window-3)", "screen(null)"), native.calls.filter { it.startsWith("screen") })
        assertThrows(PeerLinkException::class.java) { runBlocking { link.setScreenShare("window-3") } }
    }

    @Test
    fun `a shared screen is drawn whole`() {
        val view = video.createView(com.nyx.nyxchat.utils.PlatformContext(java.util.Locale.ENGLISH), com.nyx.nyxchat.domain.call.VideoSlot.REMOTE, whole = true) as com.nyx.nyxchat.ui.platform.FrameView

        assertTrue(view.whole)
        assertFalse(view.mirrored)
    }

    @Test
    fun `the remote camera is drawn mirrored like the local one`() {
        val context = com.nyx.nyxchat.utils.PlatformContext(java.util.Locale.ENGLISH)
        val remote = video.createView(context, com.nyx.nyxchat.domain.call.VideoSlot.REMOTE) as com.nyx.nyxchat.ui.platform.FrameView
        val local = video.createView(context, com.nyx.nyxchat.domain.call.VideoSlot.LOCAL) as com.nyx.nyxchat.ui.platform.FrameView

        assertTrue(remote.mirrored)
        assertTrue(local.mirrored)
    }

    @Test
    fun `views created before the link get their sinks once it is attached`() {
        val view = video.createView(com.nyx.nyxchat.utils.PlatformContext(java.util.Locale.ENGLISH), com.nyx.nyxchat.domain.call.VideoSlot.LOCAL)
        video.attach(native)
        assertTrue(native.sinks[VideoSlot.LOCAL] != null)

        video.release(view)
        assertEquals(null, native.sinks[VideoSlot.LOCAL])
    }

    @Test
    fun `the peer's picture is noticed while no view shows it, also after the last view went`() {
        var now = 10_000L
        val video = RustCallVideo(NoDevices) { now }
        val frame = uniffi.navia_call.VideoFrame(2u, 2u, 0.toUShort(), ByteArray(16))
        fun arrives(live: Boolean) = runBlocking { withTimeout(5_000) { video.remoteVideoLive.first { it == live } } }
        video.attach(native)
        assertFalse(video.remoteVideoLive.value)

        checkNotNull(native.sinks[VideoSlot.REMOTE]).onFrame(frame)
        arrives(true)
        video.release(video.createView(com.nyx.nyxchat.utils.PlatformContext(java.util.Locale.ENGLISH), com.nyx.nyxchat.domain.call.VideoSlot.REMOTE))
        now += 5_000
        arrives(false)

        checkNotNull(native.sinks[VideoSlot.REMOTE]).onFrame(frame)
        arrives(true)
        video.detach()
    }

    @Test
    fun `another camera chosen while one runs takes a stop and a start`() {
        var chosen: String? = null
        val devices = object : CallDeviceSelector by NoDevices {
            override fun selected(kind: DeviceKind): String? = chosen
        }
        val video = RustCallVideo(devices) { 0L }
        video.attach(native)
        video.wantCamera(true)
        Thread.sleep(200)

        chosen = "second"
        Thread.sleep(900)

        assertEquals(listOf("camera(true)", "camera(false)", "camera(true)"), native.calls.filter { it.startsWith("camera") })
        video.detach()
    }
}
