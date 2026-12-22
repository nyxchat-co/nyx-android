package com.nyx.nyxchat.data.tor

import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.Request
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.PrintStream

/**
 * What the SOCKS login leaves in the logs: the session secret, the username and the isolation key
 * never reach Logcat or the console, on a login that is accepted and on one that is refused.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class TorSocksLoggingTest {

    @get:Rule
    val folder = TemporaryFolder()

    private val origin = MockWebServer()
    private val engine = FakeTorEngine()
    private val controller by lazy { torControllerOf(engine, TorDirectories.under(folder.root), OnionFixtures.hosts) }
    private val torHttp by lazy { TorHttp(controller, OnionFixtures.hosts) }
    private val servers = mutableListOf<FakeSocksServer>()
    private val console = ByteArrayOutputStream()
    private val realOut = System.out
    private val realErr = System.err

    @Before
    fun capture() {
        ShadowLog.clear()
        origin.start()
        System.setOut(PrintStream(console, true))
        System.setErr(PrintStream(console, true))
    }

    @After
    fun release() {
        System.setOut(realOut)
        System.setErr(realErr)
        servers.forEach { it.close() }
        origin.close()
    }

    private fun get(key: String) = runBlocking { torHttp.client(key) }.newCall(Request.Builder().url("http://${OnionFixtures.LIVE}/orgs").build()).execute().use { it.code }

    private fun assertNothingSecretWasWritten(secret: String, key: String) {
        val written = ShadowLog.getLogs().joinToString("\n") { "${it.tag} ${it.msg} ${it.throwable?.stackTraceToString().orEmpty()}" } + "\n" + console.toString(Charsets.UTF_8)
        assertFalse("the secret was written", written.contains(secret))
        assertFalse("the username was written", written.contains(nativeIsolationKey(key)))
        assertFalse("the isolation key was written", written.contains(key))
    }

    @Test
    fun `an accepted login writes nothing of the secret or the key`() {
        val key = "did:peer:2.Ez6LSwhistle"
        runBlocking { controller.start({ TorBridgeChoice() }) }
        val secret = engine.secret!!
        engine.portOf = { FakeSocksServer(origin.port, secret).also { servers += it }.port }
        origin.enqueue(MockResponse.Builder().body("ok").build())

        assertEquals(200, get(key))

        assertNothingSecretWasWritten(secret, key)
    }

    @Test
    fun `a refused login writes nothing of the secret or the key`() {
        val key = "did:peer:2.Ez6LSwhistle"
        runBlocking { controller.start({ TorBridgeChoice() }) }
        val secret = engine.secret!!
        engine.portOf = { FakeSocksServer(origin.port, "f".repeat(FakeTorEngine.SECRET_LENGTH)).also { servers += it }.port }

        val failure = assertThrows(IOException::class.java) { get(key) }

        assertFalse("the secret is in the failure", failure.stackTraceToString().contains(secret))
        assertNothingSecretWasWritten(secret, key)
    }

    @Test
    fun `a session that has ended gives no login and writes nothing`() {
        runBlocking { controller.start({ TorBridgeChoice() }) }
        val secret = engine.secret!!
        val port = runBlocking { controller.openPort("whistle-1") }
        runBlocking { controller.stop() }

        assertThrows(TorNotRunningException::class.java) { controller.socksLogin(port) }

        assertNothingSecretWasWritten(secret, "whistle-1")
    }
}
