package com.nyx.nyxchat.data.attachments.media

import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * [VoiceEncoder] over the pinned FFmpeg's own AAC encoder, which is LGPL: mono PCM goes in on a pipe, AAC-LC at
 * [VoiceEncoder.BIT_RATE] comes out as ADTS on another, and [AdtsFraming] cuts it into the access units and the
 * AudioSpecificConfig the sink wants, as the phones' `MediaCodec` hands them over. `bitexact` keeps FFmpeg's version
 * string out of the stream. A reader thread takes the output so a full pipe never stops the input; [encode] and
 * [finish] pass on what it has taken. A process that makes no progress for [STALL_LIMIT_SECONDS] fails with an
 * [IOException]. One encoder encodes one recording.
 */
class DesktopVoiceEncoder(private val ffmpeg: FfmpegTool) : VoiceEncoder {
    private var process: Process? = null
    private var input: OutputStream? = null
    private val output = LinkedBlockingQueue<Result<AdtsFrame?>>()
    private var sampleRate = 0
    private var baseUs = -1L
    private var frames = 0L
    private var configSent = false
    private var ended = false

    override fun start(sampleRate: Int) {
        this.sampleRate = sampleRate
        val started = ffmpeg.start(
            listOf(
                "-nostdin", "-hide_banner", "-loglevel", "quiet",
                "-f", "s16le", "-ar", sampleRate.toString(), "-ac", "1", "-i", "pipe:0",
                "-map_metadata", "-1", "-c:a", "aac", "-profile:a", "aac_low", "-b:a", VoiceEncoder.BIT_RATE.toString(),
                "-fflags", "+bitexact", "-flags", "+bitexact", "-f", "adts", "pipe:1",
            ),
        )
        process = started
        input = started.outputStream
        Thread({ readFrames(started.inputStream) }, "voice-encoder-output").apply { isDaemon = true }.start()
    }

    private fun readFrames(stream: InputStream) {
        try {
            while (true) {
                val frame = AdtsFraming.read(stream)
                output.put(Result.success(frame))
                if (frame == null) return
            }
        } catch (e: IOException) {
            output.put(Result.failure(e))
        }
    }

    override fun encode(samples: ShortArray, count: Int, presentationTimeUs: Long, sink: EncodedAudioSink) {
        val stream = checkNotNull(input) { "Encoder not started" }
        if (baseUs < 0) baseUs = presentationTimeUs
        val bytes = ByteBuffer.allocate(count * Short.SIZE_BYTES).order(ByteOrder.LITTLE_ENDIAN)
        bytes.asShortBuffer().put(samples, 0, count)
        stream.write(bytes.array())
        stream.flush()
        while (true) deliver(output.poll() ?: return, sink)
    }

    override fun finish(presentationTimeUs: Long, sink: EncodedAudioSink) {
        checkNotNull(input) { "Encoder not started" }.close()
        while (!ended) {
            val next = output.poll(STALL_LIMIT_SECONDS, TimeUnit.SECONDS) ?: throw IOException("Encoder never ended its stream")
            deliver(next, sink)
        }
        val running = checkNotNull(process)
        if (!running.waitFor(STALL_LIMIT_SECONDS, TimeUnit.SECONDS) || running.exitValue() != 0) throw IOException("Encoder failed")
    }

    private fun deliver(result: Result<AdtsFrame?>, sink: EncodedAudioSink) {
        val frame = result.getOrThrow()
        if (frame == null) {
            ended = true
            return
        }
        if (!configSent) {
            configSent = true
            sink.onConfig(frame.config)
        }
        val timeUs = baseUs + frames++ * SAMPLES_PER_FRAME * MICROS_PER_SECOND / sampleRate
        sink.onFrame(ByteBuffer.wrap(frame.payload), timeUs)
    }

    override fun release() {
        val running = process ?: return
        process = null
        runCatching { input?.close() }
        running.destroyForcibly()
    }

    private companion object {
        const val SAMPLES_PER_FRAME = 1_024L
        const val MICROS_PER_SECOND = 1_000_000L
        const val STALL_LIMIT_SECONDS = 10L
    }
}
