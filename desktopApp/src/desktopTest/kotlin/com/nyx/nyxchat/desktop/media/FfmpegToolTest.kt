package com.nyx.nyxchat.desktop.media

import com.nyx.nyxchat.data.attachments.media.FfmpegTool
import com.nyx.nyxchat.data.attachments.media.FfmpegUnavailableException
import org.junit.Assume.assumeFalse
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import java.io.File
import java.security.MessageDigest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class FfmpegToolTest {
    @get:Rule
    val folder = TemporaryFolder()

    @Test
    fun `pins are read from a sha256sum listing`() {
        val pins = FfmpegTool.parsePins(
            """
            # the build of 2026-12
            ${"a".repeat(64)}  ffmpeg
            ${"b".repeat(64)} *libavcodec.dylib

            """.trimIndent(),
        )

        assertEquals(mapOf("ffmpeg" to "a".repeat(64), "libavcodec.dylib" to "b".repeat(64)), pins)
    }

    @Test
    fun `it does not start without a pin for its executable`() {
        assertFailsWith<FfmpegUnavailableException> { FfmpegTool(folder.root, emptyMap()).start(emptyList()) }
    }

    @Test
    fun `it does not start when a pinned file differs`() {
        assumeFalse(isWindows())
        val tool = script("echo hi")
        val pins = pinsOf(tool).toMutableMap().apply { put("libavcodec.so", "0".repeat(64)) }
        File(folder.root, "libavcodec.so").writeText("a library")

        assertFailsWith<FfmpegUnavailableException> { FfmpegTool(folder.root, pins).start(emptyList()) }
    }

    @Test
    fun `it does not start when the executable changed after it was pinned`() {
        assumeFalse(isWindows())
        val tool = script("echo hi")
        val pins = pinsOf(tool)
        tool.writeText("#!/bin/sh\necho changed\n")

        assertFailsWith<FfmpegUnavailableException> { FfmpegTool(folder.root, pins).start(emptyList()) }
    }

    @Test
    fun `a pinned executable runs with the given arguments and an empty environment`() {
        assumeFalse(isWindows())
        val tool = script("echo \"\$1 \$2\"; echo \"home=\${HOME:-none}\"")

        val process = FfmpegTool(folder.root, pinsOf(tool)).start(listOf("a", "b"))

        assertEquals("a b\nhome=none\n", process.inputStream.readBytes().decodeToString())
    }

    private fun script(body: String): File = File(folder.root, "ffmpeg").apply {
        writeText("#!/bin/sh\n$body\n")
        setExecutable(true)
    }

    private fun pinsOf(file: File): Map<String, String> =
        mapOf(file.name to MessageDigest.getInstance("SHA-256").digest(file.readBytes()).joinToString("") { "%02x".format(it) })

    private fun isWindows() = System.getProperty("os.name").startsWith("Windows")
}
