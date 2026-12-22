package com.nyx.nyxchat.desktop.network

import com.nyx.nyxchat.data.tor.BridgeTransportException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import java.io.File
import java.net.InetAddress
import java.net.Socket
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.test.fail

class ProcessBridgeTransportsTest {
    private val natives = NaviaNatives()

    @Test
    fun `a transport listens on loopback and stopAll ends the child`() = runBlocking {
        val transports = ProcessBridgeTransports(natives, Dispatchers.IO)
        try {
            val port = transports.start("snowflake")

            Socket(InetAddress.getLoopbackAddress(), port).use { assertTrue(it.isConnected) }
            assertEquals(port, transports.start("snowflake"))
        } finally {
            transports.stopAll()
        }
        assertTrue(childrenOfThisProcess().isEmpty())
    }

    @Test
    fun `an unknown transport is refused before a process starts`() {
        val transports = ProcessBridgeTransports(natives, Dispatchers.IO)

        val refused = runCatching { runBlocking { transports.start("obfs4") } }.exceptionOrNull()

        assertTrue(refused is BridgeTransportException)
        assertTrue(childrenOfThisProcess().isEmpty())
    }

    @Test
    fun `a missing binary reads as a library that is not there`() {
        val transports = ProcessBridgeTransports(File("/nonexistent/nyx-pt"), Dispatchers.IO, 1_000)

        val refused = runCatching { runBlocking { transports.start("snowflake") } }.exceptionOrNull()

        assertTrue(refused is BridgeTransportException)
    }

    @Test
    fun `nyx-pt exits when the app that started it ends without cleaning up`() {
        val java = File(System.getProperty("java.home"), "bin/java").path
        val helper = ProcessBuilder(java, "-Djna.library.path=${natives.directory.path}", "-cp", System.getProperty("java.class.path"), "com.nyx.nyxchat.desktop.network.PtHelperKt")
            .redirectError(ProcessBuilder.Redirect.DISCARD)
            .start()
        val pid = helper.inputStream.bufferedReader().readLine()?.toLong() ?: fail("The helper did not name the child")
        helper.waitFor(30, TimeUnit.SECONDS)

        val child = ProcessHandle.of(pid)
        val gone = child.map { handle -> handle.onExit().get(10, TimeUnit.SECONDS).let { !it.isAlive } }.orElse(true)
        assertTrue(gone)
        assertFalse(ProcessHandle.of(pid).map(ProcessHandle::isAlive).orElse(false))
    }

    private fun childrenOfThisProcess() = ProcessHandle.current().children().filter { it.info().command().map { c -> c.endsWith("nyx-pt") }.orElse(false) }.toList()
}
