package com.nyx.nyxchat.data.call.webrtc

import com.nyx.nyxchat.data.call.RelayPeerConfig
import livekit.org.webrtc.CryptoOptions
import livekit.org.webrtc.PeerConnection

/**
 * The PeerConnection configuration of `docs/protocols/calls.md`, "Media", applied by both peers:
 * - `iceServers`: the TURN servers of [RelayPeerConfig] only, each with the secure TLS policy;
 * - relay transport policy, so no host or server-reflexive candidate is ever gathered;
 * - max-bundle, rtcp-mux required, Unified Plan;
 * - a candidate pool of 0, so nothing is gathered before `setLocalDescription`;
 * - continual gathering, for network handover;
 * - the AES-GCM SRTP suites enabled for DTLS-SRTP.
 */
internal object RtcConfigurationMapper {
    fun map(config: RelayPeerConfig): PeerConnection.RTCConfiguration {
        val servers = config.servers.map { server ->
            PeerConnection.IceServer.builder(server.urls)
                .setUsername(server.username)
                .setPassword(server.credential)
                .setTlsCertPolicy(PeerConnection.TlsCertPolicy.TLS_CERT_POLICY_SECURE)
                .createIceServer()
        }
        return PeerConnection.RTCConfiguration(servers).apply {
            iceTransportsType = PeerConnection.IceTransportsType.RELAY
            bundlePolicy = PeerConnection.BundlePolicy.MAXBUNDLE
            rtcpMuxPolicy = PeerConnection.RtcpMuxPolicy.REQUIRE
            sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
            iceCandidatePoolSize = 0
            continualGatheringPolicy = PeerConnection.ContinualGatheringPolicy.GATHER_CONTINUALLY
            cryptoOptions = CryptoOptions.builder().setEnableGcmCryptoSuites(true).createCryptoOptions()
        }
    }
}
