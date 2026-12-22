package com.nyx.nyxchat.data.directory

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Unit tests for [MediatorOrigin].
 *
 * The directory and every organisation logo are fetched from whatever this returns, so a wrong
 * answer means requests leaving the certificate-pinned host. Cheap to test, expensive to get wrong.
 */
class MediatorOriginTest {

    // matches

    @Test
    fun `an endpoint matches the origin of the same scheme, host and port`() {
        assertTrue(MediatorOrigin.matches("https://mediator.example.org", "https://mediator.example.org"))
        assertTrue(MediatorOrigin.matches("https://mediator.example.org:8443", "https://mediator.example.org:8443"))
    }

    @Test
    fun `a default port written out or left off matches alike, and case and a lone slash do not matter`() {
        assertTrue(MediatorOrigin.matches("https://mediator.example.org:443", "https://mediator.example.org"))
        assertTrue(MediatorOrigin.matches("https://mediator.example.org", "https://mediator.example.org:443"))
        assertTrue(MediatorOrigin.matches("http://mediator.example.org:80", "http://mediator.example.org"))
        assertTrue(MediatorOrigin.matches("HTTPS://Mediator.Example.ORG/", "https://mediator.example.org"))
    }

    @Test
    fun `a different scheme, host or port does not match`() {
        val origin = "https://mediator.example.org"
        assertFalse(MediatorOrigin.matches("http://mediator.example.org", origin))
        assertFalse(MediatorOrigin.matches("https://evil.example.org", origin))
        assertFalse(MediatorOrigin.matches("https://mediator.example.org.evil.org", origin))
        assertFalse(MediatorOrigin.matches("https://mediator.example.org:8443", origin))
        assertFalse(MediatorOrigin.matches("ws://mediator.example.org", origin))
        assertFalse(MediatorOrigin.matches("wss://mediator.example.org:8443/ws", origin))
        assertFalse(MediatorOrigin.matches("ftp://mediator.example.org", origin))
    }

    @Test
    fun `the endpoint form the organisation gateway writes matches the build's origin`() {
        // GATEWAY_SERVICE_ENDPOINT_URI defaults to the mediator's socket URL, wss://host/ws
        val origin = MediatorOrigin.fromWebSocketUrl("wss://mediator.example.org/ws")
        assertTrue(MediatorOrigin.matches("wss://mediator.example.org/ws", origin))
        assertTrue(MediatorOrigin.matches("wss://mediator.example.org:443/ws", origin))
        assertTrue(MediatorOrigin.matches("https://mediator.example.org/ws", origin))
        assertTrue(MediatorOrigin.matches("https://mediator.example.org", origin))
        val local = MediatorOrigin.fromWebSocketUrl("ws://10.0.2.2:8080/ws")
        assertTrue(MediatorOrigin.matches("ws://10.0.2.2:8080/ws", local))
        assertFalse(MediatorOrigin.matches("wss://10.0.2.2:8080/ws", local))
    }

    @Test
    fun `an endpoint with a query, fragment or user info is not an origin`() {
        val origin = "https://mediator.example.org"
        assertFalse(MediatorOrigin.matches("https://mediator.example.org?x=1", origin))
        assertFalse(MediatorOrigin.matches("https://mediator.example.org#frag", origin))
        assertFalse(MediatorOrigin.matches("https://user@mediator.example.org", origin))
        assertFalse(MediatorOrigin.matches("https://mediator.example.org@evil.org", origin))
    }

    @Test
    fun `nothing matches a null origin, and text that is not a URI matches nothing`() {
        assertFalse(MediatorOrigin.matches("https://mediator.example.org", null))
        assertFalse(MediatorOrigin.matches("not a uri", "https://mediator.example.org"))
        assertFalse(MediatorOrigin.matches("", "https://mediator.example.org"))
        assertFalse(MediatorOrigin.matches("https://mediator.example.org", ""))
    }

    @Test
    fun `a socket or http URL maps to the origin without path, query or whitespace`() {
        mapOf(
            "wss://mediator.example.org/ws" to "https://mediator.example.org",
            "wss://mediator.example.org:8443/ws" to "https://mediator.example.org:8443",
            "ws://10.0.2.2:8080/ws" to "http://10.0.2.2:8080",
            "wss://mediator.example.org/some/deep/ws?token=x" to "https://mediator.example.org",
            "https://mediator.example.org/ws" to "https://mediator.example.org",
            "  wss://mediator.example.org/ws  " to "https://mediator.example.org",
        ).forEach { (url, origin) -> assertEquals(url, origin, MediatorOrigin.fromWebSocketUrl(url)) }
    }

    @Test
    fun `a blank URL, a foreign scheme or a missing host is refused`() {
        listOf("   ", "ftp://mediator.example.org/ws", "wss:///ws").forEach { url ->
            assertThrows(url, IllegalArgumentException::class.java) { MediatorOrigin.fromWebSocketUrl(url) }
        }
    }
}
