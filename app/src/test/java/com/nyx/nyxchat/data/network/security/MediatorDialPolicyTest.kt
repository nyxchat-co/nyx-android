package com.nyx.nyxchat.data.network.security

import okhttp3.CertificatePinner
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * [MediatorDialPolicy]: the socket is dialled only over `wss`, at a host a pin names, with the
 * pins the app really ships for the mediator.
 */
class MediatorDialPolicyTest {

    private val mediator = CertificatePins.MEDIATOR_CONFIG

    private fun pinnerFor(host: String): CertificatePinner = CertificatePinner.Builder().add(host, *mediator.allPins().toTypedArray()).build()

    private val shipped = pinnerFor(mediator.domain)

    @Test
    fun `should allow the mediator over wss with the pins the app ships`() {
        assertNull(MediatorDialPolicy.refusal("wss://mediator.nyxchat.co/ws", shipped))
    }

    @Test
    fun `should refuse the mediator over ws, pinned host or not`() {
        assertNotNull(MediatorDialPolicy.refusal("ws://mediator.nyxchat.co/ws", shipped))
    }

    @Test
    fun `should refuse a host no pin names`() {
        listOf(
            "wss://other.example/ws",
            "wss://evil-mediator.nyxchat.co/ws",
            "wss://mediator.nyxchat.co.evil.example/ws",
            "wss://sub.mediator.nyxchat.co/ws",
            "wss://10.0.2.2:8080/ws",
        ).forEach { url -> assertNotNull(url, MediatorDialPolicy.refusal(url, shipped)) }
    }

    @Test
    fun `should refuse the mediator when the client holds no pins at all`() {
        assertNotNull(MediatorDialPolicy.refusal("wss://mediator.nyxchat.co/ws", CertificatePinner.DEFAULT))
    }

    @Test
    fun `should refuse a URL that does not parse, or is blank`() {
        listOf("", "   ", "not a url", "wss://", "mediator.nyxchat.co").forEach { url ->
            assertNotNull("'$url'", MediatorDialPolicy.refusal(url, shipped))
        }
    }

    @Test
    fun `should not put the path or the query of the URL in the reason`() {
        val reason = MediatorDialPolicy.refusal("wss://other.example/ws?token=secret", shipped)!!

        assertNull(Regex("secret|token").find(reason))
    }
}
