package com.nyx.nyxchat.data.network.security

import com.nyx.nyxchat.data.network.clearnetClient
import com.nyx.nyxchat.data.network.interceptor.LoggingInterceptor
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A release client refuses every host no pin names, because OkHttp's pinner passes such a host. The
 * refusal comes before a connection opens, so no byte leaves.
 */
class PinnedHostGuardTest {

    private val release = clearnetClient(debug = false, gate = ClearnetGate { false })
    private val debug = clearnetClient(debug = true, gate = ClearnetGate { false })

    private fun refusal(client: OkHttpClient, url: String): Throwable? = runCatching { client.newCall(Request.Builder().url(url).build()).execute().close() }.exceptionOrNull()

    @Test
    fun `should refuse an unpinned host without opening a connection`() {
        listOf(
            "https://www.google.com/generate_204",
            "https://storage.googleapis.com/nyx-blobs/b/x",
            "https://a.mediator.nyxchat.co/health",
            "https://evil.example/x",
            "http://mediator.nyxchat.co.evil.example/",
            "https://203.0.113.9/",
        ).forEach { url ->
            val failure = refusal(release, url)
            assertTrue("$url: expected a refusal, got $failure", failure is UnpinnedHostException)
            assertFalse(failure!!.message.orEmpty().contains("evil"))
        }
    }

    @Test
    fun `should let a pinned host through the guard, up to the network`() {
        // No connection is possible from a unit test: the failure is not the guard's
        val failure = refusal(release, "https://mediator.nyxchat.co/health")

        assertFalse("the guard refused the mediator: $failure", failure is UnpinnedHostException)
    }

    @Test
    fun `should refuse in the guard itself, on any scheme`() {
        val guard = PinnedHostGuard(CertificatePins.pinnerFor(debug = false))
        val client = OkHttpClient.Builder().addInterceptor(guard).build()

        assertTrue(refusal(client, "http://example.org/") is UnpinnedHostException)
        assertTrue(refusal(client, "https://example.org/") is UnpinnedHostException)
    }

    @Test
    fun `should pin the release client to every mediator pin with no date filter`() {
        val pins = release.certificatePinner.findMatchingPins("mediator.nyxchat.co").map { it.toString() }.toSet()

        assertEquals(CertificatePins.MEDIATOR_CONFIG.allPins().toSet(), pins)
        assertEquals(4, pins.size)
    }

    @Test
    fun `should install the guard and no logging interceptor in a release client`() {
        assertTrue(release.interceptors.any { it is PinnedHostGuard })
        assertTrue("no LoggingInterceptor in release", release.interceptors.none { it is LoggingInterceptor })
        assertTrue(release.networkInterceptors.none { it is LoggingInterceptor })
    }

    @Test
    fun `should log only in a debug client, which also carries no guard so a local mediator can be dialled`() {
        assertTrue(debug.interceptors.any { it is LoggingInterceptor })
        assertTrue(debug.interceptors.none { it is PinnedHostGuard })
        assertNotNull(debug.certificatePinner)
    }
}
