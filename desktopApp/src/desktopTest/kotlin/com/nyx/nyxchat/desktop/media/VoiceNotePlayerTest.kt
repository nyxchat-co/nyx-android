package com.nyx.nyxchat.desktop.media

import com.nyx.nyxchat.data.attachments.media.DecodedVoice
import com.nyx.nyxchat.data.attachments.media.VoiceNoteDecoder
import org.mockito.kotlin.any
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import java.io.ByteArrayOutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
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
}
