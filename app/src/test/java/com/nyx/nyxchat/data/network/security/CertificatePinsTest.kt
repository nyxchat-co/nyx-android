package com.nyx.nyxchat.data.network.security

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64

/**
 * The mediator's pin set: `mediator.nyxchat.co`, behind Caddy with Let's Encrypt, pinned to the
 * four ISRG roots its chain can end at. Every pin is enforced as written: no date filters it, and a
 * host no config names is refused by the client's guard.
 */
class CertificatePinsTest {

    private val mediator = CertificatePins.MEDIATOR_CONFIG

    @Test
    fun `should pin the exact mediator host and no subdomain`() {
        assertEquals("mediator.nyxchat.co", mediator.domain)
        assertFalse(mediator.includeSubdomains)
        assertFalse(mediator.enforceInDebug)
    }

    @Test
    fun `should carry the four ISRG roots and nothing else`() {
        assertEquals(
            setOf(
                "sha256/C5+lpZ7tcVwmwQIMcRtPbsQtWLABXhQzejna0wHFr8M=", // ISRG Root X1
                "sha256/diGVwiVYbubAI3RW4hB9xU8e/CH2GnkuvVFZE8zmgzI=", // ISRG Root X2
                "sha256/sCkq5UWXjg+7mKu9lMhhYF5bGLsy7VI/UNW3tccdR7w=", // Root YE
                "sha256/fk6IOKit1ild5647BH06ujSIq5XbCgqlbYl6ANhhi88=", // Root YR
            ),
            mediator.pins.map { it.pin }.toSet(),
        )
        assertEquals(4, mediator.pins.size)
    }

    @Test
    fun `should not pin an intermediate, which Let's Encrypt rotates`() {
        // YE2, the intermediate in the live chain
        assertFalse(mediator.pins.any { it.pin == "sha256/s/tdAOmUzd8syaTuqfgGvFcn6DzA5Cmb+Vby1ST+U3Y=" })
    }

    @Test
    fun `should hold well-formed pins, each described`() {
        mediator.pins.forEach { pin ->
            assertTrue(pin.pin, pin.pin.startsWith("sha256/"))
            val digest = Base64.getDecoder().decode(pin.pin.removePrefix("sha256/"))
            assertEquals(pin.pin, 32, digest.size)
            assertTrue(pin.pin, pin.pin.endsWith("="))
            assertFalse(pin.pin, pin.description.isNullOrBlank())
        }
        assertEquals(mediator.pins.size, mediator.pins.map { it.pin }.toSet().size)
    }

    @Test
    fun `should carry no activation or expiry date, so no clock drops a pin`() {
        val fields = CertificatePin::class.java.declaredFields.map { it.name }.filterNot { it.startsWith("$") }.toSet()
        assertEquals(setOf("pin", "description"), fields)
        assertEquals(4, mediator.allPins().size)
    }

    @Test
    fun `should pass the app's own pin validator for every configured host, with no warning`() {
        val result = CertificatePinningValidator().validatePinConfiguration()

        assertTrue(result.domainResults.toString(), result.isValid)
        assertEquals(setOf("mediator.nyxchat.co", "pay.nyxchat.co"), result.domainResults.map { it.domain }.toSet())
        assertTrue(result.domainResults.all { it.warnings.isEmpty() })
    }

    @Test
    fun `should give the mediator config for the mediator host only`() {
        assertSame(mediator, CertificatePins.getConfigForDomain("mediator.nyxchat.co"))
        assertSame(mediator, CertificatePins.getConfigForDomain("Mediator.NyxChat.co"))
    }

    @Test
    fun `should give no config for a subdomain, a lookalike or a parent of the mediator host`() {
        listOf(
            "a.mediator.nyxchat.co",
            "evil-mediator.nyxchat.co",
            "mediator.nyxchat.co.evil.example",
            "nyxchat.co",
            "www.nyxchat.co",
            "",
        ).forEach { host -> assertNull(host, CertificatePins.getConfigForDomain(host)) }
    }

    @Test
    fun `should give no config for an unpinned third-party host`() {
        listOf(
            "navia-abc.example.net",
            "example.net",
            "a.b.example.net",
        ).forEach { host -> assertNull(host, CertificatePins.getConfigForDomain(host)) }
    }

    @Test
    fun `should give no config for a Google host, the retired blob transport`() {
        listOf("storage.googleapis.com", "www.googleapis.com", "www.google.com").forEach { host ->
            assertNull(host, CertificatePins.getConfigForDomain(host))
        }
    }

    @Test
    fun `should list the mediator and the token issuer as the app's only configs, with the same roots`() {
        assertEquals(listOf(mediator, CertificatePins.PAY_ISSUER_CONFIG), CertificatePins.getAllConfigs())
        assertSame(CertificatePins.PAY_ISSUER_CONFIG, CertificatePins.getConfigForDomain("pay.nyxchat.co"))
        assertNull(CertificatePins.getConfigForDomain("a.pay.nyxchat.co"))
        assertEquals(mediator.allPins(), CertificatePins.PAY_ISSUER_CONFIG.allPins())
    }

    @Test
    fun `should make a release pinner pin the mediator host with every pin and no subdomain of it`() {
        val pinner = CertificatePins.pinnerFor(debug = false)

        assertEquals(mediator.allPins().toSet(), pinner.findMatchingPins("mediator.nyxchat.co").map { it.toString() }.toSet())
        assertEquals(mediator.allPins().toSet(), pinner.findMatchingPins("pay.nyxchat.co").map { it.toString() }.toSet())
        listOf("a.mediator.nyxchat.co", "a.pay.nyxchat.co", "nyxchat.co", "storage.googleapis.com", "www.google.com").forEach { host ->
            assertTrue(host, pinner.findMatchingPins(host).isEmpty())
        }
    }

    @Test
    fun `should make a debug pinner pin nothing, so a local mediator can be dialled`() {
        assertTrue(CertificatePins.pinnerFor(debug = true).findMatchingPins("mediator.nyxchat.co").isEmpty())
    }
}
