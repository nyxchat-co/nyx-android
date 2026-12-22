package com.nyx.nyxchat.data.call.webrtc

import com.nyx.nyxchat.data.call.RelayPeerConfig
import com.nyx.nyxchat.domain.call.model.IceServer
import com.nyx.nyxchat.domain.call.model.IceServersGrant
import livekit.org.webrtc.PeerConnection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The PeerConnection configuration of `docs/protocols/calls.md`, "Media" on the real `livekit.org.webrtc` classes, which are
 * plain Java and load without the native library: relay only, max-bundle, rtcp-mux required,
 * Unified Plan, no candidate pool, continual gathering, AES-GCM on, the secure TLS policy on
 * every server, and exactly the grant's TURN URLs.
 */
class RtcConfigurationMapperTest {

    private val config = requireNotNull(
        RelayPeerConfig.from(
            IceServersGrant(
                listOf(
                    IceServer(listOf("stun:stun.example.net:3478", "turn:turn.example.net:3478?transport=udp"), "user-1", "cred-1"),
                    IceServer(listOf("turns:turn.example.net:443?transport=tcp"), "user-2", "cred-2"),
                ),
                ttlSeconds = 3_600,
            ),
        ),
    )

    @Test
    fun `should set the fixed relay-only policy`() {
        val rtc = RtcConfigurationMapper.map(config)

        assertEquals(PeerConnection.IceTransportsType.RELAY, rtc.iceTransportsType)
        assertEquals(PeerConnection.BundlePolicy.MAXBUNDLE, rtc.bundlePolicy)
        assertEquals(PeerConnection.RtcpMuxPolicy.REQUIRE, rtc.rtcpMuxPolicy)
        assertEquals(PeerConnection.SdpSemantics.UNIFIED_PLAN, rtc.sdpSemantics)
        assertEquals(0, rtc.iceCandidatePoolSize)
        assertEquals(PeerConnection.ContinualGatheringPolicy.GATHER_CONTINUALLY, rtc.continualGatheringPolicy)
        assertTrue("AES-GCM off", rtc.cryptoOptions?.srtp?.enableGcmCryptoSuites == true)
    }

    @Test
    fun `should hand libwebrtc exactly the TURN URLs and credentials, with the secure TLS policy`() {
        val servers = RtcConfigurationMapper.map(config).iceServers

        assertEquals(listOf(listOf("turn:turn.example.net:3478?transport=udp"), listOf("turns:turn.example.net:443?transport=tcp")), servers.map { it.urls })
        assertEquals(listOf("user-1", "user-2"), servers.map { it.username })
        assertEquals(listOf("cred-1", "cred-2"), servers.map { it.password })
        assertTrue(servers.all { it.tlsCertPolicy == PeerConnection.TlsCertPolicy.TLS_CERT_POLICY_SECURE })
        assertTrue(servers.flatMap { it.urls }.none { it.startsWith("stun", ignoreCase = true) })
    }
}
