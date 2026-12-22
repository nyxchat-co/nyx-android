package com.nyx.nyxchat.desktop.media

import com.nyx.nyxchat.data.attachments.media.DesktopVoiceEncoder
import com.nyx.nyxchat.data.attachments.media.EncodedAudioSink
import com.nyx.nyxchat.data.attachments.media.FfmpegTool
import org.junit.Assume.assumeFalse
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.security.MessageDigest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class DesktopVoiceEncoderTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val tools by lazy { folder.newFolder("tools") }

    private val adts = VoiceFixtures.resource("voice/tone-16k.aac")

    @Test
    fun `it hands the sink the configuration once and then every access unit at 64 ms steps`() {
        val tool = fakeFfmpeg("cat > ${pcmFile().path}; cat ${aacFile().path}")
        val sink = RecordingSink()
        val encoder = DesktopVoiceEncoder(tool)

        encoder.start(16_000)
        val samples = ShortArray(1_600) { it.toShort() }
        encoder.encode(samples, samples.size, 5_000_000, sink)
        encoder.finish(5_100_000, sink)
        encoder.release()

        assertContentEquals(byteArrayOf(0x14, 0x08), sink.config)
        assertEquals(VoiceFixtures.accessUnits(adts), sink.frames)
        assertEquals(List(sink.frames.size) { 5_000_000L + it * 64_000L }, sink.times)
        assertEquals(1, sink.configCalls)
        assertEquals(listOf<Byte>(0, 0, 1, 0, 2, 0), pcmFile().readBytes().take(6))
        assertEquals(3_200, pcmFile().length())
    }

    @Test
    fun `it fails when the encoder prints something that is not AAC`() {
        val tool = fakeFfmpeg("cat > /dev/null; echo not-aac-at-all")
        val encoder = DesktopVoiceEncoder(tool)
        encoder.start(16_000)

        assertFailsWith<IOException> { encoder.finish(0, RecordingSink()) }
        encoder.release()
    }

    @Test
    fun `release stops a process that never ends`() {
        val tool = fakeFfmpeg("sleep 600")
        val encoder = DesktopVoiceEncoder(tool)
        encoder.start(16_000)

        encoder.release()
        encoder.release()
    }

    private fun fakeFfmpeg(body: String): FfmpegTool {
        assumeFalse(System.getProperty("os.name").startsWith("Windows"))
        val script = File(tools, "ffmpeg").apply {
            writeText("#!/bin/sh\n$body\n")
            setExecutable(true)
        }
        return FfmpegTool(tools, mapOf(script.name to MessageDigest.getInstance("SHA-256").digest(script.readBytes()).joinToString("") { "%02x".format(it) }))
    }

    private fun aacFile(): File = File(folder.root, "tone.aac").also { if (!it.exists()) it.writeBytes(adts) }

    private fun pcmFile(): File = File(folder.root, "pcm.raw")

    private class RecordingSink : EncodedAudioSink {
        var config: ByteArray? = null
        var configCalls = 0
        val frames = mutableListOf<List<Byte>>()
        val times = mutableListOf<Long>()

        override fun onConfig(config: ByteArray) {
            check(frames.isEmpty()) { "A configuration after a frame" }
            this.config = config
            configCalls++
        }

        override fun onFrame(frame: ByteBuffer, presentationTimeUs: Long) {
            frames += ByteArray(frame.remaining()).also { frame.get(it) }.toList()
            times += presentationTimeUs
        }
    }
}
