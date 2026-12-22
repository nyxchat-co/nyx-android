package com.nyx.nyxchat.desktop.media

import com.nyx.nyxchat.data.attachments.media.Mp4VoiceReader
import org.junit.Assume.assumeFalse
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class ChildVoiceNoteDecoderTest {
    private val track = Mp4VoiceReader.read(VoiceFixtures.resource("voice/android-voice-16k.m4a"))

    private fun reply(sampleRate: Int, samples: ShortArray?) = ByteArrayInputStream(ByteArrayOutputStream().also { VoiceDecodeWire.writeReply(it, sampleRate, samples) }.toByteArray())

    @Test
    fun `a request comes out of the pipe as the track that went in`() {
        val sent = ByteArrayOutputStream().also { VoiceDecodeWire.writeRequest(it, track) }.toByteArray()

        val received = assertNotNull(VoiceDecodeWire.readRequest(ByteArrayInputStream(sent)))

        assertEquals(track.sampleRate, received.sampleRate)
        assertContentEquals(track.config, received.config)
        assertEquals(track.frames.size, received.frames.size)
        assertContentEquals(track.frames.last(), received.frames.last())
    }

    @Test
    fun `a request that is short or has no magic is no track`() {
        val sent = ByteArrayOutputStream().also { VoiceDecodeWire.writeRequest(it, track) }.toByteArray()

        assertEquals(null, VoiceDecodeWire.readRequest(ByteArrayInputStream(sent.copyOf(sent.size / 2))))
        assertEquals(null, VoiceDecodeWire.readRequest(ByteArrayInputStream(ByteArray(64))))
    }

    @Test
    fun `a reply is checked against the rate and the capacity of the request`() {
        val samples = ShortArray(20_000) { it.toShort() }

        assertContentEquals(samples, VoiceDecodeWire.readReply(reply(16_000, samples), 16_000, 20_000))
        assertFailsWith<IOException> { VoiceDecodeWire.readReply(reply(16_000, samples), 16_000, 19_999) }
        assertFailsWith<IOException> { VoiceDecodeWire.readReply(reply(48_000, samples), 16_000, 20_000) }
        assertFailsWith<IOException> { VoiceDecodeWire.readReply(reply(0, null), 16_000, 20_000) }
        assertFailsWith<IOException> { VoiceDecodeWire.readReply(ByteArrayInputStream(ByteArray(8)), 16_000, 20_000) }
    }

    @Test
    fun `a child that does not answer in time fails the decode and is killed`() {
        assumeFalse(System.getProperty("os.name").startsWith("Windows"))
        lateinit var child: Process

        assertFailsWith<IOException> { ChildVoiceNoteDecoder({ ProcessBuilder("sleep", "30").start().also { child = it } }, timeoutMillis = 300).decode(track) }

        assertTrue(child.waitFor(5, java.util.concurrent.TimeUnit.SECONDS))
        assertFalse(child.isAlive)
    }
}
