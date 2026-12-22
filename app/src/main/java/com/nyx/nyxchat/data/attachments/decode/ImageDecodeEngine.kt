package com.nyx.nyxchat.data.attachments.decode

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ColorSpace
import android.graphics.ImageDecoder
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.core.graphics.scale
import com.nyx.nyxchat.data.attachments.crypto.MediaSniffer
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer

/** What one decode produced: pixels, or the status that refused them. */
internal sealed interface DecodeOutcome {
    data class Refused(val status: DecodeStatus) : DecodeOutcome

    /** `width × height` ARGB_8888 pixels, laid out as `Bitmap.copyPixelsToBuffer` writes them. */
    class Pixels(val width: Int, val height: Int, val bytes: ByteArray) : DecodeOutcome
}

/**
 * The decode itself, as [IsolatedImageDecoderService] runs it in the isolated process
 * (`docs/protocols/attachments.md`, "On the device"). Nothing here is allocated in proportion to the image before its caps
 * have passed:
 *
 * 1. the request: a target inside the caps, and a thumbnail only as JPEG;
 * 2. the input, read up to the kind's byte cap and refused one byte past it;
 * 3. the first bytes, which must be the JPEG or PNG the request names;
 * 4. the header: its media type is that same format, it is not animated, and its dimensions are
 *    within the kind's side cap and 50 MP. API 28+ reads it in `ImageDecoder`'s
 *    `OnHeaderDecodedListener`, which runs before any pixel memory exists; below that
 *    `BitmapFactory` reads it with `inJustDecodeBounds`.
 *
 * Only then does it decode, straight to the request's output size (`setTargetSize`, or an
 * `inSampleSize` and a final scale below API 28), with the software allocator, into sRGB
 * ARGB_8888. It never asks for a drawable, so no animated path runs, and the format checks keep
 * HEIF, WebP and GIF away from every decoder.
 *
 * [sdkInt] picks the path; it is the device's own outside tests, which use it to run the API 26
 * path on a newer runtime.
 */
internal class ImageDecodeEngine(private val sdkInt: Int = Build.VERSION.SDK_INT) {

    fun decode(request: DecodeRequest?, input: InputStream): DecodeOutcome {
        if (request == null) return DecodeOutcome.Refused(DecodeStatus.BAD_REQUEST)
        request.problem()?.let { return DecodeOutcome.Refused(it) }
        val bytes = readCapped(input, request.kind.maxInputBytes) ?: return DecodeOutcome.Refused(DecodeStatus.REFUSED_SIZE)
        if (MediaSniffer.sniff(bytes) != request.format.sniffedType) return DecodeOutcome.Refused(DecodeStatus.REFUSED_FORMAT)

        val decoded: Bitmap? = try {
            if (sdkInt >= Build.VERSION_CODES.P && Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                decodeWithImageDecoder(bytes, request)
            } else {
                decodeWithBitmapFactory(bytes, request)
            }
        } catch (refusal: HeaderRefusal) {
            return DecodeOutcome.Refused(refusal.status)
        } catch (e: IOException) {
            return DecodeOutcome.Refused(DecodeStatus.UNDECODABLE)
        } catch (e: RuntimeException) {
            return DecodeOutcome.Refused(DecodeStatus.UNDECODABLE)
        } catch (e: OutOfMemoryError) {
            return DecodeOutcome.Refused(DecodeStatus.UNDECODABLE)
        }
        if (decoded == null) return DecodeOutcome.Refused(DecodeStatus.UNDECODABLE)

        return try {
            pixelsOf(decoded, request)
        } finally {
            decoded.recycle()
        }
    }

    @RequiresApi(Build.VERSION_CODES.P)
    private fun decodeWithImageDecoder(bytes: ByteArray, request: DecodeRequest): Bitmap {
        val source = ImageDecoder.createSource(ByteBuffer.wrap(bytes))
        return ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
            request.headerProblem(info.size.width, info.size.height, info.mimeType, info.isAnimated)?.let { throw HeaderRefusal(it) }
            val size = request.outputSize(info.size.width, info.size.height)
            decoder.setTargetSize(size.width, size.height)
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            decoder.setTargetColorSpace(ColorSpace.get(ColorSpace.Named.SRGB))
        }
    }

    private fun decodeWithBitmapFactory(bytes: ByteArray, request: DecodeRequest): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        request.headerProblem(bounds.outWidth, bounds.outHeight, bounds.outMimeType, animated = false)?.let { throw HeaderRefusal(it) }

        val size = request.outputSize(bounds.outWidth, bounds.outHeight)
        val options = BitmapFactory.Options().apply {
            inSampleSize = sampleSize(bounds.outWidth, bounds.outHeight, size)
            inPreferredConfig = Bitmap.Config.ARGB_8888
            inPreferredColorSpace = ColorSpace.get(ColorSpace.Named.SRGB)
            inScaled = false
        }
        val decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options) ?: return null
        if (decoded.width == size.width && decoded.height == size.height) return decoded
        return decoded.scale(size.width, size.height, filter = true).also { scaled ->
            if (scaled !== decoded) decoded.recycle()
        }
    }

    /** [decoded] as ARGB_8888 bytes, after checking it is the size the request allows. */
    private fun pixelsOf(decoded: Bitmap, request: DecodeRequest): DecodeOutcome {
        if (decoded.width !in 1..request.maxWidth || decoded.height !in 1..request.maxHeight) {
            return DecodeOutcome.Refused(DecodeStatus.UNDECODABLE)
        }
        val bitmap = if (decoded.config == Bitmap.Config.ARGB_8888) decoded else decoded.copy(Bitmap.Config.ARGB_8888, false)
        if (bitmap == null) return DecodeOutcome.Refused(DecodeStatus.UNDECODABLE)
        try {
            val byteCount = bitmap.width * bitmap.height * DecodeLimits.BYTES_PER_PIXEL
            // A row padded past width × 4 would not be the layout the app reads.
            if (bitmap.byteCount != byteCount) return DecodeOutcome.Refused(DecodeStatus.UNDECODABLE)
            val buffer = ByteBuffer.allocate(byteCount)
            bitmap.copyPixelsToBuffer(buffer)
            return DecodeOutcome.Pixels(bitmap.width, bitmap.height, buffer.array())
        } finally {
            if (bitmap !== decoded) bitmap.recycle()
        }
    }

    /** Thrown from a header check to stop a decode before it allocates. */
    private class HeaderRefusal(val status: DecodeStatus) : RuntimeException()

    companion object {
        private const val READ_BUFFER = 64 * 1024

        /** The largest power of two that keeps a sampled [width] × [height] at least [size]. */
        fun sampleSize(width: Int, height: Int, size: PixelSize): Int {
            var sample = 1
            while (width / (sample * 2) >= size.width && height / (sample * 2) >= size.height) sample *= 2
            return sample
        }

        /** Everything [input] holds, or null when it holds more than [cap] bytes; reads at most one byte past it. */
        fun readCapped(input: InputStream, cap: Int): ByteArray? {
            val collected = ByteArrayOutputStream(minOf(cap, READ_BUFFER))
            val buffer = ByteArray(READ_BUFFER)
            var total = 0
            while (true) {
                val count = input.read(buffer, 0, minOf(buffer.size, cap + 1 - total))
                if (count < 0) return collected.toByteArray()
                total += count
                if (total > cap) return null
                collected.write(buffer, 0, count)
            }
        }

        /** Writes the reply for [outcome]: its header, then the pixels when there are any. */
        fun writeReply(output: OutputStream, outcome: DecodeOutcome) {
            when (outcome) {
                is DecodeOutcome.Refused -> ReplyHeader.refusal(outcome.status).writeTo(output)
                is DecodeOutcome.Pixels -> {
                    ReplyHeader.pixels(outcome.width, outcome.height).writeTo(output)
                    output.write(outcome.bytes)
                }
            }
            output.flush()
        }
    }
}
