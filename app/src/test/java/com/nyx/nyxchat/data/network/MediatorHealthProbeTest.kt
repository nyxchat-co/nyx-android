package com.nyx.nyxchat.data.network

import com.nyx.nyxchat.data.directory.MediatorOriginConfig
import com.nyx.nyxchat.data.tor.routeStore
import com.nyx.nyxchat.domain.tor.model.PrivacyLevel
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * The connectivity probe asks the mediator and nobody else: `GET /health` at the mediator origin,
 * over the app's client, with no redirect followed and only a 200 counting.
 */
class MediatorHealthProbeTest {

    private lateinit var server: MockWebServer
    private lateinit var origin: String

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        origin = server.url("/").toString().trimEnd('/')
    }

    @After
    fun tearDown() {
        server.close()
    }

    private fun probe(origin: String? = this.origin) = MediatorHealthProbe(dagger.Lazy { OkHttpClient() }, MediatorOriginConfig(origin), routeStore())

    @Test
    fun `should probe the health path of the mediator origin`() {
        assertEquals("https://mediator.nyxchat.co/health", probe("https://mediator.nyxchat.co").url().toString())
        assertEquals("mediator.nyxchat.co", probe("https://mediator.nyxchat.co").url()?.host)
    }

    @Test
    fun `should drop any path of the origin, so the probe always lands on health`() {
        assertEquals("https://mediator.nyxchat.co/health", probe("https://mediator.nyxchat.co/ws/").url().toString())
    }

    @Test
    fun `should have no target when the build resolved no mediator origin`() {
        assertNull(probe(null).url())
        assertFalse(probe(null).isReachable(1_000))
    }

    @Test
    fun `should be reachable when the mediator answers 200 on health`() {
        server.enqueue(MockResponse.Builder().code(200).build())

        assertTrue(probe().isReachable(2_000))
        val recorded = server.takeRequest(5, TimeUnit.SECONDS)
        assertEquals("/health", recorded?.url?.encodedPath)
        assertEquals("GET", recorded?.method)
    }

    @Test
    fun `should not be reachable on a server error`() {
        server.enqueue(MockResponse.Builder().code(503).build())

        assertFalse(probe().isReachable(2_000))
    }

    @Test
    fun `should not follow a redirect to another host`() {
        server.enqueue(MockResponse.Builder().code(302).addHeader("Location", "http://www.google.com/generate_204").build())

        assertFalse(probe().isReachable(2_000))
        assertEquals("only the mediator was asked", 1, server.requestCount)
    }

    @Test
    fun `should not be reachable when nothing listens`() {
        val closed = origin
        server.close()

        assertFalse(probe(closed).isReachable(1_000))
    }

    @Test
    fun `with all chats through Tor the probe answers reachable without any request`() {
        val probe = MediatorHealthProbe(dagger.Lazy { OkHttpClient() }, MediatorOriginConfig(origin), routeStore(torForAll = true))

        assertTrue(probe.isReachable(2_000))

        assertEquals("not a byte went to the mediator's clearnet host", 0, server.requestCount)
    }

    @Test
    fun `the probe goes back to asking the mediator when Tor is turned off`() {
        server.enqueue(MockResponse.Builder().code(503).build())
        val store = routeStore(torForAll = true)
        val probe = MediatorHealthProbe(dagger.Lazy { OkHttpClient() }, MediatorOriginConfig(origin), store)
        assertTrue(probe.isReachable(2_000))

        store.setLevel(PrivacyLevel.STANDARD)

        assertFalse(probe.isReachable(2_000))
        assertEquals(1, server.requestCount)
    }

    @Test
    fun `should name no third party host in the connectivity check`() {
        val source = File("src/main/java/com/nyx/nyxchat/data/repository/NetworkConnectivityRepositoryImpl.kt").readText()
        listOf("google.com", "gstatic", "generate_204", "HttpURLConnection").forEach { name ->
            assertFalse("$name is not a probe target", source.contains(name))
        }
        assertTrue(source.contains("mediatorProbe.isReachable"))
    }
}
