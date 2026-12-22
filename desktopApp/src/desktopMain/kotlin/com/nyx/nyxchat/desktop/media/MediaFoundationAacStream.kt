package com.nyx.nyxchat.desktop.media

import com.nyx.nyxchat.data.attachments.media.video.AudioConfig
import java.io.ByteArrayOutputStream
import java.io.IOException

/**
 * The AAC decoder of Windows as a stream: one access unit in, the 16-bit PCM it makes out, at the sample rate and with the channels
 * of [audio], which the decoder offers for a track of 44.1 or 48 kHz. Used in the decode child.
 */
internal class MediaFoundationAacStream(private val audio: AudioConfig) : AutoCloseable {
    private val decoder = Transform(AAC_DECODER)
    private var frames = 0L

    init {
        val aac = decoder.mediaType(AAC, audio.sampleRate, Short.SIZE_BITS, 0, 1, audio.channels)
        aac.setInt(AAC_PAYLOAD_TYPE, 0)
        aac.setInt(AAC_PROFILE_LEVEL, AAC_LC_LEVEL_2)
        aac.setBlob(USER_DATA, ByteArray(HEAAC_INFO_BYTES).also { it[2] = AAC_LC_LEVEL_2.toByte() } + audio.config)
        decoder.setInputType(aac)
        aac.release()
        chooseOutput()
        decoder.message(MESSAGE_BEGIN_STREAMING)
        decoder.message(MESSAGE_START_OF_STREAM)
    }

    /** The PCM of one access unit; empty while the decoder is still priming. */
    fun decode(aac: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        val time = frames++ * AAC_SAMPLES_PER_FRAME * HNS_PER_SECOND / audio.sampleRate
        while (!decoder.input(aac, time)) decoder.output(::chooseOutput) { out.write(it) }
        decoder.output(::chooseOutput) { out.write(it) }
        return out.toByteArray()
    }

    fun reset() {
        decoder.message(MESSAGE_FLUSH)
        decoder.message(MESSAGE_START_OF_STREAM)
        frames = 0
    }

    private fun chooseOutput() {
        val offered = decoder.outputTypes().toList()
        val chosen = offered.firstOrNull {
            it.getGuid(SUBTYPE)?.contentEquals(PCM.getByteArray(0, 16)) == true && it.getInt(BITS_PER_SAMPLE) == Short.SIZE_BITS &&
                it.getInt(SAMPLE_RATE) == audio.sampleRate && it.getInt(CHANNELS) == audio.channels
        } ?: throw IOException("The Windows AAC decoder offers no 16-bit PCM of the track's rate and channels")
        decoder.setOutputType(chosen)
        offered.forEach { it.release() }
    }

    override fun close() = decoder.close()

    private companion object {
        const val HEAAC_INFO_BYTES = 12
        const val AAC_SAMPLES_PER_FRAME = 1_024
    }
}
