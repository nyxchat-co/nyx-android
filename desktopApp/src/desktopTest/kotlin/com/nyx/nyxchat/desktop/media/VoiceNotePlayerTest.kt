package com.nyx.nyxchat.desktop.media

import com.nyx.nyxchat.data.attachments.media.DecodedVoice
import com.nyx.nyxchat.data.attachments.media.VoiceNoteDecoder
import org.mockito.kotlin.any
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import java.io.ByteArrayOutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import javax.sound.sampled.SourceDataLine
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class VoiceNotePlayerTest {
    private val samples = ShortArray(5_000) { (it - 2_500).toShort() }
    private val written = ByteArrayOutputStream()
    private val line = mock<SourceDataLine> {
        on { write(any(), any(), any()) } doAnswer {
            written.write(it.getArgument<ByteArray>(0), it.getArgument(1), it.getArgument(2))
            it.getArgument<Int>(2)
        }
        on { longFramePosition } doAnswer { written.size() / 2L }
    }
    private val decoder = VoiceNoteDecoder { DecodedVoice(16_000, samples) }

    @Test
    fun `it streams the whole note to the line in chunks and reports its end`() {
        val player = VoiceNotePlayer(decoder) { line }
        player.load(VoiceFixtures.resource("voice/android-voice-16k.m4a"))
        val ended = CountDownLatch(1)

        player.play { ended.countDown() }

        assertTrue(ended.await(10, TimeUnit.SECONDS))
        val expected = ByteArray(samples.size * 2) { if (it % 2 == 0) samples[it / 2].toByte() else (samples[it / 2].toInt() shr 8).toByte() }
        assertContentEquals(expected, written.toByteArray())
        assertEquals(312, player.durationMs)
        assertEquals(312, player.positionMs)
        verify(line).drain()
        player.close()
    }

    @Test
    fun `at twice the speed it writes half as much and its position is still that of the note`() {
        val player = VoiceNotePlayer(decoder) { line }
        player.speed = 2f
        player.load(VoiceFixtures.resource("voice/android-voice-16k.m4a"))
        val ended = CountDownLatch(1)

        player.play { ended.countDown() }

        assertTrue(ended.await(10, TimeUnit.SECONDS))
        assertTrue(written.size() / 2 in 2_000..3_300, "${written.size() / 2} samples")
        assertEquals(312, player.positionMs)
        player.close()
    }

    @Test
    fun `a speed picked while it plays goes on from the same place`() {
        val room = CountDownLatch(1)
        whenever(line.write(any(), any(), any())) doAnswer {
            if (written.size() >= 2_048 * 2) room.await(10, TimeUnit.SECONDS)
            written.write(it.getArgument<ByteArray>(0), it.getArgument(1), it.getArgument(2))
            it.getArgument<Int>(2)
        }
        whenever(line.close()) doAnswer { room.countDown() }
        val player = VoiceNotePlayer(decoder) { line }
        player.load(VoiceFixtures.resource("voice/android-voice-16k.m4a"))
        val ended = CountDownLatch(1)
        player.play { ended.countDown() }
        while (written.size() < 2_048 * 2) Thread.sleep(1)
        assertEquals(128, player.positionMs)

        player.speed = 1.5f

        assertTrue(player.positionMs in 128..312, "${player.positionMs} ms")
        assertTrue(ended.await(10, TimeUnit.SECONDS))
        assertEquals(312, player.positionMs)
        player.close()
    }

    @Test
    fun `a speed picked in the last moment neither ends the note twice nor starts it again`() {
        val draining = CountDownLatch(1)
        val closed = CountDownLatch(1)
        whenever(line.drain()) doAnswer {
            draining.countDown()
            closed.await(10, TimeUnit.SECONDS)
            Unit
        }
        whenever(line.close()) doAnswer { closed.countDown() }
        val player = VoiceNotePlayer(decoder) { line }
        player.load(VoiceFixtures.resource("voice/android-voice-16k.m4a"))
        val ends = AtomicInteger()
        val ended = CountDownLatch(1)
        player.play {
            ends.incrementAndGet()
            ended.countDown()
        }
        assertTrue(draining.await(10, TimeUnit.SECONDS))

        player.speed = 2f

        assertTrue(ended.await(10, TimeUnit.SECONDS))
        player.close()
        assertEquals(1, ends.get())
        assertEquals(samples.size * 2, written.size())
    }
}
