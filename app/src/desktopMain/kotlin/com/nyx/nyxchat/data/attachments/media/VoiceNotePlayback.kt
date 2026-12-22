package com.nyx.nyxchat.data.attachments.media

import com.nyx.nyxchat.domain.attachment.model.VoiceRecordingLimits
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.TimeUnit

/** A voice note as mono 16-bit PCM at [sampleRate]. */
class DecodedVoice(val sampleRate: Int, val samples: ShortArray)

/** Decodes the AAC of a [VoiceTrack] to PCM, without writing an audio file. */
fun interface VoiceNoteDecoder {
    /** The note as PCM at the track's rate; a rate no recording is made at, a track of more than one channel, or a note of no frames or too many, is an [IOException]. */
    fun decode(track: VoiceTrack): DecodedVoice

    companion object {
        const val SAMPLES_PER_FRAME = 1_024
        val RECORDED_SAMPLE_RATES = setOf(16_000, 44_100, 48_000)

        /** The encoder's priming and the last partial frame, which the longest recording can run over its limit by. */
        private const val SLACK_SAMPLES = 4 * SAMPLES_PER_FRAME

        /**
         * How many samples [track] may decode to: the 1024 an AAC frame holds for each frame of it, and never more than the longest
         * recording the app makes at its rate. Only the mono tracks at the sample rates a recording is made at are accepted.
         */
        fun maxSamples(track: VoiceTrack): Int {
            if (track.sampleRate !in RECORDED_SAMPLE_RATES) throw IOException("The sample rate is not one a recording is made at")
            if (track.channels != 1) throw IOException("The voice note is not mono")
            val byFrames = track.frames.size.toLong() * SAMPLES_PER_FRAME
            val byLimit = VoiceRecordingLimits.MAX_DURATION_MS * track.sampleRate / MILLIS_PER_SECOND + SLACK_SAMPLES
            val samples = minOf(byFrames, byLimit)
            if (samples < 1) throw IOException("The voice note has no frames")
            return samples.toInt()
        }

        private const val MILLIS_PER_SECOND = 1_000L
    }
}

/** [VoiceNoteDecoder] through the pinned FFmpeg, on pipes. The PCM is read up to [VoiceNoteDecoder.maxSamples]; more than that is refused. */
class FfmpegVoiceNoteDecoder(private val ffmpeg: FfmpegTool) : VoiceNoteDecoder {
    override fun decode(track: VoiceTrack): DecodedVoice {
        val maxBytes = VoiceNoteDecoder.maxSamples(track) * Short.SIZE_BYTES
        val process = ffmpeg.start(
            listOf(
                "-nostdin", "-hide_banner", "-loglevel", "quiet",
                "-f", "aac", "-i", "pipe:0",
                "-map_metadata", "-1", "-f", "s16le", "-ac", "1", "-ar", track.sampleRate.toString(), "pipe:1",
            ),
        )
        try {
            val feeder = Thread({
                try {
                    process.outputStream.use { out -> track.frames.forEach { out.write(AdtsFraming.frame(track.config, it)) } }
                } catch (e: IOException) {
                    // FFmpeg stopped reading; the reader below sees what came out
                } catch (e: IllegalArgumentException) {
                    // A frame too long for ADTS: the note ends there
                }
            }, "voice-decoder-input").apply { isDaemon = true }
            feeder.start()
            val pcm = process.inputStream.readNBytes(maxBytes + 1)
            if (pcm.size > maxBytes) throw IOException("The decoder wrote more than the frames hold")
            if (!process.waitFor(EXIT_WAIT_SECONDS, TimeUnit.SECONDS) || process.exitValue() != 0) throw IOException("The decoder failed")
            val samples = ShortArray(pcm.size / Short.SIZE_BYTES)
            ByteBuffer.wrap(pcm).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(samples)
            return DecodedVoice(track.sampleRate, samples)
        } finally {
            process.destroyForcibly()
        }
    }

    private companion object {
        const val EXIT_WAIT_SECONDS = 10L
    }
}
