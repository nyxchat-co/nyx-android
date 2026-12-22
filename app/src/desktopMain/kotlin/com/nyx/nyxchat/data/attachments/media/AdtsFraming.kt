package com.nyx.nyxchat.data.attachments.media

import java.io.EOFException
import java.io.IOException
import java.io.InputStream

/** The AudioSpecificConfig of mono AAC-LC at [sampleRate], which is what the phones' encoders write for a voice note. */
fun voiceNoteConfig(sampleRate: Int): ByteArray = AdtsFraming.config(AAC_LC, AdtsFraming.rateIndex(sampleRate), 1)

private const val AAC_LC = 2

/** One AAC access unit of an ADTS stream, with the AudioSpecificConfig its header describes. */
internal class AdtsFrame(val config: ByteArray, val payload: ByteArray)

/** The ADTS framing FFmpeg reads and writes AAC in on a pipe. Nothing here keeps a stream open. */
internal object AdtsFraming {
    /** How many sample rates an AudioSpecificConfig can name. */
    const val RATE_COUNT = 13

    private val SAMPLE_RATES = intArrayOf(96_000, 88_200, 64_000, 48_000, 44_100, 32_000, 24_000, 22_050, 16_000, 12_000, 11_025, 8_000, 7_350)

    /** The next frame of [input], or null at a clean end. A header that is not ADTS, or a frame cut short, is an [IOException]. */
    fun read(input: InputStream): AdtsFrame? {
        val header = ByteArray(HEADER_BYTES)
        val first = input.read()
        if (first < 0) return null
        header[0] = first.toByte()
        input.readFully(header, 1, HEADER_BYTES - 1)
        if (first != 0xFF || header[1].toInt() and 0xF0 != 0xF0) throw IOException("Not an ADTS frame")
        val hasCrc = header[1].toInt() and 1 == 0
        val objectType = ((header[2].toInt() shr 6) and 3) + 1
        val rateIndex = (header[2].toInt() shr 2) and 15
        val channels = ((header[2].toInt() and 1) shl 2) or ((header[3].toInt() shr 6) and 3)
        val length = ((header[3].toInt() and 3) shl 11) or ((header[4].toInt() and 0xFF) shl 3) or ((header[5].toInt() and 0xFF) shr 5)
        val skipped = if (hasCrc) HEADER_BYTES + CRC_BYTES else HEADER_BYTES
        if (rateIndex >= SAMPLE_RATES.size || length < skipped) throw IOException("Malformed ADTS header")
        if (hasCrc) input.readFully(ByteArray(CRC_BYTES), 0, CRC_BYTES)
        val payload = ByteArray(length - skipped).also { input.readFully(it, 0, it.size) }
        return AdtsFrame(config(objectType, rateIndex, channels), payload)
    }

    /** [payload] with the ADTS header of [config] (an AudioSpecificConfig of AAC-LC and up to seven channels) in front. */
    fun frame(config: ByteArray, payload: ByteArray): ByteArray {
        require(config.size >= 2) { "A configuration is two bytes or more" }
        val objectType = (config[0].toInt() shr 3) and 0x1F
        val rateIndex = ((config[0].toInt() and 7) shl 1) or ((config[1].toInt() shr 7) and 1)
        val channels = (config[1].toInt() shr 3) and 15
        val length = payload.size + HEADER_BYTES
        require(length < 1 shl 13) { "An AAC frame of $length bytes does not fit an ADTS header" }
        val frame = ByteArray(length)
        frame[0] = 0xFF.toByte()
        frame[1] = 0xF1.toByte()
        frame[2] = (((objectType - 1) shl 6) or (rateIndex shl 2) or (channels shr 2)).toByte()
        frame[3] = (((channels and 3) shl 6) or (length shr 11)).toByte()
        frame[4] = ((length shr 3) and 0xFF).toByte()
        frame[5] = (((length and 7) shl 5) or 0x1F).toByte()
        frame[6] = 0xFC.toByte()
        payload.copyInto(frame, HEADER_BYTES)
        return frame
    }

    /** The sample rate an AudioSpecificConfig names. */
    fun sampleRate(config: ByteArray): Int = SAMPLE_RATES[((config[0].toInt() and 7) shl 1) or ((config[1].toInt() shr 7) and 1)]

    internal fun rateIndex(sampleRate: Int): Int = SAMPLE_RATES.indexOf(sampleRate).also { require(it >= 0) { "$sampleRate Hz has no AAC rate index" } }

    internal fun config(objectType: Int, rateIndex: Int, channels: Int): ByteArray = byteArrayOf(
        ((objectType shl 3) or (rateIndex shr 1)).toByte(),
        (((rateIndex and 1) shl 7) or (channels shl 3)).toByte(),
    )

    private fun InputStream.readFully(target: ByteArray, offset: Int, length: Int) {
        var filled = 0
        while (filled < length) {
            val count = read(target, offset + filled, length - filled)
            if (count < 0) throw EOFException("ADTS frame cut short")
            filled += count
        }
    }

    private const val HEADER_BYTES = 7
    private const val CRC_BYTES = 2
}
