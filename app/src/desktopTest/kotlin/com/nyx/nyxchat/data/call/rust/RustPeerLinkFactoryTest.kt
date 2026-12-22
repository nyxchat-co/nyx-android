package com.nyx.nyxchat.data.call.rust

import com.nyx.nyxchat.data.call.LinkState
import com.nyx.nyxchat.data.call.PeerLinkEvents
import com.nyx.nyxchat.data.call.PeerLinkException
import com.nyx.nyxchat.data.call.RelayPeerConfig
import com.nyx.nyxchat.domain.call.model.IceCandidate
import com.nyx.nyxchat.domain.call.model.IceServer
import com.nyx.nyxchat.domain.call.model.IceServersGrant
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import uniffi.navia_call.CallException
import uniffi.navia_call.VideoCodec
import uniffi.navia_call.PeerLinkEvents as NativeEvents

class RustPeerLinkFactoryTest {
    private val config = RelayPeerConfig.from(IceServersGrant(listOf(IceServer(listOf("turn:turn.example:3478"), "u", "c")), 600))!!
    private val native = FakeNativePeer()
    private var codecs: List<VideoCodec> = emptyList()
    private var servers = 0
    private var handed: NativeEvents? = null

    private val factory = RustPeerLinkFactory(
        video = RustCallVideo(NoDevices) { 0L },
        load = {},
        open = { s, c, e ->
            servers = s.size
            codecs = c
            handed = e
            native
        },
    )

    private val seen = mutableListOf<String>()
    private val events = object : PeerLinkEvents {
        override fun onLocalCandidate(candidate: IceCandidate) {
            seen += "candidate ${candidate.sdpMid} ${candidate.sdpMLineIndex}"
        }

        override fun onGatheringComplete() {
            seen += "complete"
        }

        override fun onConnection(state: LinkState) {
            seen += "state $state"
        }

        override fun onSelectedPairChanged() {
            seen += "pair"
        }

        override fun onScreenShareEnded() {
            seen += "screen ended"
        }
    }

    @Test
    fun `video is offered as VP8 only and never as H264 or H265`() = runBlocking {
        factory.create(config, events)

        assertEquals(listOf(VideoCodec.VP8), codecs)
        assertTrue(VideoCodec.entries.none { "264" in it.name || "265" in it.name || "HEVC" in it.name })
        assertEquals(1, servers)
    }

    @Test
    fun `library events reach the engine's callbacks in its own types`() = runBlocking {
        factory.create(config, events)
        val native = checkNotNull(handed)

        native.onLocalCandidate(uniffi.navia_call.IceCandidate("candidate:1", "", 0))
        native.onLocalCandidate(uniffi.navia_call.IceCandidate("candidate:2", "1", 1))
        native.onGatheringComplete()
        uniffi.navia_call.LinkState.entries.forEach(native::onState)
        native.onSelectedPairChanged()
        native.onScreenShareEnded()

        assertEquals(
            listOf("candidate null 0", "candidate 1 1", "complete") + LinkState.entries.map { "state $it" } + "pair" + "screen ended",
            seen,
        )
    }

    @Test
    fun `a callback that throws does not cross back into the library`() = runBlocking {
        val failing = object : PeerLinkEvents by events {
            override fun onConnection(state: LinkState) = throw IllegalStateException("fixed")

            override fun onGatheringComplete() = throw IllegalStateException("fixed")
        }
        factory.create(config, failing)
        val native = checkNotNull(handed)

        native.onState(uniffi.navia_call.LinkState.CONNECTED)
        native.onGatheringComplete()
    }

    @Test
    fun `a library that cannot make the connection is a link exception`() {
        val failing = RustPeerLinkFactory(RustCallVideo(NoDevices) { 0L }, {}) { _, _, _ -> throw CallException.Webrtc("fixed") }

        assertThrows(PeerLinkException::class.java) { runBlocking { failing.create(config, events) } }
    }

    @Test
    fun `a library that does not load is a link exception on create and quiet on preload`() {
        val missing = RustPeerLinkFactory(RustCallVideo(NoDevices) { 0L }, { throw UnsatisfiedLinkError("no navia_call") }) { _, _, _ -> throw UnsatisfiedLinkError("no navia_call") }

        missing.preload()
        assertThrows(PeerLinkException::class.java) { runBlocking { missing.create(config, events) } }
    }
}
