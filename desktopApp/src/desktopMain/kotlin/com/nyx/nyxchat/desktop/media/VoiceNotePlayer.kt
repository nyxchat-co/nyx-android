package com.nyx.nyxchat.desktop.media

import com.nyx.nyxchat.data.attachments.media.DecodedVoice
import com.nyx.nyxchat.data.attachments.media.Mp4VoiceReader
import com.nyx.nyxchat.data.attachments.media.VoiceNoteDecoder
import java.io.Closeable
import javax.sound.sampled.AudioFormat
import javax.sound.sampled.AudioSystem
import javax.sound.sampled.SourceDataLine
import kotlin.math.min

/**
 * Plays a voice note: [load] decodes the `audio/mp4` once and [play] writes the PCM to the output line in chunks of
 * [CHUNK_SAMPLES] from a thread of its own, so the line's own buffer is all that is ever copied. [openLine] opens the
 * line for a sample rate; Java Sound's default output outside tests.
 */
class VoiceNotePlayer(
    private val decoder: VoiceNoteDecoder,
    private val openLine: (Int) -> SourceDataLine = ::defaultLine,
) : Closeable {
    private var voice: DecodedVoice? = null
    private var line: SourceDataLine? = null
    private var thread: Thread? = null
    private var origin = 0
    private var lineBase = 0L
    private var onEnded: () -> Unit = {}

    @Volatile private var running = false

    @Volatile private var cursor = 0

    val durationMs: Long get() = voice?.let { it.samples.size * MILLIS_PER_SECOND / it.sampleRate } ?: 0

    val positionMs: Long
        get() {
            val loaded = voice ?: return 0
            val played = if (running) origin + (checkNotNull(line).longFramePosition - lineBase).toInt() else cursor
            return min(played, loaded.samples.size) * MILLIS_PER_SECOND / loaded.sampleRate
        }

    /** Decodes [file], the voice note's `audio/mp4`, and stops what played before it. */
    fun load(file: ByteArray) {
        pause()
        voice = decoder.decode(Mp4VoiceReader.read(file))
        cursor = 0
    }

    /** Plays from the position on; [ended] runs once the note has played to its end. A note that has ended starts again from its beginning. */
    fun play(ended: () -> Unit = {}) {
        val loaded = checkNotNull(voice) { "No voice note loaded" }
        if (running) return
        onEnded = ended
        if (cursor >= loaded.samples.size) cursor = 0
        val output = line ?: openLine(loaded.sampleRate).also { line = it }
        origin = cursor
        lineBase = output.longFramePosition
        running = true
        output.start()
        thread = Thread({ stream(loaded, output) }, "voice-note-player").apply {
            isDaemon = true
            start()
        }
    }

    private fun stream(loaded: DecodedVoice, output: SourceDataLine) {
        val chunk = ByteArray(CHUNK_SAMPLES * Short.SIZE_BYTES)
        var next = origin
        while (running && next < loaded.samples.size) {
            val count = min(CHUNK_SAMPLES, loaded.samples.size - next)
            for (i in 0 until count) {
                val sample = loaded.samples[next + i].toInt()
                chunk[i * 2] = sample.toByte()
                chunk[i * 2 + 1] = (sample shr 8).toByte()
            }
            output.write(chunk, 0, count * Short.SIZE_BYTES)
            next += count
        }
        if (running) {
            output.drain()
            running = false
            cursor = loaded.samples.size
            onEnded()
        }
    }

    /** Stops where it is, closing the line so a write that waits for room returns; [play] goes on from there. */
    fun pause() {
        val output = line
        if (!running || output == null) return
        val played = origin + (output.longFramePosition - lineBase).toInt()
        running = false
        output.close()
        line = null
        thread?.join()
        cursor = played
    }

    /** Moves the position to [positionMs] and goes on playing if it was playing. */
    fun seekTo(positionMs: Long) {
        val loaded = voice ?: return
        val wasRunning = running
        pause()
        cursor = (positionMs.coerceIn(0, durationMs) * loaded.sampleRate / MILLIS_PER_SECOND).toInt()
        if (wasRunning) play(onEnded)
    }

    override fun close() {
        pause()
        line?.close()
        line = null
    }

    private companion object {
        const val CHUNK_SAMPLES = 2_048
        const val MILLIS_PER_SECOND = 1_000L

        fun defaultLine(sampleRate: Int): SourceDataLine {
            val format = AudioFormat(sampleRate.toFloat(), Short.SIZE_BITS, 1, true, false)
            return AudioSystem.getSourceDataLine(format).also { it.open(format, sampleRate) }
        }
    }
}
