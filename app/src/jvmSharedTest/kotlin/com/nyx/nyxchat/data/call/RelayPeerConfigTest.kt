package com.nyx.nyxchat.data.call

import com.nyx.nyxchat.domain.call.model.IceServer
import com.nyx.nyxchat.domain.call.model.IceServersGrant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * The input of the PeerConnection configuration (`docs/protocols/calls.md`, "Media"): built only from a grant that
 * passed [TurnUrlFilter], so no STUN URL can reach it. The fixed policy it is mapped to is pinned
 * by `RtcConfigurationMapperTest`.
 */
class RelayPeerConfigTest {

    private val grant = IceServersGrant(
        servers = listOf(
            IceServer(listOf("stun:stun.example.net:3478", "turn:turn.example.net:3478?transport=udp", "turns:turn.example.net:443?transport=tcp"), "turn-secret-user", "turn-secret-cred"),
        ),
        ttlSeconds = 3_600,
    )

    @Test
    fun `should hold exactly the TURN URLs of the grant`() {
        val config = requireNotNull(RelayPeerConfig.from(grant))

        assertEquals(
            listOf(IceServer(listOf("turn:turn.example.net:3478?transport=udp", "turns:turn.example.net:443?transport=tcp"), "turn-secret-user", "turn-secret-cred")),
            config.servers,
        )
    }

    @Test
    fun `should not exist for a grant with no TURN URL left`() {
        assertNull(RelayPeerConfig.from(IceServersGrant(listOf(IceServer(listOf("stun:stun.example.net"), "u", "c")), 60)))
        assertNull(RelayPeerConfig.from(IceServersGrant(emptyList(), 60)))
    }

    @Test
    fun `should show counts only in toString`() {
        val text = requireNotNull(RelayPeerConfig.from(grant)).toString()

        assertEquals("RelayPeerConfig(servers=1, urls=2)", text)
        assertFalse(text.contains("turn-secret"))
    }
}
