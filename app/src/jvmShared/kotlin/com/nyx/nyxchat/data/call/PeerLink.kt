package com.nyx.nyxchat.data.call

import com.nyx.nyxchat.domain.call.model.IceCandidate

/** The type of a description handed to [PeerLink.setLocalDescription] or [PeerLink.setRemoteDescription]. */
enum class SdpType {
    OFFER,
    ANSWER,

    /** Undoes our unanswered local offer; the polite side of a collision (`docs/protocols/calls.md`, "State machine"). */
    ROLLBACK,
}

/** The PeerConnection's connection state: ICE and DTLS together. */
enum class LinkState {
    NEW,
    CONNECTING,
    CONNECTED,
    DISCONNECTED,
    FAILED,
    CLOSED,
}

/** A link call that did not complete. The message is a fixed string: it never holds a description or a candidate. */
class PeerLinkException(message: String) : Exception(message)

/**
 * The only interface libwebrtc sits behind, in neutral types, so that every rule of `docs/protocols/calls.md`, "Media"
 * lives in JVM-tested code ([CallMediaEngine] and its helpers) and the adapter under
 * `data/call/webrtc` decides nothing.
 */
interface PeerLinkFactory {
    /**
     * Loads the WebRTC native library and nothing else: no PeerConnection, no capture device.
     * For a later step that preloads while ringing. A failure shows again on [create].
     */
    fun preload()

    /**
     * A PeerConnection with [config] and no transceivers yet; [events] receives its callbacks on
     * libwebrtc's own thread. Throws [PeerLinkException] when it cannot be created.
     */
    suspend fun create(config: RelayPeerConfig, events: PeerLinkEvents): PeerLink

    /** Every link is closed: a microphone that still records is logged as the bug it is. */
    fun released() = Unit
}

/**
 * One PeerConnection. Every suspend call either completes or throws [PeerLinkException]; none of
 * them changes a description, which only [SdpRelayFilter] does.
 */
interface PeerLink {
    suspend fun createOffer(iceRestart: Boolean): String

    suspend fun createAnswer(): String

    suspend fun setLocalDescription(type: SdpType, sdp: String)

    suspend fun setRemoteDescription(type: SdpType, sdp: String)

    /** The current local description, with the candidates gathered so far, or null when there is none. */
    fun localDescription(): String?

    /** False when libwebrtc refused [candidate]. */
    suspend fun addRemoteCandidate(candidate: IceCandidate): Boolean

    /** New TURN credentials; false when libwebrtc refused the configuration. */
    fun setConfiguration(config: RelayPeerConfig): Boolean

    /**
     * Sets the audio and video transceivers to [plan]: adds them on the offering side, takes the
     * ones the remote offer created on the answering side, attaches the microphone track muted and
     * sets the codec preferences. Throws [PeerLinkException] when libwebrtc refuses.
     */
    fun applyPlan(plan: MediaPlan)

    /** Turns the camera track on or off; no renegotiation (`docs/protocols/calls.md`, "State machine"). */
    fun setCameraEnabled(enabled: Boolean)

    /**
     * Mutes or unmutes the microphone track; local only, no renegotiation. The audio engine records while a track with a
     * source is unmuted, whether or not the link sends, so the engine unmutes only a connected link.
     */
    fun setMicrophoneEnabled(enabled: Boolean) = Unit

    /**
     * Replaces the camera picture with the screen or window [sourceId] on the same video sender, or puts the camera back for
     * null; no renegotiation. Throws [PeerLinkException] when the capture cannot start. A link that cannot capture a screen refuses.
     */
    suspend fun setScreenShare(sourceId: String?): Unit = throw PeerLinkException("screen sharing is not available")

    suspend fun stats(): List<StatEntry>

    /**
     * Releases the PeerConnection, the microphone and the camera. Idempotent. The engine mutes the microphone first
     * ([setMicrophoneEnabled]): the audio engine stops recording on a mute, and not when a link that never sent is disposed.
     */
    fun close()
}

/**
 * The PeerConnection callbacks the engine needs. They arrive on libwebrtc's signalling thread;
 * an implementation only queues them and never calls back into the link from there.
 */
interface PeerLinkEvents {
    /** A gathered candidate, before any filter: the engine applies the sender's filter. */
    fun onLocalCandidate(candidate: IceCandidate)

    fun onGatheringComplete()

    fun onConnection(state: LinkState)

    /** The screen this link shares ended on its own: the window closed or the capture failed. */
    fun onScreenShareEnded() = Unit

    /** The selected candidate pair changed: how an ICE restart on a connected call completes. */
    fun onSelectedPairChanged()
}
