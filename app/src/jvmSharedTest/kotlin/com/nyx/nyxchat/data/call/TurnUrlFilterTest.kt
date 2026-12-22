package com.nyx.nyxchat.data.call

import com.nyx.nyxchat.domain.call.model.IceServer
import com.nyx.nyxchat.domain.call.model.IceServersGrant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The TURN client's URL rule (`docs/protocols/calls.md`, "Mediator control plane"): only `turn:` and `turns:` URLs reach libwebrtc. */
class TurnUrlFilterTest {

    @Test
    fun `should keep turn and turns URLs, with the scheme in lower case`() {
        assertEquals("turn:turn.example.net:3478?transport=udp", TurnUrlFilter.acceptUrl("turn:turn.example.net:3478?transport=udp"))
        assertEquals("turns:turn.example.net:443?transport=tcp", TurnUrlFilter.acceptUrl("turns:turn.example.net:443?transport=tcp"))
        assertEquals("turn:turn.example.net:3478", TurnUrlFilter.acceptUrl("TURN:turn.example.net:3478"))
        assertEquals("turns:turn.example.net:5349", TurnUrlFilter.acceptUrl("TuRnS:turn.example.net:5349"))
    }

    @Test
    fun `should drop every other URL`() {
        listOf(
            "stun:stun.example.net:3478",
            "stuns:stun.example.net:5349",
            "STUN:stun.example.net",
            "http://turn.example.net",
            "",
            "turn:",
            "turn: turn.example.net",
            "turn:turn.example.net:3478\n",
            "turn:turn.example.net\u0000",
            " turn:turn.example.net",
            "turnx:turn.example.net",
        ).forEach { assertNull(it, TurnUrlFilter.acceptUrl(it)) }
    }

    @Test
    fun `should drop a server left with no URL or without its username or credential`() {
        val grant = IceServersGrant(
            servers = listOf(
                IceServer(listOf("stun:stun.example.net", "turn:a.example.net:3478"), "user-a", "cred-a"),
                IceServer(listOf("stun:only.example.net"), "user-b", "cred-b"),
                IceServer(listOf("turn:c.example.net:3478"), "", "cred-c"),
                IceServer(listOf("turn:d.example.net:3478"), "user-d", ""),
            ),
            ttlSeconds = 3_600,
        )

        val filtered = TurnUrlFilter.filter(grant)

        assertEquals(listOf(IceServer(listOf("turn:a.example.net:3478"), "user-a", "cred-a")), filtered.servers)
        assertEquals(3_600, filtered.ttlSeconds)
    }

    @Test
    fun `should leave a grant of only STUN URLs empty`() {
        val filtered = TurnUrlFilter.filter(IceServersGrant(listOf(IceServer(listOf("stun:stun.example.net:3478"), "u", "c")), ttlSeconds = 60))

        assertTrue(filtered.servers.isEmpty())
        assertEquals(60, filtered.ttlSeconds)
    }
}
