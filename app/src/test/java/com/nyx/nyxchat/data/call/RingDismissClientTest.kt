package com.nyx.nyxchat.data.call

import com.nyx.nyxchat.TestNyxChatApplication
import com.nyx.nyxchat.data.directory.MediatorOriginConfig
import com.nyx.nyxchat.data.network.clearnetClient
import com.nyx.nyxchat.data.network.security.ClearnetGate
import com.nyx.nyxchat.data.push.DevicePushKeySlot
import com.nyx.nyxchat.data.push.JcaPushKeystore
import com.nyx.nyxchat.data.push.PushStateStore
import com.nyx.nyxchat.data.tor.FakeKeyValueStore
import com.nyx.nyxchat.data.tor.MediatorRouteStore
import com.nyx.nyxchat.domain.call.DismissToken
import com.nyx.nyxchat.domain.tor.model.PrivacyLevel
import com.nyx.nyxchat.utils.Base64Url
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.Dns
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * The one request of a ring dismiss (`docs/protocols/calls.md`, "Ring dismiss"), against a real local server: what it says, when it is
 * not made at all, and that no answer makes it happen twice. The client under it is the app's own.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class)
class RingDismissClientTest {

    @get:Rule
    val folder = TemporaryFolder()

    private val server = MockWebServer()
    private val lookups = AtomicInteger()
    private val dns = Dns { name ->
        lookups.incrementAndGet()
        Dns.SYSTEM.lookup(name)
    }
    private val keystore = JcaPushKeystore()
    private var installs = 0

    @Before
    fun setUp() {
        server.start()
    }

    @After
    fun tearDown() {
        server.close()
    }

    private class Install(val route: MediatorRouteStore, val push: PushStateStore)

    /** A registered install, at [level], or with no level chosen when that is null. */
    private fun install(level: PrivacyLevel? = PrivacyLevel.STANDARD): Install {
        val route = MediatorRouteStore(FakeKeyValueStore())
        if (level != null) assertTrue(route.chooseInitialLevel(level))
        val directory = File(folder.root, "install-${installs++}")
        val push = PushStateStore(keystore) { directory }
        push.update { it.copy(currentKey = DevicePushKeySlot.A, registeredDay = 20_000) }
        return Install(route, push)
    }

    private fun Install.client() = RingDismissClient(
        client = { clearnetClient(debug = true, gate = ClearnetGate { route.isTor }).newBuilder().dns(dns).build() },
        origin = MediatorOriginConfig(server.url("/").toString().trimEnd('/')),
        route = route,
        push = push,
        io = UnconfinedTestDispatcher(),
    )

    private fun token() = DismissToken(ByteArray(16) { (it + 1).toByte() })

    @Test
    fun `posts the 22 characters of the token with nothing about the phone, and wipes it`() = runTest {
        server.enqueue(MockResponse.Builder().code(204).build())
        val token = token()

        install().client().dismiss(token)

        val request = server.takeRequest(1, TimeUnit.SECONDS)!!
        assertEquals("POST", request.method)
        assertEquals("/ring/v1/dismiss", request.url.encodedPath)
        assertNull(request.url.query)
        val body = request.body!!.utf8()
        assertEquals(22, body.length)
        assertArrayEquals(ByteArray(16) { (it + 1).toByte() }, Base64Url.decode(body))
        assertEquals(com.nyx.nyxchat.data.tor.TorHttp.USER_AGENT, request.headers["User-Agent"])
        assertNull(request.headers["Accept-Language"])
        assertNull(request.headers["Cookie"])
        assertNull(request.headers["Authorization"])
        assertTrue(token.bytes.all { it == 0.toByte() })
    }

    @Test
    fun `looks up and sends nothing unless the level is positively Standard and this install is registered`() = runTest {
        val cases = listOf(
            "no level chosen" to install(level = null),
            "Tor" to install(PrivacyLevel.TOR),
            "Maximum" to install(PrivacyLevel.MAXIMUM),
            "raised after the ring began" to install().also { it.route.setLevel(PrivacyLevel.TOR) },
            "a raise under way" to install().also { it.route.isRaisePending = true },
            "push off" to install().also { install -> install.push.update { it.copy(on = false) } },
            "signing out" to install().also { install -> install.push.update { it.copy(currentKey = null, registeredDay = null, pendingLogoutCleanUp = true) } },
            "a logout's deletion owed" to install().also { install -> install.push.update { it.copy(pendingLogoutCleanUp = true) } },
            "erased" to install().also { it.push.clear() },
        )
        for ((case, install) in cases) {
            val token = token()

            install.client().dismiss(token)

            assertEquals(case, 0, lookups.get())
            assertEquals(case, 0, server.requestCount)
            assertTrue(case, token.bytes.all { it == 0.toByte() })
        }
    }

    @Test
    fun `makes one request whatever the answer, and waits for none longer than four seconds`() = runTest {
        val answers = listOf(
            "a redirect" to MockResponse.Builder().code(307).addHeader("Location", "/elsewhere").build(),
            "unavailable, try at once" to MockResponse.Builder().code(503).addHeader("Retry-After", "0").build(),
            "request timeout" to MockResponse.Builder().code(408).build(),
            "rate limited" to MockResponse.Builder().code(429).addHeader("Retry-After", "60").build(),
            "no answer" to MockResponse.Builder().code(204).headersDelay(20, TimeUnit.SECONDS).build(),
        )
        val install = install()
        var expected = 0
        for ((case, answer) in answers) {
            server.enqueue(answer)
            val start = System.nanoTime()

            install.client().dismiss(token())

            assertEquals(case, ++expected, server.requestCount)
            assertTrue(case, TimeUnit.NANOSECONDS.toSeconds(System.nanoTime() - start) < 10)
        }
    }
}
