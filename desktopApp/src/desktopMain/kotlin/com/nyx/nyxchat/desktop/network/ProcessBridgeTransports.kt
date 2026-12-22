package com.nyx.nyxchat.desktop.network

import com.nyx.nyxchat.data.tor.BridgeTransportException
import com.nyx.nyxchat.data.tor.BridgeTransports
import com.nyx.nyxchat.data.tor.TorBridgePlan
import com.nyx.nyxchat.di.IoDispatcher
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/**
 * [BridgeTransports] over `nyx-pt`, the Snowflake and webtunnel clients as a child process: a Go runtime inside the JVM
 * fights over signal handlers. The child prints one JSON line with the two loopback SOCKS5 ports and then runs until its
 * stdin closes, which is what the end of this process does too, so it never outlives the app. It logs nothing and its
 * environment is empty.
 */
@Singleton
class ProcessBridgeTransports internal constructor(
    private val binary: File,
    private val io: CoroutineDispatcher,
    private val startTimeoutMs: Long,
) : BridgeTransports {
    @Inject
    constructor(natives: NaviaNatives, @IoDispatcher io: CoroutineDispatcher) : this(natives.ptBinary, io, START_TIMEOUT_MS)

    private val lock = Mutex()
    private var child: Child? = null

    private class Child(val process: Process, val ports: Map<String, Int>, val hook: Thread)

    override suspend fun start(transport: String): Int = withContext(io) {
        if (transport != TorBridgePlan.SNOWFLAKE && transport != TorBridgePlan.WEBTUNNEL) throw BridgeTransportException(CODE_UNSUPPORTED)
        lock.withLock {
            val running = child?.takeIf { it.process.isAlive } ?: launch().also { child = it }
            running.ports[transport] ?: throw BridgeTransportException(CODE_START_FAILED)
        }
    }

    override suspend fun stopAll() = withContext(io) {
        lock.withLock {
            val running = child ?: return@withContext
            child = null
            running.stop()
        }
    }

    private fun launch(): Child {
        val builder = ProcessBuilder(binary.path)
        builder.environment().clear()
        builder.redirectError(ProcessBuilder.Redirect.DISCARD)
        val process = try {
            builder.start()
        } catch (e: IOException) {
            throw BridgeTransportException(CODE_LIBRARY)
        }
        val watchdog = CoroutineScope(SupervisorJob() + io).launch {
            delay(startTimeoutMs)
            process.destroyForcibly()
        }
        val line = try {
            process.inputStream.bufferedReader().readLine()
        } catch (e: IOException) {
            null
        } finally {
            watchdog.cancel()
        }
        val ports = line?.let(::parsePorts)
        if (ports == null) {
            process.destroyForcibly()
            throw BridgeTransportException(errorCode(line))
        }
        val hook = Thread { process.destroyForcibly() }
        Runtime.getRuntime().addShutdownHook(hook)
        return Child(process, ports, hook)
    }

    private fun Child.stop() {
        runCatching { Runtime.getRuntime().removeShutdownHook(hook) }
        runCatching { process.outputStream.close() }
        if (!process.waitFor(STOP_WAIT_MS, TimeUnit.MILLISECONDS)) process.destroyForcibly()
    }

    private fun parsePorts(line: String): Map<String, Int>? {
        val json = runCatching { JSONObject(line) }.getOrNull() ?: return null
        if (json.has("error")) return null
        return listOf(TorBridgePlan.SNOWFLAKE, TorBridgePlan.WEBTUNNEL)
            .associateWith { json.optInt(it, 0) }
            .filterValues { it in 1..65535 }
            .takeIf { it.isNotEmpty() }
    }

    private fun errorCode(line: String?): String =
        line?.let { runCatching { JSONObject(it).optString("error") }.getOrNull() }?.takeIf { it.isNotEmpty() } ?: CODE_START_FAILED

    private companion object {
        const val START_TIMEOUT_MS = 30_000L
        const val STOP_WAIT_MS = 5_000L
        const val CODE_UNSUPPORTED = "unsupported_transport"
        const val CODE_START_FAILED = "pt_start_failed"
        const val CODE_LIBRARY = "library_unavailable"
    }
}
