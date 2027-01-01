package com.nyx.nyxchat.desktop.media

import com.nyx.nyxchat.data.attachments.media.DecodedVoice
import com.nyx.nyxchat.data.attachments.media.Mp4VoiceReader
import com.nyx.nyxchat.data.attachments.media.VoiceNoteDecoder
import java.io.Closeable
import java.nio.ByteBuffer
import java.nio.ByteOrder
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

    /** How fast the note plays, its voice as high as ever; positions stay those of the note. */
    var speed = 1f
        set(value) {
            if (value == field) return
            val wasRunning = running
            pause()
            field = value
            if (wasRunning) resume()
        }

    val durationMs: Long get() = voice?.let { it.samples.size * MILLIS_PER_SECOND / it.sampleRate } ?: 0

    val positionMs: Long
        get() {
            val loaded = voice ?: return 0
            val at = if (running) played(loaded, checkNotNull(line)) else cursor
            return at * MILLIS_PER_SECOND / loaded.sampleRate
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
        resume()
    }

    /** Plays from the position on; at the end of the note that is its end. */
    private fun resume() {
        val loaded = checkNotNull(voice)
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

    private fun played(loaded: DecodedVoice, output: SourceDataLine): Int =
        min(origin + ((output.longFramePosition - lineBase) * speed.toDouble()).toInt(), loaded.samples.size)

    private fun stream(loaded: DecodedVoice, output: SourceDataLine) {
        for (samples in pieces(loaded)) {
            if (!running) break
            val chunk = ByteArray(samples.size * Short.SIZE_BYTES)
            ByteBuffer.wrap(chunk).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().put(samples)
            output.write(chunk, 0, chunk.size)
        }
        if (running) {
            output.drain()
            // Closing the line ends the wait too, and then the note goes on elsewhere or stays paused
            if (!running) return
            running = false
            cursor = loaded.samples.size
            onEnded()
        }
    }

    private fun pieces(loaded: DecodedVoice): Sequence<ShortArray> =
        if (speed == 1f) {
            (origin until loaded.samples.size step CHUNK_SAMPLES).asSequence().map { loaded.samples.copyOfRange(it, min(it + CHUNK_SAMPLES, loaded.samples.size)) }
        } else {
            fasterSpeech(loaded.samples, loaded.sampleRate, origin, speed)
        }

    /** Stops where it is, closing the line so a write that waits for room returns; [play] goes on from there. */
    fun pause() {
        val output = line
        if (!running || output == null) return
        val played = played(checkNotNull(voice), output)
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
        if (wasRunning) resume()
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
