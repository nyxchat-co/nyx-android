package com.nyx.nyxchat.desktop.media

import com.nyx.nyxchat.data.attachments.media.ContainerMetadataGuard
import com.nyx.nyxchat.data.attachments.media.GuardResult
import com.nyx.nyxchat.data.attachments.media.ImageGeometry
import com.nyx.nyxchat.data.attachments.media.ReencodeOutcome
import com.nyx.nyxchat.data.attachments.media.ReencodeRefusal
import com.nyx.nyxchat.data.attachments.media.SkiaImageCodec
import com.nyx.nyxchat.data.attachments.media.ThumbnailOutcome
import com.nyx.nyxchat.domain.attachment.model.MediaQuality
import org.jetbrains.skia.Canvas
import org.jetbrains.skia.Codec
import org.jetbrains.skia.Color
import org.jetbrains.skia.Data
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Paint
import org.jetbrains.skia.Surface
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

class SkiaImageCodecTest {
    private val codec = SkiaImageCodec()

    @Test
    fun `a photo with GPS EXIF, XMP, a comment and an ICC profile leaves with none of them`() {
        val source = TestPhotos.withMetadata(TestPhotos.jpeg(300, 200))
        assertIs<GuardResult.Rejected>(ContainerMetadataGuard.checkImage(source), "the fixture must carry metadata")

        val out = reencode(source)

        assertEquals("image/jpeg", out.mediaType)
        val bytes = out.encoded.inputStream().readBytes()
        assertEquals(GuardResult.Clean, ContainerMetadataGuard.checkImage(bytes))
        assertEquals(emptyList(), TestPhotos.segmentMarkers(bytes).filter { it in 0xE1..0xEF || it == 0xFE })
        for (leak in listOf("Exif", "http://ns.adobe.com/xap", "GPS", "ICC_PROFILE", "secret comment")) {
            assertFalse(String(bytes, Charsets.ISO_8859_1).contains(leak), leak)
        }
    }

    @Test
    fun `the EXIF orientation is applied and then dropped`() {
        val sideways = TestPhotos.withOrientation(TestPhotos.jpeg(300, 200), 6)

        val out = reencode(sideways)

        assertEquals(200 to 300, out.width to out.height)
        assertEquals(200 to 300, TestPhotos.sizeOf(out.encoded.inputStream().readBytes()))
        assertEquals(emptyList(), TestPhotos.segmentMarkers(out.encoded.inputStream().readBytes()).filter { it == 0xE1 })
    }

    @Test
    fun `a chat photo is brought down to 2 560 px on its long edge and a small one keeps its size`() {
        assertEquals(2_560 to 1_707, reencode(TestPhotos.jpeg(3_000, 2_000)).let { it.width to it.height })
        assertEquals(300 to 200, reencode(TestPhotos.jpeg(300, 200)).let { it.width to it.height })
    }

    @Test
    fun `HD keeps 3 840 px and encodes finer than standard`() {
        val source = TestPhotos.noisy(4_000, 1_000)
        val standard = reencode(source, quality = MediaQuality.STANDARD)
        val hd = reencode(source, quality = MediaQuality.HD)

        assertEquals(2_560, standard.width)
        assertEquals(3_840, hd.width)
        assertTrue(hd.encoded.size > standard.encoded.size)
    }

    @Test
    fun `a whistle photo is scaled to 2 048 px and cropped to a multiple of 64`() {
        val out = reencode(TestPhotos.jpeg(1_170, 2_532), geometry = ImageGeometry.Whistle)

        assertEquals(896 to 2_048, out.width to out.height)
    }

    @Test
    fun `a PNG with alpha stays a PNG and passes the metadata guard`() {
        val out = reencode(TestPhotos.pngWithAlpha(120, 80))

        assertEquals("image/png", out.mediaType)
        val bytes = out.encoded.inputStream().readBytes()
        assertEquals(GuardResult.Clean, ContainerMetadataGuard.checkImage(bytes))
    }

    @Test
    fun `something that is not a picture is refused`() {
        val outcome = codec.reencode(ByteArrayInputStream("not an image at all".toByteArray()), null)

        assertEquals(ReencodeRefusal.NOT_AN_IMAGE, (outcome as ReencodeOutcome.Refused).reason)
    }

    @Test
    fun `a source that says it is too long is refused before it is read`() {
        val outcome = codec.reencode(ByteArrayInputStream(TestPhotos.jpeg(30, 20)), 65L * 1024 * 1024)

        assertEquals(ReencodeRefusal.SOURCE_TOO_LARGE, (outcome as ReencodeOutcome.Refused).reason)
    }

    @Test
    fun `a thumbnail is a baseline JPEG of at most 2 048 bytes and 128 px with no metadata`() {
        val made = reencode(TestPhotos.withMetadata(TestPhotos.jpeg(640, 480)))

        val thumbnail = assertIs<ThumbnailOutcome.Made>(codec.thumbnail(made.raster))

        assertTrue(thumbnail.jpeg.size <= 2_048)
        assertEquals(128 to 96, TestPhotos.sizeOf(thumbnail.jpeg))
        assertEquals(GuardResult.Clean, ContainerMetadataGuard.checkImage(thumbnail.jpeg))
    }

    @Test
    fun `closing the outcome zeroes the encoded bytes`() {
        val out = reencode(TestPhotos.jpeg(60, 40))
        val before = out.encoded.size
        out.close()

        assertContentEquals(ByteArray(before), out.encoded.inputStream().readBytes())
    }

    private fun reencode(
        source: ByteArray,
        geometry: ImageGeometry = ImageGeometry.Chat,
        quality: MediaQuality = MediaQuality.STANDARD,
    ): ReencodeOutcome.Reencoded {
        val outcome = codec.reencode(ByteArrayInputStream(source), source.size.toLong(), geometry, quality)
        assertIs<ReencodeOutcome.Reencoded>(outcome, (outcome as? ReencodeOutcome.Refused)?.reason?.name)
        return outcome
    }
}

/** Pictures built in memory, so no fixture file carries a real person's metadata. */
internal object TestPhotos {
    fun jpeg(width: Int, height: Int): ByteArray = encode(width, height, EncodedImageFormat.JPEG, opaque = true, noise = false)

    fun noisy(width: Int, height: Int): ByteArray = encode(width, height, EncodedImageFormat.JPEG, opaque = true, noise = true)

    fun pngWithAlpha(width: Int, height: Int): ByteArray = encode(width, height, EncodedImageFormat.PNG, opaque = false, noise = false)

    private fun encode(width: Int, height: Int, format: EncodedImageFormat, opaque: Boolean, noise: Boolean): ByteArray {
        val surface = Surface.makeRasterN32Premul(width, height)
        val canvas: Canvas = surface.canvas
        canvas.clear(if (opaque) Color.WHITE else Color.TRANSPARENT)
        Paint().use { paint ->
            paint.color = Color.makeRGB(200, 30, 30)
            canvas.drawRect(org.jetbrains.skia.Rect.makeWH(width / 2f, height / 2f), paint)
            paint.color = Color.makeARGB(160, 20, 60, 200)
            canvas.drawCircle(width * 0.65f, height * 0.6f, minOf(width, height) * 0.3f, paint)
            if (noise) {
                val random = java.util.Random(7)
                repeat(width * height / 40) {
                    paint.color = Color.makeRGB(random.nextInt(256), random.nextInt(256), random.nextInt(256))
                    canvas.drawRect(org.jetbrains.skia.Rect.makeXYWH(random.nextInt(width).toFloat(), random.nextInt(height).toFloat(), 3f, 3f), paint)
                }
            }
        }
        val data = surface.makeImageSnapshot().encodeToData(format, 90) ?: error("encode")
        return data.bytes.also { data.close() }
    }

    /** [jpeg] with an Exif APP1 holding a GPS IFD, an XMP APP1, a comment and an ICC profile after its first segment. */
    fun withMetadata(jpeg: ByteArray): ByteArray {
        val exif = "Exif\u0000\u0000".toByteArray(Charsets.ISO_8859_1) + "II*\u0000GPS 52.5200N 13.4050E".toByteArray(Charsets.ISO_8859_1)
        val xmp = "http://ns.adobe.com/xap/1.0/\u0000<x:xmpmeta>GPS</x:xmpmeta>".toByteArray(Charsets.ISO_8859_1)
        val icc = "ICC_PROFILE\u0000\u0001\u0001".toByteArray(Charsets.ISO_8859_1) + ByteArray(40)
        val comment = "secret comment".toByteArray(Charsets.ISO_8859_1)
        return insertAfterSoi(jpeg, segment(0xE1, exif) + segment(0xE1, xmp) + segment(0xE2, icc) + segment(0xFE, comment))
    }

    /** [jpeg] with an Exif APP1 whose only entry is the orientation, [orientation] 1 to 8. */
    fun withOrientation(jpeg: ByteArray, orientation: Int): ByteArray {
        val tiff = byteArrayOf(
            0x4D, 0x4D, 0x00, 0x2A, 0x00, 0x00, 0x00, 0x08,
            0x00, 0x01,
            0x01, 0x12, 0x00, 0x03, 0x00, 0x00, 0x00, 0x01, 0x00, orientation.toByte(), 0x00, 0x00,
            0x00, 0x00, 0x00, 0x00,
        )
        return insertAfterSoi(jpeg, segment(0xE1, "Exif\u0000\u0000".toByteArray(Charsets.ISO_8859_1) + tiff))
    }

    /** The marker of each segment of [jpeg] before its first scan. */
    fun segmentMarkers(jpeg: ByteArray): List<Int> {
        val markers = mutableListOf<Int>()
        var at = 2
        while (at + 4 <= jpeg.size) {
            val marker = jpeg[at + 1].toInt() and 0xFF
            markers += marker
            if (marker == 0xDA) break
            at += 2 + ((jpeg[at + 2].toInt() and 0xFF) shl 8 or (jpeg[at + 3].toInt() and 0xFF))
        }
        return markers
    }

    fun sizeOf(encoded: ByteArray): Pair<Int, Int> = Data.makeFromBytes(encoded).use { data -> Codec.makeFromData(data).use { it.width to it.height } }

    private fun segment(marker: Int, body: ByteArray): ByteArray {
        val length = body.size + 2
        return byteArrayOf(0xFF.toByte(), marker.toByte(), (length shr 8).toByte(), length.toByte()) + body
    }

    private fun insertAfterSoi(jpeg: ByteArray, segments: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(jpeg, 0, 2)
        out.write(segments)
        out.write(jpeg, 2, jpeg.size - 2)
        return out.toByteArray()
    }
}
