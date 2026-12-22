package com.nyx.nyxchat.data.call.webrtc

import android.content.Context
import com.nyx.nyxchat.data.call.CallCodecs
import com.nyx.nyxchat.data.call.LinkState
import com.nyx.nyxchat.data.call.MediaPlan
import com.nyx.nyxchat.data.call.PeerLink
import com.nyx.nyxchat.data.call.PeerLinkEvents
import com.nyx.nyxchat.data.call.PeerLinkException
import com.nyx.nyxchat.data.call.RelayPeerConfig
import com.nyx.nyxchat.data.call.SdpType
import com.nyx.nyxchat.data.call.StatEntry
import com.nyx.nyxchat.data.call.TransceiverDirection
import com.nyx.nyxchat.domain.call.model.IceCandidate
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.suspendCancellableCoroutine
import livekit.org.webrtc.AudioSource
import livekit.org.webrtc.AudioTrack
import livekit.org.webrtc.CandidatePairChangeEvent
import livekit.org.webrtc.DataChannel
import livekit.org.webrtc.EglBase
import livekit.org.webrtc.MediaConstraints
import livekit.org.webrtc.MediaStream
import livekit.org.webrtc.MediaStreamTrack
import livekit.org.webrtc.PeerConnection
import livekit.org.webrtc.PeerConnectionFactory
import livekit.org.webrtc.RtpTransceiver
import livekit.org.webrtc.SdpObserver
import livekit.org.webrtc.SessionDescription
import livekit.org.webrtc.VideoTrack
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import livekit.org.webrtc.IceCandidate as RtcIceCandidate

/**
 * One libwebrtc PeerConnection behind [PeerLink]. It decides nothing: the filters, the gate, the
 * batches and the guard live in `CallMediaEngine`; this class only translates.
 *
 * - The asynchronous calls wait on their observer in [suspendCancellableCoroutine]; a failure
 *   becomes a [PeerLinkException] with a fixed message, never libwebrtc's own text, which can
 *   quote the description.
 * - Callbacks arrive on libwebrtc's signalling thread and are only handed to [PeerLinkEvents],
 *   which queues them; nothing calls back into the PeerConnection from there.
 * - The engine calls everything else from its own serial dispatcher, [close] included, so the
 *   PeerConnection is never disposed on the signalling thread.
 * - Video: a plan that sends video attaches the camera track to the video transceiver, disabled
 *   until [setCameraEnabled]; the remote track is handed to [WebRtcVideo] after each description.
 */
internal class WebRtcPeerLink private constructor(
    private val factory: PeerConnectionFactory,
    private val connection: PeerConnection,
    private val context: Context,
    private val egl: EglBase,
    private val video: WebRtcVideo,
) : PeerLink {

    private val closed = AtomicBoolean(false)
    private var audioSource: AudioSource? = null
    private var audioTrack: AudioTrack? = null
    private var camera: CameraSession? = null

    override suspend fun createOffer(iceRestart: Boolean): String {
        if (iceRestart) connection.restartIce()
        return suspendCancellableCoroutine { continuation -> connection.createOffer(CreateObserver(continuation, "createOffer"), MediaConstraints()) }
    }

    override suspend fun createAnswer(): String = suspendCancellableCoroutine { continuation -> connection.createAnswer(CreateObserver(continuation, "createAnswer"), MediaConstraints()) }

    override suspend fun setLocalDescription(type: SdpType, sdp: String) {
        suspendCancellableCoroutine { continuation ->
            connection.setLocalDescription(SetObserver(continuation, "setLocalDescription"), SessionDescription(type.toRtc(), sdp))
        }
        refreshRemoteVideo()
    }

    override suspend fun setRemoteDescription(type: SdpType, sdp: String) {
        suspendCancellableCoroutine { continuation ->
            connection.setRemoteDescription(SetObserver(continuation, "setRemoteDescription"), SessionDescription(type.toRtc(), sdp))
        }
        refreshRemoteVideo()
    }

    override fun localDescription(): String? = connection.localDescription?.description

    override suspend fun addRemoteCandidate(candidate: IceCandidate): Boolean = connection.addIceCandidate(RtcIceCandidate(candidate.sdpMid, candidate.sdpMLineIndex, candidate.candidate))

    override fun setConfiguration(config: RelayPeerConfig): Boolean = connection.setConfiguration(RtcConfigurationMapper.map(config))

    override fun applyPlan(plan: MediaPlan) {
        val audio = transceiver(MediaStreamTrack.MediaType.MEDIA_TYPE_AUDIO, plan.audio)
        if (!audio.sender.setTrack(audioTrack(), false)) throw PeerLinkException("the microphone track was refused")
        direct(audio, plan.audio)
        prefer(audio, MediaStreamTrack.MediaType.MEDIA_TYPE_AUDIO, CallCodecs::isAllowedAudioPayload)
        val videoTransceiver = transceiver(MediaStreamTrack.MediaType.MEDIA_TYPE_VIDEO, plan.video)
        direct(videoTransceiver, plan.video)
        prefer(videoTransceiver, MediaStreamTrack.MediaType.MEDIA_TYPE_VIDEO, CallCodecs::isAllowedVideoPayload)
        if (plan.video == TransceiverDirection.SEND_RECV || plan.video == TransceiverDirection.SEND_ONLY) {
            val session = camera ?: CameraSession(factory, context, egl, video::onCapturing, video::onCameraFacing).also {
                camera = it
                video.attachCamera(it)
            }
            if (!videoTransceiver.sender.setTrack(session.track, false)) throw PeerLinkException("the camera track was refused")
        }
    }

    override fun setCameraEnabled(enabled: Boolean) {
        camera?.setWanted(enabled)
    }

    /** Hands the video receiver's track to the screen, and whether the peer's direction lets it send to us. */
    private fun refreshRemoteVideo() {
        val transceiver = connection.transceivers.firstOrNull { it.mediaType == MediaStreamTrack.MediaType.MEDIA_TYPE_VIDEO && !it.isStopped }
        val track = transceiver?.receiver?.track() as? VideoTrack
        val direction = transceiver?.currentDirection
        val receiving = direction == RtpTransceiver.RtpTransceiverDirection.SEND_RECV || direction == RtpTransceiver.RtpTransceiverDirection.RECV_ONLY
        video.setRemoteTrack(track, receiving)
    }

    override fun setMicrophoneEnabled(enabled: Boolean) {
        audioTrack?.setEnabled(enabled)
    }

    override suspend fun stats(): List<StatEntry> = suspendCancellableCoroutine { continuation ->
        connection.getStats { report -> continuation.resume(StatsMapper.map(report)) }
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        video.setRemoteTrack(null, false)
        camera?.let {
            video.detachCamera(it)
            it.dispose()
        }
        camera = null
        connection.dispose()
        audioTrack?.dispose()
        audioSource?.dispose()
        audioTrack = null
        audioSource = null
    }

    /** The transceiver of [type]: the one a remote offer created on the answering side, or a new one. */
    private fun transceiver(type: MediaStreamTrack.MediaType, direction: TransceiverDirection): RtpTransceiver = connection.transceivers.firstOrNull { it.mediaType == type && !it.isStopped }
        ?: connection.addTransceiver(type, RtpTransceiver.RtpTransceiverInit(direction.toRtc()))
        ?: throw PeerLinkException("the transceiver could not be added")

    private fun direct(transceiver: RtpTransceiver, direction: TransceiverDirection) {
        if (!transceiver.setDirection(direction.toRtc())) throw PeerLinkException("the transceiver direction was refused")
    }

    private fun prefer(transceiver: RtpTransceiver, type: MediaStreamTrack.MediaType, allowed: (String) -> Boolean) {
        val codecs = factory.getRtpReceiverCapabilities(type).codecs.filter { allowed(it.name) }
        if (codecs.isEmpty() || !transceiver.setCodecPreferences(codecs).isSuccess) throw PeerLinkException("the codec preferences were refused")
    }

    private fun audioTrack(): AudioTrack = audioTrack ?: run {
        val source = factory.createAudioSource(MediaConstraints()).also { audioSource = it }
        factory.createAudioTrack(AUDIO_TRACK_ID, source).also {
            it.setEnabled(false)
            audioTrack = it
        }
    }

    private class CreateObserver(private val continuation: CancellableContinuation<String>, private val call: String) : SdpObserver {
        override fun onCreateSuccess(description: SessionDescription) = continuation.resume(description.description)

        override fun onCreateFailure(error: String?) = continuation.resumeWithException(PeerLinkException("$call failed"))

        override fun onSetSuccess() = Unit

        override fun onSetFailure(error: String?) = Unit
    }

    private class SetObserver(private val continuation: CancellableContinuation<Unit>, private val call: String) : SdpObserver {
        override fun onCreateSuccess(description: SessionDescription) = Unit

        override fun onCreateFailure(error: String?) = Unit

        override fun onSetSuccess() = continuation.resume(Unit)

        override fun onSetFailure(error: String?) = continuation.resumeWithException(PeerLinkException("$call failed"))
    }

    /** Hands the callbacks the engine needs to [events] and ignores the rest. */
    private class LinkObserver(private val events: PeerLinkEvents) : PeerConnection.Observer {
        override fun onIceCandidate(candidate: RtcIceCandidate) = events.onLocalCandidate(IceCandidate(candidate.sdp, candidate.sdpMid?.takeIf { it.isNotEmpty() }, candidate.sdpMLineIndex))

        override fun onIceGatheringChange(state: PeerConnection.IceGatheringState) {
            if (state == PeerConnection.IceGatheringState.COMPLETE) events.onGatheringComplete()
        }

        override fun onConnectionChange(state: PeerConnection.PeerConnectionState) = events.onConnection(state.toLink())

        override fun onSelectedCandidatePairChanged(event: CandidatePairChangeEvent) = events.onSelectedPairChanged()

        override fun onSignalingChange(state: PeerConnection.SignalingState) = Unit

        override fun onIceConnectionChange(state: PeerConnection.IceConnectionState) = Unit

        override fun onIceConnectionReceivingChange(receiving: Boolean) = Unit

        override fun onIceCandidatesRemoved(candidates: Array<out RtcIceCandidate>) = Unit

        override fun onAddStream(stream: MediaStream) = Unit

        override fun onRemoveStream(stream: MediaStream) = Unit

        override fun onDataChannel(channel: DataChannel) = Unit

        override fun onRenegotiationNeeded() = Unit
    }

    companion object {
        /** A constant id, so the description names no device-specific track. */
        private const val AUDIO_TRACK_ID = "audio0"

        /** A PeerConnection with [config] and no transceivers; throws [PeerLinkException] when libwebrtc refuses it. */
        fun create(
            factory: PeerConnectionFactory,
            config: RelayPeerConfig,
            events: PeerLinkEvents,
            context: Context,
            egl: EglBase,
            video: WebRtcVideo,
        ): WebRtcPeerLink {
            val connection = factory.createPeerConnection(RtcConfigurationMapper.map(config), LinkObserver(events))
                ?: throw PeerLinkException("createPeerConnection failed")
            return WebRtcPeerLink(factory, connection, context, egl, video)
        }

        private fun SdpType.toRtc(): SessionDescription.Type = when (this) {
            SdpType.OFFER -> SessionDescription.Type.OFFER
            SdpType.ANSWER -> SessionDescription.Type.ANSWER
            SdpType.ROLLBACK -> SessionDescription.Type.ROLLBACK
        }

        private fun TransceiverDirection.toRtc(): RtpTransceiver.RtpTransceiverDirection = when (this) {
            TransceiverDirection.SEND_RECV -> RtpTransceiver.RtpTransceiverDirection.SEND_RECV
            TransceiverDirection.SEND_ONLY -> RtpTransceiver.RtpTransceiverDirection.SEND_ONLY
            TransceiverDirection.RECV_ONLY -> RtpTransceiver.RtpTransceiverDirection.RECV_ONLY
            TransceiverDirection.INACTIVE -> RtpTransceiver.RtpTransceiverDirection.INACTIVE
        }

        private fun PeerConnection.PeerConnectionState.toLink(): LinkState = when (this) {
            PeerConnection.PeerConnectionState.NEW -> LinkState.NEW
            PeerConnection.PeerConnectionState.CONNECTING -> LinkState.CONNECTING
            PeerConnection.PeerConnectionState.CONNECTED -> LinkState.CONNECTED
            PeerConnection.PeerConnectionState.DISCONNECTED -> LinkState.DISCONNECTED
            PeerConnection.PeerConnectionState.FAILED -> LinkState.FAILED
            PeerConnection.PeerConnectionState.CLOSED -> LinkState.CLOSED
        }
    }
}
