package com.nyx.nyxchat.data.call

import com.nyx.nyxchat.domain.call.model.IceCandidate
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation

/**
 * A [PeerLink] in memory. Every call is written to [calls] in order, as a short name; the
 * descriptions it hands out and the calls that fail are set by the test.
 */
internal class FakePeerLink(val config: RelayPeerConfig, val events: PeerLinkEvents) : PeerLink {
    val calls = mutableListOf<String>()

    /** The descriptions handed to [setRemoteDescription], and the candidates to [addRemoteCandidate], as the engine filtered them. */
    val remoteDescriptions = mutableListOf<String>()
    val remoteCandidates = mutableListOf<IceCandidate>()
    val configurations = mutableListOf<RelayPeerConfig>()

    var offer: String = MediaFixtures.description()
    var answer: String = MediaFixtures.description()

    /** What [localDescription] returns; [setLocalDescription] sets it from the description handed in. */
    var local: String? = null

    var stats: List<StatEntry> = emptyList()
    var acceptConfiguration = true

    /** Names of the calls that throw [PeerLinkException]; a name in [hang] never returns. */
    val fail = mutableSetOf<String>()
    val hang = mutableSetOf<String>()

    var closed = 0
        private set

    /**
     * The microphone as the device's audio engine drives it (webrtc-sdk's stop-on-mute): [applyPlan] attaches the track muted,
     * it records while the attached track is unmuted and stops on a mute; disposing a link that never sent leaves it recording.
     */
    var capturing = false
        private set
    private var microphoneAttached = false

    /** Whether [applyPlan] attaches the track unmuted, as the desktop's native link does. */
    var microphoneOn = false

    override suspend fun createOffer(iceRestart: Boolean): String = call("createOffer($iceRestart)", "createOffer") { offer }

    override suspend fun createAnswer(): String = call("createAnswer", "createAnswer") { answer }

    override suspend fun setLocalDescription(type: SdpType, sdp: String) = call("setLocal($type)", "setLocal") {
        if (type != SdpType.ROLLBACK) local = sdp
    }

    override suspend fun setRemoteDescription(type: SdpType, sdp: String) = call("setRemote($type)", "setRemote") {
        remoteDescriptions += sdp
    }

    override fun localDescription(): String? = local

    override suspend fun addRemoteCandidate(candidate: IceCandidate): Boolean = call("addRemote", "addRemote") {
        remoteCandidates += candidate
        true
    }

    override fun setConfiguration(config: RelayPeerConfig): Boolean {
        calls += "setConfiguration"
        configurations += config
        return acceptConfiguration
    }

    override fun applyPlan(plan: MediaPlan) {
        calls += "applyPlan(${plan.audio},${plan.video})"
        if ("applyPlan" in fail) throw PeerLinkException("applyPlan failed")
        microphoneAttached = true
        capturing = microphoneOn
    }

    override fun setCameraEnabled(enabled: Boolean) {
        calls += "camera($enabled)"
    }

    override fun setMicrophoneEnabled(enabled: Boolean) {
        calls += "mic($enabled)"
        microphoneOn = enabled
        if (microphoneAttached) capturing = enabled
    }

    /** A screen start waits here until it completes, like the system's dialog. */
    var screenStart: CompletableDeferred<Unit>? = null

    override suspend fun setScreenShare(sourceId: String?) = call("screen($sourceId)", "screen") {}.also {
        if (sourceId != null) screenStart?.await()
    }

    override suspend fun stats(): List<StatEntry> = call("stats", "stats") { stats }

    override fun close() {
        calls += "close"
        closed++
    }

    private suspend fun <T> call(entry: String, name: String, result: () -> T): T {
        calls += entry
        if (name in hang) awaitCancellation()
        if (name in fail) throw PeerLinkException("$name failed")
        return result()
    }
}

/** Hands out [FakePeerLink]s and remembers each. */
internal class FakePeerLinkFactory : PeerLinkFactory {
    val links = mutableListOf<FakePeerLink>()
    var preloads = 0
    var failCreate = false

    /** Called on every new link before the engine uses it, so a test can set its descriptions. */
    var prepare: (FakePeerLink) -> Unit = {}

    /** New links attach the microphone unmuted, as the desktop's native link does. */
    var attachesUnmuted = false

    val last: FakePeerLink get() = links.last()

    override fun preload() {
        preloads++
    }

    override suspend fun create(config: RelayPeerConfig, events: PeerLinkEvents): PeerLink {
        if (failCreate) throw PeerLinkException("create failed")
        return FakePeerLink(config, events).also {
            it.microphoneOn = attachesUnmuted
            prepare(it)
            links += it
        }
    }
}
