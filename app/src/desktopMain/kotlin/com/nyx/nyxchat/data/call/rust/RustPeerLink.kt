package com.nyx.nyxchat.data.call.rust

import com.nyx.nyxchat.data.call.MediaPlan
import com.nyx.nyxchat.data.call.PeerLink
import com.nyx.nyxchat.data.call.PeerLinkException
import com.nyx.nyxchat.data.call.RelayPeerConfig
import com.nyx.nyxchat.data.call.SdpType
import com.nyx.nyxchat.data.call.StatEntry
import com.nyx.nyxchat.data.call.TransceiverDirection
import com.nyx.nyxchat.domain.call.model.IceCandidate
import uniffi.navia_call.CallException
import uniffi.navia_call.CandidateType
import uniffi.navia_call.Direction
import uniffi.navia_call.IceServer
import uniffi.navia_call.PeerLinkInterface
import uniffi.navia_call.SdpKind
import uniffi.navia_call.SelectedPair
import java.util.concurrent.atomic.AtomicBoolean
import uniffi.navia_call.IceCandidate as NativeCandidate

/**
 * One PeerConnection of the navia call library. The library is relay-only itself; the selected pair it reports is still turned
 * into the `getStats` entries that [com.nyx.nyxchat.data.call.RelayStatsGuard] reads, so the engine's rule that a call whose
 * pair is not our own relay allocation ends stays in one place.
 */
internal class RustPeerLink(
    private val native: PeerLinkInterface,
    private val video: RustCallVideo,
) : PeerLink {
    private val closed = AtomicBoolean(false)

    override suspend fun createOffer(iceRestart: Boolean): String = guarded("createOffer") { native.createOffer(iceRestart) }

    override suspend fun createAnswer(): String = guarded("createAnswer") { native.createAnswer() }

    override suspend fun setLocalDescription(type: SdpType, sdp: String) = guarded("setLocalDescription") { native.setLocalDescription(type.toNative(), sdp) }

    override suspend fun setRemoteDescription(type: SdpType, sdp: String) = guarded("setRemoteDescription") { native.setRemoteDescription(type.toNative(), sdp) }

    override fun localDescription(): String? = native.localDescription()

    override suspend fun addRemoteCandidate(candidate: IceCandidate): Boolean = guarded("addRemoteCandidate") { native.addRemoteCandidate(NativeCandidate(candidate.candidate, candidate.sdpMid.orEmpty(), candidate.sdpMLineIndex)) }

    override fun setConfiguration(config: RelayPeerConfig): Boolean = native.setIceServers(config.toNative())

    override fun applyPlan(plan: MediaPlan) {
        try {
            native.applyPlan(plan.audio.toNative(), plan.video.toNative())
        } catch (e: CallException) {
            throw PeerLinkException("applyPlan failed")
        }
    }

    override fun setCameraEnabled(enabled: Boolean) = video.wantCamera(enabled)

    override fun setMicrophoneEnabled(enabled: Boolean) = native.setMicrophoneEnabled(enabled)

    override suspend fun setScreenShare(sourceId: String?) = guarded("setScreenShare") { native.setScreenShare(sourceId) }

    override suspend fun stats(): List<StatEntry> = native.selectedPair()?.let(::statsOf).orEmpty()

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        video.detach()
        native.hangUp()
        (native as? AutoCloseable)?.close()
    }

    private suspend fun <T> guarded(call: String, block: suspend () -> T): T = try {
        block()
    } catch (e: CallException) {
        throw PeerLinkException("$call failed")
    }

    internal companion object {
        private const val TRANSPORT = "transport"
        private const val PAIR = "pair"
        private const val LOCAL = "local"
        private const val REMOTE = "remote"

        /** The selected pair as the one transport, pair and two candidates of a `getStats` report. */
        fun statsOf(pair: SelectedPair): List<StatEntry> = listOf(
            StatEntry("transport", TRANSPORT, mapOf("selectedCandidatePairId" to PAIR)),
            StatEntry("candidate-pair", PAIR, mapOf("transportId" to TRANSPORT, "localCandidateId" to LOCAL, "remoteCandidateId" to REMOTE, "nominated" to true, "state" to "succeeded")),
            StatEntry("local-candidate", LOCAL, mapOf("candidateType" to pair.localType.statName(), "relayProtocol" to pair.localRelayProtocol, "address" to pair.localAddress)),
            StatEntry("remote-candidate", REMOTE, mapOf("candidateType" to pair.remoteType.statName(), "address" to pair.remoteAddress)),
        )

        private fun CandidateType.statName(): String = name.lowercase()
    }
}

internal fun RelayPeerConfig.toNative(): List<IceServer> = servers.map { IceServer(it.urls, it.username, it.credential) }

private fun SdpType.toNative(): SdpKind = when (this) {
    SdpType.OFFER -> SdpKind.OFFER
    SdpType.ANSWER -> SdpKind.ANSWER
    SdpType.ROLLBACK -> SdpKind.ROLLBACK
}

private fun TransceiverDirection.toNative(): Direction = when (this) {
    TransceiverDirection.SEND_RECV -> Direction.SEND_RECV
    TransceiverDirection.SEND_ONLY -> Direction.SEND_ONLY
    TransceiverDirection.RECV_ONLY -> Direction.RECV_ONLY
    TransceiverDirection.INACTIVE -> Direction.INACTIVE
}
