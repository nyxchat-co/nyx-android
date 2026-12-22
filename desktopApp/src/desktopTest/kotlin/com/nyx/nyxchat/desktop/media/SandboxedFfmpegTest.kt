package com.nyx.nyxchat.desktop.media

import com.nyx.nyxchat.data.attachments.decode.DecodeChildLauncher
import com.nyx.nyxchat.data.attachments.decode.DecodeChildLauncher.Tier
import com.nyx.nyxchat.data.attachments.media.FfmpegTool
import com.nyx.nyxchat.data.attachments.media.FfmpegVoiceNoteDecoder
import com.nyx.nyxchat.data.attachments.media.Mp4VoiceReader
import org.junit.After
import org.junit.Assume.assumeNotNull
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketTimeoutException
import java.nio.file.Files
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/** The real LGPL FFmpeg of `NYX_FFMPEG_DIR` on Linux, run inside the isolation of the decode child. */
class SandboxedFfmpegTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val directory = System.getenv("NYX_FFMPEG_DIR")?.let(::File)
    private val canary = Files.createTempFile(File(System.getProperty("user.home")).toPath(), "nyx-canary", ".aac").toFile()
    private lateinit var launcher: DecodeChildLauncher

    @Before
    fun setUp() {
        assumeTrue(System.getProperty("os.name").startsWith("Linux"))
        assumeNotNull(directory)
        canary.writeBytes(VoiceFixtures.resource("voice/tone-16k.aac"))
        launcher = DecodeChildLauncher(folder.newFolder("decode"))
    }

    @After
    fun cleanUp() {
        canary.delete()
    }

    private fun tool(isolated: Boolean): FfmpegTool {
        val pins = directory!!.listFiles().orEmpty().filter { it.isFile }.associate { it.name to MessageDigest.getInstance("SHA-256").digest(it.readBytes()).joinToString("") { byte -> "%02x".format(byte) } }
        return if (isolated) FfmpegTool(directory, pins, launcher::isolate) else FfmpegTool(directory, pins)
    }

    private fun exitOf(tool: FfmpegTool, input: String): Int {
        val process = tool.start(listOf("-nostdin", "-hide_banner", "-loglevel", "quiet", "-i", input, "-f", "s16le", "pipe:1"))
        try {
            process.outputStream.close()
            process.inputStream.readAllBytes()
            assertTrue(process.waitFor(WAIT_SECONDS, TimeUnit.SECONDS))
            return process.exitValue()
        } finally {
            process.destroyForcibly()
        }
    }

    @Test
    fun `a note of an Android phone decodes in the sandbox`() {
        assumeTrue(launcher.tier in ISOLATING)

        val decoded = FfmpegVoiceNoteDecoder(tool(isolated = true)).decode(Mp4VoiceReader.read(VoiceFixtures.resource("voice/android-voice-16k.m4a")))

        assertEquals(16_000, decoded.sampleRate)
        assertTrue(abs(decoded.samples.size - 2 * 16_000) < 2_500, "${decoded.samples.size} samples")
    }

    @Test
    fun `FFmpeg in the sandbox cannot open a file of the home folder`() {
        assumeTrue(launcher.tier in setOf(Tier.BWRAP))
        assertEquals(0, exitOf(tool(isolated = false), canary.path), "the control")

        assertNotEquals(0, exitOf(tool(isolated = true), canary.path))
    }

    @Test
    fun `FFmpeg in the sandbox reaches no listener`() {
        assumeTrue(launcher.tier in ISOLATING)
        ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { listener ->
            listener.soTimeout = CONNECT_WAIT_MS
            val address = "tcp://127.0.0.1:${listener.localPort}"
            val control = Thread { exitOf(tool(isolated = false), address) }.apply { isDaemon = true }
            control.start()
            val reached = try {
                listener.accept().close()
                true
            } catch (e: SocketTimeoutException) {
                false
            }
            assumeTrue("The control FFmpeg did not connect, so it has no tcp protocol", reached)
            control.join()

            val sandboxed = Thread { exitOf(tool(isolated = true), address) }.apply { isDaemon = true }
            sandboxed.start()
            try {
                listener.accept().close()
                error("The sandboxed FFmpeg connected")
            } catch (e: SocketTimeoutException) {
                sandboxed.join()
            }
        }
    }

    private companion object {
        const val WAIT_SECONDS = 30L
        const val CONNECT_WAIT_MS = 8_000
        val ISOLATING = setOf(Tier.BWRAP)
    }
}
