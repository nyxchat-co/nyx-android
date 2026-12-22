package com.nyx.nyxchat.data.attachments.media

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * [VoiceEncoder] over the platform's AAC encoder, used synchronously: each [encode] queues the
 * samples as input buffers free up and takes every frame that is ready, and [finish] queues the end
 * of the stream and takes frames until the encoder reports it. The configuration comes from the
 * output format's `csd-0`, or from a codec-config buffer, whichever the encoder gives first.
 *
 * An encoder that makes no progress for [STALL_LIMIT_US] fails with an [IOException]; a
 * `MediaCodec.CodecException` is an `IllegalStateException`. The caller releases it either way.
 */
internal class MediaCodecVoiceEncoder : VoiceEncoder {
    private var codec: MediaCodec? = null
    private var sampleRate = 0
    private var configSent = false
    private val info = MediaCodec.BufferInfo()

    override fun start(sampleRate: Int) {
        this.sampleRate = sampleRate
        val format = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, sampleRate, 1).apply {
            setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
            setInteger(MediaFormat.KEY_BIT_RATE, VoiceEncoder.BIT_RATE)
        }
        val created = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
        codec = created
        created.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        created.start()
    }

    override fun encode(samples: ShortArray, count: Int, presentationTimeUs: Long, sink: EncodedAudioSink) {
        val codec = checkNotNull(codec) { "Encoder not started" }
        var queued = 0
        var waitedUs = 0L
        while (queued < count) {
            val index = codec.dequeueInputBuffer(TIMEOUT_US)
            if (index < 0) {
                drain(codec, sink, untilEnd = false)
                waitedUs += TIMEOUT_US
                if (waitedUs > STALL_LIMIT_US) throw IOException("Encoder takes no input")
                continue
            }
            val input = checkNotNull(codec.getInputBuffer(index)) { "No input buffer" }
            input.clear()
            val taken = minOf(count - queued, input.remaining() / Short.SIZE_BYTES)
            check(taken > 0) { "Input buffer too small" }
            input.order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().put(samples, queued, taken)
            codec.queueInputBuffer(index, 0, taken * Short.SIZE_BYTES, presentationTimeUs + queued * MICROS_PER_SECOND / sampleRate, 0)
            queued += taken
            waitedUs = 0
            drain(codec, sink, untilEnd = false)
        }
    }

    override fun finish(presentationTimeUs: Long, sink: EncodedAudioSink) {
        val codec = checkNotNull(codec) { "Encoder not started" }
        var waitedUs = 0L
        while (true) {
            val index = codec.dequeueInputBuffer(TIMEOUT_US)
            if (index >= 0) {
                codec.queueInputBuffer(index, 0, 0, presentationTimeUs, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                break
            }
            drain(codec, sink, untilEnd = false)
            waitedUs += TIMEOUT_US
            if (waitedUs > STALL_LIMIT_US) throw IOException("Encoder takes no end of stream")
        }
        drain(codec, sink, untilEnd = true)
    }

    override fun release() {
        val codec = codec ?: return
        this.codec = null
        try {
            codec.stop()
        } catch (e: IllegalStateException) {
            // Never started, or failed: release frees it all the same
        }
        codec.release()
    }

    /** Hands [sink] every frame that is ready, or, [untilEnd], every frame up to the end of the stream. */
    private fun drain(codec: MediaCodec, sink: EncodedAudioSink, untilEnd: Boolean) {
        var waitedUs = 0L
        while (true) {
            val index = codec.dequeueOutputBuffer(info, if (untilEnd) TIMEOUT_US else 0)
            when {
                index == MediaCodec.INFO_TRY_AGAIN_LATER -> {
                    if (!untilEnd) return
                    waitedUs += TIMEOUT_US
                    if (waitedUs > STALL_LIMIT_US) throw IOException("Encoder never ended its stream")
                }
                index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> codec.outputFormat.getByteBuffer(CSD_0)?.let { sendConfig(it, sink) }
                index >= 0 -> {
                    val ended = takeOutput(codec, index, sink)
                    waitedUs = 0
                    if (ended) return
                }
            }
        }
    }

    /** Takes output buffer [index]; true when it ends the stream. */
    private fun takeOutput(codec: MediaCodec, index: Int, sink: EncodedAudioSink): Boolean {
        try {
            val output = codec.getOutputBuffer(index)
            if (output != null && info.size > 0) {
                output.limit(info.offset + info.size).position(info.offset)
                if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) {
                    sendConfig(output, sink)
                } else {
                    check(configSent) { "A frame before the configuration" }
                    sink.onFrame(output, info.presentationTimeUs)
                }
            }
        } finally {
            codec.releaseOutputBuffer(index, false)
        }
        return info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
    }

    private fun sendConfig(config: ByteBuffer, sink: EncodedAudioSink) {
        if (configSent) return
        val bytes = ByteArray(config.remaining()).also { config.duplicate().get(it) }
        check(bytes.isNotEmpty()) { "Empty configuration" }
        configSent = true
        sink.onConfig(bytes)
    }

    private companion object {
        const val CSD_0 = "csd-0"
        const val TIMEOUT_US = 10_000L
        const val STALL_LIMIT_US = 5_000_000L
        const val MICROS_PER_SECOND = 1_000_000L
    }
}
