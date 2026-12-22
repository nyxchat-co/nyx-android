package com.nyx.nyxchat.data.attachments.media.video

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.IOException

class VideoDecodeWireTest {
    private val config = DecodeConfig(
        sps = listOf(byteArrayOf(1, 2, 3)),
        pps = listOf(byteArrayOf(4, 5)),
        nalLengthSize = 4,
        codedWidth = 320,
        codedHeight = 240,
        maxEdge = 1_920,
        audio = AudioConfig(byteArrayOf(0x12, 0x10), 44_100, 2),
    )

    private fun commands(vararg command: DecodeCommand): ByteArrayInputStream = ByteArrayOutputStream().also { out -> command.forEach { VideoDecodeWire.writeCommand(out, it) } }.let { ByteArrayInputStream(it.toByteArray()) }

    @Test
    fun `should carry every command down the pipe`() {
        val input = commands(
            DecodeCommand.Open(config),
            DecodeCommand.Video(3, 1_000L, byteArrayOf(9, 9, 9)),
            DecodeCommand.Audio(3, 2_000L, byteArrayOf(7)),
            DecodeCommand.Reset(4),
            DecodeCommand.Drain(4),
        )

        val open = VideoDecodeWire.readCommand(input) as DecodeCommand.Open
        assertEquals(320, open.config.codedWidth)
        assertEquals(1_920, open.config.maxEdge)
        assertArrayEquals(byteArrayOf(1, 2, 3), open.config.sps.single())
        assertEquals(44_100, open.config.audio?.sampleRate)
        val video = VideoDecodeWire.readCommand(input) as DecodeCommand.Video
        assertEquals(3, video.epoch)
        assertEquals(1_000L, video.ptsUs)
        assertArrayEquals(byteArrayOf(9, 9, 9), video.avcc)
        assertArrayEquals(byteArrayOf(7), (VideoDecodeWire.readCommand(input) as DecodeCommand.Audio).aac)
        assertEquals(4, (VideoDecodeWire.readCommand(input) as DecodeCommand.Reset).epoch)
        assertEquals(4, (VideoDecodeWire.readCommand(input) as DecodeCommand.Drain).epoch)
        assertNull(VideoDecodeWire.readCommand(input))
    }

    @Test
    fun `should carry every output back`() {
        val out = ByteArrayOutputStream()
        VideoDecodeWire.writeOutput(out, DecodeOutput.Ready)
        VideoDecodeWire.writeOutput(out, DecodeOutput.Frame(2, 40_000L, 2, 1, ByteArray(8) { it.toByte() }))
        VideoDecodeWire.writeOutput(out, DecodeOutput.Pcm(2, 50_000L, byteArrayOf(1, 0, 2, 0)))
        VideoDecodeWire.writeOutput(out, DecodeOutput.Drained(2))
        VideoDecodeWire.writeOutput(out, DecodeOutput.Failed(DecodeFailure.DECODER))
        val input = ByteArrayInputStream(out.toByteArray())

        assertEquals(DecodeOutput.Ready, VideoDecodeWire.readOutput(input))
        val frame = VideoDecodeWire.readOutput(input) as DecodeOutput.Frame
        assertEquals(40_000L, frame.ptsUs)
        assertEquals(2 to 1, frame.width to frame.height)
        assertArrayEquals(ByteArray(8) { it.toByte() }, frame.bgra)
        assertArrayEquals(byteArrayOf(1, 0, 2, 0), (VideoDecodeWire.readOutput(input) as DecodeOutput.Pcm).samples)
        assertEquals(2, (VideoDecodeWire.readOutput(input) as DecodeOutput.Drained).epoch)
        assertEquals(DecodeFailure.DECODER, (VideoDecodeWire.readOutput(input) as DecodeOutput.Failed).reason)
        assertNull(VideoDecodeWire.readOutput(input))
    }

    @Test
    fun `should refuse a command that breaks a cap before it allocates for it`() {
        val tooBig = ByteArrayOutputStream().also {
            DataOutputStream(it).apply {
                writeByte(2)
                writeInt(1)
                writeLong(0)
                writeInt(Int.MAX_VALUE)
            }
        }
        val unknownTag = ByteArrayInputStream(byteArrayOf(99))
        val wideFrame = Mp4VideoReader.MAX_SIDE + 1

        assertThrows(IOException::class.java) { VideoDecodeWire.readCommand(ByteArrayInputStream(tooBig.toByteArray())) }
        assertThrows(IOException::class.java) { VideoDecodeWire.readCommand(unknownTag) }
        assertThrows(IOException::class.java) { VideoDecodeWire.readCommand(commands(DecodeCommand.Open(DecodeConfig(config.sps, config.pps, 4, wideFrame, 240, 1_920, null)))) }
        assertThrows(IOException::class.java) { VideoDecodeWire.readCommand(commands(DecodeCommand.Open(DecodeConfig(config.sps, config.pps, 3, 320, 240, 1_920, null)))) }
    }

    @Test
    fun `should refuse an output that breaks a cap or stops short`() {
        val huge = ByteArrayOutputStream().also {
            DataOutputStream(it).apply {
                writeByte(2)
                writeInt(1)
                writeLong(0)
                writeInt(100_000)
                writeInt(100_000)
            }
        }
        val odd = ByteArrayOutputStream().also {
            DataOutputStream(it).apply {
                writeByte(3)
                writeInt(1)
                writeLong(0)
                writeInt(3)
            }
        }
        val short = ByteArrayOutputStream().also { VideoDecodeWire.writeOutput(it, DecodeOutput.Frame(1, 0, 2, 2, ByteArray(16))) }.toByteArray().copyOf(20)

        assertThrows(IOException::class.java) { VideoDecodeWire.readOutput(ByteArrayInputStream(huge.toByteArray())) }
        assertThrows(IOException::class.java) { VideoDecodeWire.readOutput(ByteArrayInputStream(odd.toByteArray())) }
        assertThrows(IOException::class.java) { VideoDecodeWire.readOutput(ByteArrayInputStream(short)) }
    }
}
