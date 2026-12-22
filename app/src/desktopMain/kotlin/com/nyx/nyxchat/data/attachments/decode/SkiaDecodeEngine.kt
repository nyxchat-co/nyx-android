package com.nyx.nyxchat.data.attachments.decode

import com.nyx.nyxchat.data.attachments.crypto.MediaSniffer
import com.nyx.nyxchat.data.attachments.media.mediaTypeOf
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.Codec
import org.jetbrains.skia.Data
import org.jetbrains.skia.FilterMipmap
import org.jetbrains.skia.FilterMode
import org.jetbrains.skia.Image
import org.jetbrains.skia.ImageInfo
import org.jetbrains.skia.MipmapMode
import org.jetbrains.skia.Rect
import org.jetbrains.skia.Surface
import java.io.InputStream
import java.io.OutputStream

/**
 * The decode itself, as [DecodeChildMain] runs it in the child process: the checks of `ImageDecodeEngine` on the phone, in
 * the same order, with Skia for the pixels. Nothing is allocated in proportion to the image before the request, the
 * input's size, its first bytes and its header have passed. The reply is a [ReplyHeader] and the pixels of the first
 * frame, `width × height × 4` bytes in the order Skia keeps them, premultiplied, in sRGB.
 */
internal object SkiaDecodeEngine {
    private val SAMPLING = FilterMipmap(FilterMode.LINEAR, MipmapMode.LINEAR)

    fun decode(request: DecodeRequest, input: InputStream, output: OutputStream) {
        try {
            val picture = render(request, input)
            ReplyHeader.pixels(picture.width, picture.height).writeTo(output)
            output.write(picture.pixels)
        } catch (refusal: Refusal) {
            ReplyHeader.refusal(refusal.status).writeTo(output)
        }
        output.flush()
    }

    private fun render(request: DecodeRequest, input: InputStream): Picture {
        request.problem()?.let { throw Refusal(it) }
        val encoded = input.readNBytes(request.kind.maxInputBytes + 1)
        try {
            if (encoded.size > request.kind.maxInputBytes) throw Refusal(DecodeStatus.REFUSED_SIZE)
            if (MediaSniffer.sniff(encoded) != request.format.sniffedType) throw Refusal(DecodeStatus.REFUSED_FORMAT)
            return try {
                draw(request, encoded)
            } catch (e: RuntimeException) {
                throw Refusal(DecodeStatus.UNDECODABLE)
            } catch (e: OutOfMemoryError) {
                throw Refusal(DecodeStatus.UNDECODABLE)
            }
        } finally {
            encoded.fill(0)
        }
    }

    private fun draw(request: DecodeRequest, encoded: ByteArray): Picture {
        Data.makeFromBytes(encoded).use { data ->
            Codec.makeFromData(data).use { codec ->
                request.headerProblem(codec.width, codec.height, mediaTypeOf(codec.encodedImageFormat), codec.frameCount > 1)?.let { throw Refusal(it) }
            }
        }
        Image.makeFromEncoded(encoded).use { image ->
            val size = request.outputSize(image.width, image.height)
            if (size.width !in 1..request.maxWidth || size.height !in 1..request.maxHeight) throw Refusal(DecodeStatus.UNDECODABLE)
            Surface.makeRasterN32Premul(size.width, size.height).use { surface ->
                surface.canvas.drawImageRect(
                    image,
                    Rect.makeWH(image.width.toFloat(), image.height.toFloat()),
                    Rect.makeWH(size.width.toFloat(), size.height.toFloat()),
                    SAMPLING,
                    null,
                    true,
                )
                Bitmap().use { bitmap ->
                    bitmap.allocPixels(ImageInfo.makeN32Premul(size.width, size.height))
                    if (!surface.readPixels(bitmap, 0, 0)) throw Refusal(DecodeStatus.UNDECODABLE)
                    val pixels = bitmap.readPixels() ?: throw Refusal(DecodeStatus.UNDECODABLE)
                    if (pixels.size != size.width * size.height * DecodeLimits.BYTES_PER_PIXEL) throw Refusal(DecodeStatus.UNDECODABLE)
                    return Picture(size.width, size.height, pixels)
                }
            }
        }
    }

    private class Picture(val width: Int, val height: Int, val pixels: ByteArray)

    private class Refusal(val status: DecodeStatus) : Exception()
}
