package com.nyx.nyxchat.desktop.media

import com.nyx.nyxchat.data.attachments.media.video.AnnexB
import com.nyx.nyxchat.data.attachments.media.video.DecodeConfig
import java.io.IOException

internal val VIDEO = guid("73646976-0000-0010-8000-00aa00389b71")
internal val H264 = guid("34363248-0000-0010-8000-00aa00389b71")
internal val NV12 = guid("3231564e-0000-0010-8000-00aa00389b71")
internal val FRAME_SIZE = guid("1652c33d-d6b2-4012-b834-72030849a37d")
internal val FRAME_RATE = guid("c459a2e8-3d2c-4e44-b132-fee5156c7bb0")
internal val INTERLACE_MODE = guid("e2724bb8-e676-4806-b4b2-a8d6efb44ccd")
internal val DEFAULT_STRIDE = guid("644b4e48-1e02-4516-b0eb-c01ca9d49ac6")
internal val H264_DECODER = guid("62ce7e72-4c71-4d20-b15d-452831a87d9d")
internal const val PROGRESSIVE = 2
internal const val MESSAGE_FLUSH = 0
internal const val HNS_PER_MICRO = 10L

/** The two 32-bit halves a Media Foundation size or ratio keeps in one 64-bit attribute. */
internal fun packed(high: Int, low: Int): Long = (high.toLong() shl 32) or (low.toLong() and 0xFFFFFFFFL)

/** A decoded picture: its time, its size and 4 bytes a pixel in B, G, R, A order. */
internal class Picture(val ptsUs: Long, val width: Int, val height: Int, val bgra: ByteArray)

/**
 * H.264 decoding through the decoder MFT of Windows (`docs/protocols/attachments.md`), fed a byte stream with the video's parameter
 * sets in front of the first access unit after a start or a [reset], and asked for NV12, which [Nv12] turns into the BGRA of
 * [DecodeConfig.maxEdge] or less. The time of each access unit goes in with it and comes out with its picture, so what comes back
 * is in display order. A system with no such decoder, a Windows N edition without the Media Feature Pack, throws [IOException] here.
 * It runs in the decode child, in the AppContainer.
 */
internal class MediaFoundationH264Decoder(private val config: DecodeConfig) : AutoCloseable {
    private val transform = Transform(H264_DECODER)
    private val outWidth: Int
    private val outHeight: Int
    private var stride = config.codedWidth
    private var rows = config.codedHeight
    private var needHeaders = true

    init {
        val longEdge = maxOf(config.codedWidth, config.codedHeight)
        val scale = if (longEdge > config.maxEdge) config.maxEdge.toDouble() / longEdge else 1.0
        outWidth = maxOf(2, (config.codedWidth * scale).toInt() and 1.inv())
        outHeight = maxOf(2, (config.codedHeight * scale).toInt() and 1.inv())
        val input = created("MFCreateMediaType", mfPlat::MFCreateMediaType)
        input.setGuid(MAJOR_TYPE, VIDEO)
        input.setGuid(SUBTYPE, H264)
        input.setLong(FRAME_SIZE, packed(config.codedWidth, config.codedHeight))
        input.setInt(INTERLACE_MODE, PROGRESSIVE)
        transform.setInputType(input)
        input.release()
        chooseOutput()
        transform.message(MESSAGE_BEGIN_STREAMING)
        transform.message(MESSAGE_START_OF_STREAM)
    }

    /** The pictures this access unit, of [ptsUs] and in the layout of the MP4, lets the decoder hand back. */
    fun decode(avcc: ByteArray, ptsUs: Long): List<Picture> {
        val unit = AnnexB.fromAvcc(avcc, config.nalLengthSize)
        val data = if (needHeaders) AnnexB.parameterSets(config) + unit else unit
        needHeaders = false
        val pictures = ArrayList<Picture>()
        while (!transform.input(data, ptsUs * HNS_PER_MICRO)) collect(pictures)
        collect(pictures)
        return pictures
    }

    /** What the decoder still holds, when the stream has ended. */
    fun drain(): List<Picture> {
        transform.message(MESSAGE_DRAIN)
        return ArrayList<Picture>().also { collect(it) }
    }

    /** Drops what the decoder holds; the next access unit must start at an IDR picture. */
    fun reset() {
        transform.message(MESSAGE_FLUSH)
        transform.message(MESSAGE_START_OF_STREAM)
        needHeaders = true
    }

    private fun collect(into: MutableList<Picture>) = transform.outputTimed(::chooseOutput) { bytes, timeHns ->
        val bgra = try {
            Nv12.toBgra(bytes, stride, rows, config.codedWidth, config.codedHeight, outWidth, outHeight)
        } catch (e: IllegalArgumentException) {
            throw IOException("The decoder's picture is not the size it said")
        }
        into += Picture(timeHns / HNS_PER_MICRO, outWidth, outHeight, bgra)
    }

    /** Takes NV12 of the size the decoder now says, and remembers the stride and height of its buffers. */
    private fun chooseOutput() {
        val offered = transform.outputTypes().toList()
        val chosen = offered.firstOrNull { it.getGuid(SUBTYPE)?.contentEquals(NV12.getByteArray(0, 16)) == true }
            ?: throw IOException("The Windows H.264 decoder offers no NV12")
        transform.setOutputType(chosen)
        val size = chosen.getLong(FRAME_SIZE)
        val width = size?.let { (it ushr 32).toInt() } ?: config.codedWidth
        rows = size?.let { it.toInt() } ?: config.codedHeight
        stride = chosen.getInt(DEFAULT_STRIDE)?.takeIf { it >= width } ?: width
        offered.forEach { it.release() }
    }

    override fun close() = transform.close()
}
