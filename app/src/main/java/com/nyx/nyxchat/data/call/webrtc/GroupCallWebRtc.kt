package com.nyx.nyxchat.data.call.webrtc

import com.nyx.nyxchat.domain.gcall.GroupCallIceServer
import io.livekit.android.renderer.SurfaceViewRenderer
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import livekit.org.webrtc.CryptoOptions
import livekit.org.webrtc.FrameCryptorKeyDerivationAlgorithm
import livekit.org.webrtc.PeerConnection
import livekit.org.webrtc.RTCStatsCollectorCallback
import livekit.org.webrtc.RTCStatsReport
import livekit.org.webrtc.RendererCommon
import livekit.org.webrtc.SoftwareVideoDecoderFactory
import livekit.org.webrtc.SoftwareVideoEncoderFactory
import kotlin.coroutines.resume

/** The libwebrtc types the group call's LiveKit room touches, kept under `data/call/webrtc` with the rest of the adapter. */
internal object GroupCallWebRtc {

    val hkdf = FrameCryptorKeyDerivationAlgorithm.HKDF

    fun encoderFactory() = Vp8OnlyEncoderFactory(SoftwareVideoEncoderFactory())

    fun decoderFactory() = Vp8OnlyDecoderFactory(SoftwareVideoDecoderFactory())

    fun fill(view: SurfaceViewRenderer) {
        view.setScalingType(RendererCommon.ScalingType.SCALE_ASPECT_FILL)
    }

    fun fit(view: SurfaceViewRenderer) {
        view.setScalingType(RendererCommon.ScalingType.SCALE_ASPECT_FIT)
    }

    fun relayConfig(iceServers: List<GroupCallIceServer>): PeerConnection.RTCConfiguration {
        val servers = iceServers.map { server ->
            PeerConnection.IceServer.builder(server.urls)
                .setUsername(server.username.orEmpty())
                .setPassword(server.credential.orEmpty())
                .setTlsCertPolicy(PeerConnection.TlsCertPolicy.TLS_CERT_POLICY_SECURE)
                .createIceServer()
        }
        return PeerConnection.RTCConfiguration(servers).apply {
            iceTransportsType = PeerConnection.IceTransportsType.RELAY
            bundlePolicy = PeerConnection.BundlePolicy.MAXBUNDLE
            rtcpMuxPolicy = PeerConnection.RtcpMuxPolicy.REQUIRE
            iceCandidatePoolSize = 0
            cryptoOptions = CryptoOptions.builder().setEnableGcmCryptoSuites(true).createCryptoOptions()
        }
    }

    /**
     * The relay-only guard: both transports must have selected a pair whose local candidate is a relay candidate.
     * [publisher] and [subscriber] hand the stats of each transport to the callback.
     */
    suspend fun relayOnly(
        looks: Int,
        waitMs: Long,
        publisher: (RTCStatsCollectorCallback) -> Unit,
        subscriber: (RTCStatsCollectorCallback) -> Unit,
    ): Boolean {
        repeat(looks) { look ->
            val verdicts = listOf(report(publisher), report(subscriber)).map { local(it) }
            if (verdicts.any { it == Look.FAIL }) return false
            if (verdicts.none { it == Look.WAIT }) return true
            if (look < looks - 1) delay(waitMs)
        }
        return false
    }

    private enum class Look { PASS, FAIL, WAIT }

    private fun local(report: RTCStatsReport?): Look {
        if (report == null) return Look.WAIT
        val stats = StatsMapper.map(report)
        val byId = stats.associateBy { it.id }
        val transports = stats.filter { it.type == "transport" }
        val pairs = transports.mapNotNull { byId[it.members["selectedCandidatePairId"]] }
        if (pairs.isEmpty()) return Look.WAIT
        for (pair in pairs) {
            val candidate = byId[pair.members["localCandidateId"]] ?: return Look.WAIT
            if (candidate.members["candidateType"] != "relay" || candidate.members["relayProtocol"] == null) return Look.FAIL
        }
        return Look.PASS
    }

    private suspend fun report(ask: (RTCStatsCollectorCallback) -> Unit): RTCStatsReport? = suspendCancellableCoroutine { continuation ->
        try {
            ask { report -> if (continuation.isActive) continuation.resume(report) }
        } catch (e: Exception) {
            if (continuation.isActive) continuation.resume(null)
        }
    }
}
