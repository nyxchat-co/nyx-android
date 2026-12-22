package com.nyx.nyxchat.data.call.rust

import uniffi.navia_call.CallException
import uniffi.navia_call.Direction
import uniffi.navia_call.IceCandidate
import uniffi.navia_call.IceServer
import uniffi.navia_call.PeerLinkInterface
import uniffi.navia_call.SdpKind
import uniffi.navia_call.SelectedPair
import uniffi.navia_call.VideoSink
import uniffi.navia_call.VideoSlot

/** The call library's peer connection in memory: every call is written to [calls] by name; names in [fail] throw. */
internal class FakeNativePeer :
    PeerLinkInterface,
    AutoCloseable {
    val calls = mutableListOf<String>()
    val fail = mutableSetOf<String>()
    val sinks = mutableMapOf<VideoSlot, VideoSink?>()
    var pair: SelectedPair? = null
    var closed = 0

    private fun <T> call(name: String, value: T): T {
        calls += name
        if (name.substringBefore('(') in fail) throw CallException.Webrtc("fixed")
        return value
    }

    override suspend fun createOffer(iceRestart: Boolean) = call("createOffer($iceRestart)", "offer")

    override suspend fun createAnswer() = call("createAnswer", "answer")

    override suspend fun setLocalDescription(kind: SdpKind, sdp: String) = call("setLocal($kind)", Unit)

    override suspend fun setRemoteDescription(kind: SdpKind, sdp: String) = call("setRemote($kind)", Unit)

    override fun localDescription(): String? = "local"

    override suspend fun addRemoteCandidate(candidate: IceCandidate) = call("addRemote(${candidate.sdpMid}, ${candidate.sdpMlineIndex})", true)

    override fun applyPlan(audio: Direction, video: Direction) = call("applyPlan($audio, $video)", Unit)

    var cameraDelayMs = 0L
    var camerasRunning = 0
    var camerasOverlapped = false

    override suspend fun setCameraEnabled(enabled: Boolean) {
        if (++camerasRunning > 1) camerasOverlapped = true
        try {
            call("camera($enabled)", Unit)
            kotlinx.coroutines.delay(cameraDelayMs)
        } finally {
            camerasRunning--
        }
    }

    override fun setMicrophoneEnabled(enabled: Boolean) = call("microphone($enabled)", Unit)

    override fun setIceServers(servers: List<IceServer>) = call("servers(${servers.size})", true)

    override suspend fun setScreenShare(sourceId: String?) = call("screen($sourceId)", Unit)

    override suspend fun selectedPair(): SelectedPair? = pair

    override fun setVideoSink(slot: VideoSlot, sink: VideoSink?, maxEdge: UInt) {
        sinks[slot] = sink
    }

    override fun hangUp() {
        calls += "hangUp"
    }

    override fun close() {
        closed++
    }
}
