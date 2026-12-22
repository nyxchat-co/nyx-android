package com.nyx.nyxchat.data.attachments.media

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.os.Build
import androidx.exifinterface.media.ExifInterface
import com.nyx.nyxchat.TestNyxChatApplication
import com.nyx.nyxchat.data.attachments.crypto.TestJpeg
import com.nyx.nyxchat.data.attachments.decode.TestPng
import com.nyx.nyxchat.domain.attachment.model.MediaQuality
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayInputStream
import java.nio.ByteBuffer

/**
 * [ImageReencoder] (`docs/protocols/attachments.md`, "On the device", image row): a picked photo is decoded, turned by its
 * orientation, brought to at most 2 560 px on the long edge (in a whistle thread: to exactly
 * 2 048, its short edge centre-cropped to a multiple of 64) and written again, in memory, by the
 * platform encoder, so none of the source's metadata survives, whatever still format it came in;
 * the header caps refuse before any pixel exists; what is not a still image format, and an
 * animated picture, go back to the caller refused.
 *
 * Every case runs on both decode paths: `ImageDecoder` (the runtime's own API level) and the
 * `BitmapFactory` and `ExifInterface` path of API 26 and 27 (the `sdkInt` seam). Robolectric's
 * native graphics run the platform decoders and encoders on the JVM.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ImageReencoderTest {

    private val paths = listOf(
        "ImageDecoder" to ImageReencoder(),
        "BitmapFactory (API 26)" to reencoder(sdkInt = Build.VERSION_CODES.O),
    )

    // metadata and orientation

    @Test
    fun `should drop what a camera adds to a JPEG and apply its orientation`() {
        // Given - 64 x 48 stored, shown turned 90° clockwise, with EXIF (GPS, a comment, a thumbnail), XMP and a comment
        val source = TestImages.cameraJpeg(TestImages.cornered(64, 48, Color.BLUE, Color.RED), TestImages.ORIENTATION_ROTATE_90)
        val exif = ExifInterface(ByteArrayInputStream(source))
        assertEquals(TestImages.ORIENTATION_ROTATE_90, exif.getAttributeInt(ExifInterface.TAG_ORIENTATION, 0))
        assertTrue(exif.latLong != null && exif.hasThumbnail())

        eachPath { reencoder ->
            // When
            val (outcome, output) = reencode(reencoder, source)

            // Then - a JPEG of the picture as shown, 48 x 64
            val reencoded = outcome as ReencodeOutcome.Reencoded
            assertEquals("image/jpeg", reencoded.mediaType)
            assertEquals(48 to 64, reencoded.width to reencoded.height)
            // ...with no APP segment but the JFIF header, and no comment
            val markers = TestImages.jpegMarkersBeforeScan(output)
            assertTrue("markers $markers", markers.none { it in 0xE1..0xEF || it == 0xFE })
            assertEquals(GuardResult.Clean, ContainerMetadataGuard.checkImage(output))
            val written = ExifInterface(ByteArrayInputStream(output))
            // ExifInterface reports 0, undefined, for a JPEG with no orientation at all
            assertEquals(ExifInterface.ORIENTATION_UNDEFINED, written.getAttributeInt(ExifInterface.TAG_ORIENTATION, -1))
            assertNull(written.latLong)
            assertFalse(written.hasThumbnail())
            assertNull(written.getAttribute(ExifInterface.TAG_USER_COMMENT))
            // ...the red corner now at the top right
            val decoded = BitmapFactory.decodeByteArray(output, 0, output.size)
            assertEquals(48 to 64, decoded.width to decoded.height)
            assertRed(decoded.getPixel(43, 4))
            assertBlue(decoded.getPixel(4, 4))
            assertBlue(decoded.getPixel(4, 59))
            reencoded.close()
        }
    }

    @Test
    fun `should apply each of the eight EXIF orientations`() {
        // The stored top-left corner, where each orientation shows it, and whether it swaps the sides
        val expected = mapOf(
            1 to Corner.TOP_LEFT,
            2 to Corner.TOP_RIGHT,
            3 to Corner.BOTTOM_RIGHT,
            4 to Corner.BOTTOM_LEFT,
            5 to Corner.TOP_LEFT,
            6 to Corner.TOP_RIGHT,
            7 to Corner.BOTTOM_RIGHT,
            8 to Corner.BOTTOM_LEFT,
        )
        expected.forEach { (orientation, corner) ->
            val source = TestImages.cameraJpeg(TestImages.cornered(64, 48, Color.BLUE, Color.RED), orientation)

            eachPath { reencoder ->
                val (outcome, output) = reencode(reencoder, source)

                val decoded = BitmapFactory.decodeByteArray(output, 0, output.size)
                val size = if (orientation >= 5) 48 to 64 else 64 to 48
                assertEquals("orientation $orientation", size, decoded.width to decoded.height)
                Corner.entries.forEach { each ->
                    val pixel = decoded.getPixel(each.x(decoded.width), each.y(decoded.height))
                    if (each == corner) assertRed(pixel, "orientation $orientation, $each") else assertBlue(pixel, "orientation $orientation, $each")
                }
                (outcome as ReencodeOutcome.Reencoded).close()
            }
        }
    }

    @Test
    fun `should drop the ICC profile the platform's JPEG encoder writes`() {
        // Given - the platform encoder's own output carries an APP2 ICC_PROFILE segment
        val source = TestImages.encode(TestImages.cornered(64, 48, Color.BLUE, Color.RED), Bitmap.CompressFormat.JPEG)
        assertTrue(0xE2 in TestImages.jpegMarkersBeforeScan(source))

        eachPath { reencoder ->
            // When
            val (outcome, output) = reencode(reencoder, source)

            // Then - only the JFIF header is left
            assertEquals(listOf(0xD8, 0xE0), TestImages.jpegMarkersBeforeScan(output).take(2))
            assertFalse(0xE2 in TestImages.jpegMarkersBeforeScan(output))
            assertEquals(GuardResult.Clean, ContainerMetadataGuard.checkImage(output))
            (outcome as ReencodeOutcome.Reencoded).close()
        }
    }

    @Test
    fun `should keep a PNG with alpha as a PNG and drop its text and time chunks`() {
        // Given - transparent on the left, blue on the right, with a text, an international text, a compressed text and a time chunk
        val bitmap = Bitmap.createBitmap(40, 20, Bitmap.Config.ARGB_8888).apply {
            eraseColor(Color.TRANSPARENT)
            setPixels(IntArray(20 * 20) { Color.BLUE }, 0, 20, 20, 0, 20, 20)
        }
        val source = listOf("tEXt", "iTXt", "zTXt", "tIME")
            .fold(TestImages.encode(bitmap, Bitmap.CompressFormat.PNG)) { png, type -> TestImages.withChunkAfterIhdr(png, type, "Author\u0000Me".toByteArray()) }

        eachPath { reencoder ->
            // When
            val (outcome, output) = reencode(reencoder, source)

            // Then
            val reencoded = outcome as ReencodeOutcome.Reencoded
            assertEquals("image/png", reencoded.mediaType)
            assertEquals(40 to 20, reencoded.width to reencoded.height)
            val chunks = TestImages.pngChunkTypes(output)
            assertTrue("chunks $chunks", chunks.none { it in setOf("tEXt", "iTXt", "zTXt", "tIME", "eXIf") })
            assertEquals(GuardResult.Clean, ContainerMetadataGuard.checkImage(output))
            val decoded = BitmapFactory.decodeByteArray(output, 0, output.size)
            assertEquals(Color.TRANSPARENT, decoded.getPixel(5, 10))
            assertEquals(Color.BLUE, decoded.getPixel(30, 10))
            reencoded.close()
        }
    }

    @Test
    fun `should write an opaque PNG as a JPEG`() {
        // Given - an RGB PNG, no alpha channel
        val source = rgbPng(32, 16)

        eachPath { reencoder ->
            // When
            val (outcome, output) = reencode(reencoder, source)

            // Then
            assertEquals("image/jpeg", (outcome as ReencodeOutcome.Reencoded).mediaType)
            assertEquals(listOf(0xFF, 0xD8, 0xFF), output.take(3).map { it.toInt() and 0xFF })
            outcome.close()
        }
    }

    // size

    @Test
    fun `should bring the long edge of a 4 000 px image down to 2 560`() {
        // Given - one landscape and one portrait photo
        val landscape = TestImages.encode(TestImages.cornered(4_000, 300, Color.BLUE, Color.RED, cornerSize = 64), Bitmap.CompressFormat.JPEG)
        val portrait = TestImages.encode(TestImages.cornered(300, 4_000, Color.BLUE, Color.RED, cornerSize = 64), Bitmap.CompressFormat.JPEG)

        eachPath { reencoder ->
            listOf(landscape to (2_560 to 192), portrait to (192 to 2_560)).forEach { (source, size) ->
                // When
                val (outcome, output) = reencode(reencoder, source)

                // Then
                val reencoded = outcome as ReencodeOutcome.Reencoded
                assertEquals(size, reencoded.width to reencoded.height)
                val decoded = BitmapFactory.decodeByteArray(output, 0, output.size)
                assertEquals(size, decoded.width to decoded.height)
                assertRed(decoded.getPixel(8, 8))
                reencoded.close()
            }
        }
    }

    @Test
    fun `should keep the chat geometry as it was, explicit or by default`() {
        // Given - a photo larger than 2 560, and one smaller
        val large = TestImages.encode(TestImages.gradient(3_000, 2_000), Bitmap.CompressFormat.JPEG)
        val small = TestImages.encode(TestImages.gradient(400, 300), Bitmap.CompressFormat.JPEG)

        eachPath { reencoder ->
            listOf(large to (2_560 to 1_707), small to (400 to 300)).forEach { (source, size) ->
                // When
                val explicit = reencoder.reencode(ByteArrayInputStream(source), source.size.toLong(), ImageGeometry.Chat) as ReencodeOutcome.Reencoded
                val byDefault = reencoder.reencode(ByteArrayInputStream(source), source.size.toLong()) as ReencodeOutcome.Reencoded

                // Then - brought down, never up, never cropped
                assertEquals(size, explicit.width to explicit.height)
                assertEquals(size, byDefault.width to byDefault.height)
                explicit.close()
                byDefault.close()
            }
        }
    }

    // the media quality

    /** A reencoder whose encoder records the quality of each JPEG it is asked for. */
    private fun recording(sdkInt: Int, qualities: MutableList<Int>) = ImageReencoder(
        sdkInt,
        { bitmap, format, quality, output ->
            if (format == Bitmap.CompressFormat.JPEG) qualities += quality
            bitmap.compress(format, quality, output)
        },
        PhotoSizing.MAX_SOURCE_BYTES,
        PhotoSizing.MAX_OUTPUT_BYTES,
    )

    @Test
    fun `should write a standard photo at JPEG quality 82, by default and when asked`() {
        val source = TestImages.encode(TestImages.gradient(400, 300), Bitmap.CompressFormat.JPEG)
        listOf(Build.VERSION.SDK_INT, Build.VERSION_CODES.O).forEach { sdk ->
            val qualities = mutableListOf<Int>()
            val reencoder = recording(sdk, qualities)

            (reencoder.reencode(ByteArrayInputStream(source), source.size.toLong()) as ReencodeOutcome.Reencoded).close()
            (reencoder.reencode(ByteArrayInputStream(source), source.size.toLong(), ImageGeometry.Chat, MediaQuality.STANDARD) as ReencodeOutcome.Reencoded).close()

            assertEquals("sdk $sdk", listOf(82, 82), qualities)
        }
    }

    @Test
    fun `should write an HD photo at JPEG quality 92`() {
        val source = TestImages.encode(TestImages.gradient(400, 300), Bitmap.CompressFormat.JPEG)
        listOf(Build.VERSION.SDK_INT, Build.VERSION_CODES.O).forEach { sdk ->
            val qualities = mutableListOf<Int>()

            (recording(sdk, qualities).reencode(ByteArrayInputStream(source), source.size.toLong(), ImageGeometry.Chat, MediaQuality.HD) as ReencodeOutcome.Reencoded).close()

            assertEquals("sdk $sdk", listOf(92), qualities)
        }
    }

    @Test
    fun `should bring an HD photo's long edge to 3 840 px and a standard one's to 2 560, never up`() {
        val large = TestImages.encode(TestImages.gradient(4_000, 3_000), Bitmap.CompressFormat.JPEG)
        val medium = TestImages.encode(TestImages.gradient(3_000, 2_000), Bitmap.CompressFormat.JPEG)
        eachPath { reencoder ->
            listOf(
                Triple(large, MediaQuality.HD, 3_840 to 2_880),
                Triple(large, MediaQuality.STANDARD, 2_560 to 1_920),
                // A picture within the HD edge keeps its size, one within the standard edge too
                Triple(medium, MediaQuality.HD, 3_000 to 2_000),
                Triple(medium, MediaQuality.STANDARD, 2_560 to 1_707),
            ).forEach { (source, quality, size) ->
                val outcome = reencoder.reencode(ByteArrayInputStream(source), source.size.toLong(), ImageGeometry.Chat, quality) as ReencodeOutcome.Reencoded

                assertEquals("$quality", size, outcome.width to outcome.height)
                outcome.close()
            }
        }
    }

    @Test
    fun `should drop what a camera adds to a JPEG at HD as at standard`() {
        val source = TestImages.cameraJpeg(TestImages.cornered(64, 48, Color.BLUE, Color.RED), TestImages.ORIENTATION_ROTATE_90)
        eachPath { reencoder ->
            val outcome = reencoder.reencode(ByteArrayInputStream(source), source.size.toLong(), ImageGeometry.Chat, MediaQuality.HD) as ReencodeOutcome.Reencoded
            val output = outcome.encoded.inputStream().readBytes()

            assertEquals(48 to 64, outcome.width to outcome.height)
            assertEquals(GuardResult.Clean, ContainerMetadataGuard.checkImage(output))
            assertNull(ExifInterface(ByteArrayInputStream(output)).latLong)
            assertFalse(output.contentEquals(source))
            outcome.close()
        }
    }

    @Test
    fun `should give a whistle photo the whistle geometry and quality 82 whatever the level asked for`() {
        val source = TestImages.encode(TestImages.gradient(4_000, 3_000), Bitmap.CompressFormat.JPEG)
        val qualities = mutableListOf<Int>()

        val outcome = recording(Build.VERSION.SDK_INT, qualities).reencode(ByteArrayInputStream(source), source.size.toLong(), ImageGeometry.Whistle, MediaQuality.HD) as ReencodeOutcome.Reencoded

        assertEquals(2_048 to 1_536, outcome.width to outcome.height)
        assertEquals(listOf(82), qualities)
        outcome.close()
    }

    @Test
    fun `should refuse an HD photo that comes to more than the cap, as a standard one does`() {
        val source = TestImages.encode(TestImages.gradient(4_000, 3_000), Bitmap.CompressFormat.JPEG)

        val outcome = reencoder(maxOutputBytes = 1_000).reencode(ByteArrayInputStream(source), source.size.toLong(), ImageGeometry.Chat, MediaQuality.HD)

        assertEquals(ReencodeOutcome.Refused(ReencodeRefusal.OUTPUT_TOO_LARGE), outcome)
    }

    // the whistle geometry

    @Test
    fun `should bring every whistle photo to a long edge of exactly 2 048, up or down, and its short edge to a multiple of 64`() {
        // The source as shown, and the output: a camera photo, a phone screenshot in portrait, a small
        // landscape picture, a square, and the same screenshot in landscape
        val cases = listOf(
            (4_000 to 3_000) to (2_048 to 1_536),
            (1_170 to 2_532) to (896 to 2_048),
            (300 to 200) to (2_048 to 1_344),
            (100 to 100) to (2_048 to 2_048),
            (2_532 to 1_170) to (2_048 to 896),
        )
        cases.forEach { (source, expected) ->
            val bytes = TestImages.encode(TestImages.gradient(source.first, source.second), Bitmap.CompressFormat.JPEG)

            eachPath { reencoder ->
                // When
                val (outcome, output) = reencode(reencoder, bytes, geometry = ImageGeometry.Whistle)

                // Then - the outcome and the bytes agree, and the bytes are clean
                val reencoded = outcome as ReencodeOutcome.Reencoded
                assertEquals("$source", expected, reencoded.width to reencoded.height)
                val decoded = BitmapFactory.decodeByteArray(output, 0, output.size)
                assertEquals("$source", expected, decoded.width to decoded.height)
                assertEquals(0, minOf(decoded.width, decoded.height) % 64)
                assertEquals(GuardResult.Clean, ContainerMetadataGuard.checkImage(output))
                reencoded.close()
            }
        }
    }

    @Test
    fun `should centre-crop a whistle photo's short edge and keep its aspect`() {
        // Given - 300 x 206 with a red square of 40 in its middle: scaled to 2 048 x 1 406, the crop takes 31 rows off the top and the bottom
        val bitmap = Bitmap.createBitmap(300, 206, Bitmap.Config.ARGB_8888).apply {
            eraseColor(Color.BLUE)
            setPixels(IntArray(40 * 40) { Color.RED }, 0, 40, 130, 83, 40, 40)
        }
        val source = TestImages.encode(bitmap, Bitmap.CompressFormat.PNG)

        eachPath { reencoder ->
            // When
            val (outcome, output) = reencode(reencoder, source, geometry = ImageGeometry.Whistle)

            // Then - 2 048 x 1 344
            val decoded = BitmapFactory.decodeByteArray(output, 0, output.size)
            assertEquals(2_048 to 1_344, decoded.width to decoded.height)
            // ...the square still square, about 273 px, so the picture was cropped and not squeezed
            val across = (0 until decoded.width).count { isRed(decoded.getPixel(it, decoded.height / 2)) }
            val down = (0 until decoded.height).count { isRed(decoded.getPixel(decoded.width / 2, it)) }
            assertTrue("$across x $down", across in 266..280 && down in 266..280 && kotlin.math.abs(across - down) <= 4)
            // ...and still in the middle
            val top = (0 until decoded.height).first { isRed(decoded.getPixel(decoded.width / 2, it)) }
            val bottom = (0 until decoded.height).last { isRed(decoded.getPixel(decoded.width / 2, it)) }
            assertTrue("$top..$bottom", kotlin.math.abs((top + bottom) / 2 - decoded.height / 2) <= 3)
            (outcome as ReencodeOutcome.Reencoded).close()
        }
    }

    @Test
    fun `should apply a camera photo's orientation before the whistle geometry`() {
        // Given - 64 x 48 stored, shown turned 90° clockwise: 48 x 64 as shown
        val source = TestImages.cameraJpeg(TestImages.cornered(64, 48, Color.BLUE, Color.RED), TestImages.ORIENTATION_ROTATE_90)

        eachPath { reencoder ->
            // When
            val (outcome, output) = reencode(reencoder, source, geometry = ImageGeometry.Whistle)

            // Then - portrait, 1 536 x 2 048, the red corner at the top right
            val decoded = BitmapFactory.decodeByteArray(output, 0, output.size)
            assertEquals(1_536 to 2_048, decoded.width to decoded.height)
            assertRed(decoded.getPixel(decoded.width - 40, 40))
            assertBlue(decoded.getPixel(40, 40))
            assertEquals(GuardResult.Clean, ContainerMetadataGuard.checkImage(output))
            (outcome as ReencodeOutcome.Reencoded).close()
        }
    }

    @Test
    fun `should refuse a whistle photo too narrow for a short edge of 64`() {
        // Given - 4 000 x 100: at a long edge of 2 048 the short one comes to 51
        val source = TestImages.encode(TestImages.gradient(4_000, 100), Bitmap.CompressFormat.JPEG)

        eachPath { reencoder ->
            // When
            val (outcome, _) = reencode(reencoder, source, geometry = ImageGeometry.Whistle)

            // Then
            assertEquals(ReencodeOutcome.Refused(ReencodeRefusal.TOO_NARROW), outcome)
        }
    }

    @Test
    fun `should give the whistle box its exact scale and centred crop`() {
        assertEquals(OutputBox(2_048, 1_406, 2_048, 1_344), PhotoSizing.boxOf(300, 206, ImageGeometry.Whistle))
        assertEquals(31, OutputBox(2_048, 1_406, 2_048, 1_344).cropTop)
        assertEquals(0, OutputBox(2_048, 1_406, 2_048, 1_344).cropLeft)
        assertEquals(OutputBox(946, 2_048, 896, 2_048), PhotoSizing.boxOf(1_170, 2_532, ImageGeometry.Whistle))
        assertEquals(25, OutputBox(946, 2_048, 896, 2_048).cropLeft)
        // Exactly one step of 64, and just under it
        assertEquals(OutputBox(2_048, 64, 2_048, 64), PhotoSizing.boxOf(3_200, 100, ImageGeometry.Whistle))
        assertNull(PhotoSizing.boxOf(4_000, 100, ImageGeometry.Whistle))
        // The chat box: down to 2 560, never up, never cropped
        assertEquals(OutputBox(2_560, 1_707, 2_560, 1_707), PhotoSizing.boxOf(3_000, 2_000, ImageGeometry.Chat))
        assertEquals(OutputBox(400, 300, 400, 300), PhotoSizing.boxOf(400, 300, ImageGeometry.Chat))
    }

    @Test
    fun `should choose the geometry from the conversation, the whistle one when it is not known`() {
        assertEquals(ImageGeometry.Chat, ImageGeometry.forConversation(com.nyx.nyxchat.domain.model.ConversationType.DIRECT))
        assertEquals(ImageGeometry.Chat, ImageGeometry.forConversation(com.nyx.nyxchat.domain.model.ConversationType.GROUP))
        assertEquals(ImageGeometry.Whistle, ImageGeometry.forConversation(com.nyx.nyxchat.domain.model.ConversationType.WHISTLE))
        assertEquals(ImageGeometry.Whistle, ImageGeometry.forConversation(null))
    }

    @Test
    fun `should read a source longer than its provider said`() {
        // Given - a provider that under-reports the size
        val source = TestImages.encode(TestImages.gradient(400, 300), Bitmap.CompressFormat.JPEG)

        eachPath { reencoder ->
            // When
            val (outcome, _) = reencode(reencoder, source, sizeHint = 10)

            // Then
            assertEquals(400 to 300, (outcome as ReencodeOutcome.Reencoded).let { it.width to it.height })
            outcome.close()
        }
    }

    @Test
    fun `should refuse a header over 100 MP before allocating its pixels`() {
        // Given - headers written byte by byte; no pixel data of that size exists
        val headers = listOf(TestJpeg.header(10_001, 10_000), TestPng.header(10_000, 10_001), TestJpeg.header(65_000, 1_539))

        eachPath { reencoder ->
            headers.forEach { header ->
                // When
                val (outcome, output) = reencode(reencoder, header)

                // Then - refused for its pixels, not as undecodable
                assertEquals(ReencodeOutcome.Refused(ReencodeRefusal.TOO_MANY_PIXELS), outcome)
                assertEquals(0, output.size)
            }
        }
    }

    @Test
    fun `should not refuse a header of exactly 100 MP for its pixels`() {
        eachPath { reencoder ->
            val (outcome, _) = reencode(reencoder, TestJpeg.header(10_000, 10_000))

            assertNotEquals(ReencodeOutcome.Refused(ReencodeRefusal.TOO_MANY_PIXELS), outcome)
        }
    }

    @Test
    fun `should refuse a source over its byte cap`() {
        // Given - a cap of 1 000 bytes, a JPEG over it, and a provider that says so or says nothing
        val source = TestImages.encode(TestImages.gradient(200, 150), Bitmap.CompressFormat.JPEG)
        assertTrue(source.size > 1_000)
        val capped = listOf(reencoder(maxSourceBytes = 1_000), reencoder(sdkInt = Build.VERSION_CODES.O, maxSourceBytes = 1_000))

        capped.forEach { reencoder ->
            listOf(source.size.toLong(), null).forEach { hint ->
                // When
                val outcome = reencoder.reencode(ByteArrayInputStream(source), hint)

                // Then
                assertEquals(ReencodeOutcome.Refused(ReencodeRefusal.SOURCE_TOO_LARGE), outcome)
            }
        }
    }

    @Test
    fun `should refuse an output over its cap`() {
        val source = TestImages.encode(TestImages.gradient(200, 150), Bitmap.CompressFormat.JPEG)
        val capped = listOf(reencoder(maxOutputBytes = 500), reencoder(sdkInt = Build.VERSION_CODES.O, maxOutputBytes = 500))

        capped.forEach { reencoder ->
            val outcome = reencoder.reencode(ByteArrayInputStream(source), source.size.toLong())

            assertEquals(ReencodeOutcome.Refused(ReencodeRefusal.OUTPUT_TOO_LARGE), outcome)
        }
    }

    // memory only

    @Test
    fun `should hold the output in memory, and zero it and recycle the bitmap once closed`() {
        // Given
        val source = TestImages.encode(TestImages.gradient(400, 300), Bitmap.CompressFormat.JPEG)

        eachPath { reencoder ->
            // When
            val reencoded = reencoder.reencode(ByteArrayInputStream(source), source.size.toLong()) as ReencodeOutcome.Reencoded
            val encoded = reencoded.encoded
            val written = encoded.inputStream().readBytes()

            // Then - the whole JPEG
            assertEquals(written.size, encoded.size)
            assertEquals(listOf(0xFF, 0xD8, 0xFF), written.take(3).map { it.toInt() and 0xFF })
            assertEquals(GuardResult.Clean, ContainerMetadataGuard.checkImage(written))
            // ...and once closed, nothing left of it
            reencoded.close()
            assertTrue(reencoded.raster.toBitmap().isRecycled)
            assertTrue(encoded.inputStream().readBytes().all { it == 0.toByte() })
        }
    }

    // other still formats

    @Test
    fun `should re-encode a still GIF as a JPEG without its comment`() {
        // Given - 32 x 24, blue with a red corner, and a comment extension
        val source = TestImages.gif(32, 24, cornerSize = 8)
        assertTrue(String(source, Charsets.US_ASCII).contains(TestImages.USER_COMMENT))

        eachPath { reencoder ->
            // When
            val (outcome, output) = reencode(reencoder, source)

            // Then
            val reencoded = outcome as ReencodeOutcome.Reencoded
            assertEquals(32 to 24, reencoded.width to reencoded.height)
            assertEquals(GuardResult.Clean, ContainerMetadataGuard.checkImage(output))
            assertFalse(String(output, Charsets.US_ASCII).contains(TestImages.USER_COMMENT))
            val decoded = BitmapFactory.decodeByteArray(output, 0, output.size)
            assertEquals(32 to 24, decoded.width to decoded.height)
            assertRed(decoded.getPixel(2, 2))
            assertBlue(decoded.getPixel(28, 20))
            reencoded.close()
        }
    }

    @Test
    fun `should re-encode a still WebP as a JPEG without its EXIF`() {
        // Given - an extended WebP whose EXIF chunk carries GPS, a comment and a thumbnail
        val bitmap = TestImages.cornered(64, 48, Color.BLUE, Color.RED)
        val exifSegment = TestImages.exifSegment(ExifInterface.ORIENTATION_NORMAL, TestImages.encode(TestImages.gradient(16, 12), Bitmap.CompressFormat.JPEG, 50))
        // The segment's marker, length and "Exif\0\0" left out: a WebP holds the TIFF structure
        val source = TestImages.webpWithExif(TestImages.encode(bitmap, Bitmap.CompressFormat.WEBP_LOSSY, 95), 64, 48, exifSegment.copyOfRange(10, exifSegment.size))
        assertTrue(String(source, Charsets.US_ASCII).contains(TestImages.USER_COMMENT))

        eachPath { reencoder ->
            // When
            val (outcome, output) = reencode(reencoder, source)

            // Then
            val reencoded = outcome as ReencodeOutcome.Reencoded
            assertEquals("image/jpeg", reencoded.mediaType)
            assertEquals(64 to 48, reencoded.width to reencoded.height)
            assertEquals(GuardResult.Clean, ContainerMetadataGuard.checkImage(output))
            assertFalse(String(output, Charsets.US_ASCII).contains(TestImages.USER_COMMENT))
            assertNull(ExifInterface(ByteArrayInputStream(output)).latLong)
            val decoded = BitmapFactory.decodeByteArray(output, 0, output.size)
            assertRed(decoded.getPixel(4, 4))
            assertBlue(decoded.getPixel(59, 43))
            reencoded.close()
        }
    }

    @Test
    fun `should take an HEIF or an AVIF to the decoder, refusing one it cannot read as undecodable`() {
        // Given - an HEIC and an AVIF whose brand is right and whose boxes are not
        val tail = ByteArray(10_000) { (it * 31).toByte() }
        val sources = listOf(
            byteArrayOf(0, 0, 0, 0x18) + "ftypheic".toByteArray() + tail,
            byteArrayOf(0, 0, 0, 0x18) + "ftypavif".toByteArray() + tail,
        )

        eachPath { reencoder ->
            sources.forEach { source ->
                // When
                val counted = CountingCopy(source)
                val outcome = reencoder.reencode(counted, source.size.toLong())

                // Then - read in full for the decoder, not turned away by its format
                assertEquals(ReencodeOutcome.Refused(ReencodeRefusal.UNDECODABLE), outcome)
                assertEquals(source.size, counted.bytesRead)
            }
        }
    }

    // not an image

    @Test
    fun `should refuse what is not a still image format as not an image, reading only its head`() {
        // Given - a PDF, an MP4, a ZIP, an SVG and plain text, each far longer than the sniffer's head
        val tail = ByteArray(100_000)
        val sources = listOf(
            "%PDF-1.7\n".toByteArray() + tail,
            byteArrayOf(0, 0, 0, 0x18) + "ftypisom".toByteArray() + tail,
            byteArrayOf(0x50, 0x4B, 0x03, 0x04) + tail,
            "<svg xmlns=\"http://www.w3.org/2000/svg\">".toByteArray() + tail,
            "Taken at home, 44 49 N".toByteArray() + ByteArray(100_000) { 0x20 },
        )

        eachPath { reencoder ->
            sources.forEach { source ->
                // When
                val counted = CountingCopy(source)
                val outcome = reencoder.reencode(counted, source.size.toLong())

                // Then
                assertEquals(ReencodeOutcome.Refused(ReencodeRefusal.NOT_AN_IMAGE), outcome)
                assertTrue("read ${counted.bytesRead}", counted.bytesRead <= 4_096)
            }
        }
    }

    @Test
    fun `should refuse an animated GIF, WebP or PNG as animated`() {
        // Given - a GIF of two frames, a WebP with ANIM and two ANMF frames, and a PNG with an acTL chunk before its image data
        val png = TestImages.encode(TestImages.cornered(16, 16, Color.BLUE, Color.RED, cornerSize = 4), Bitmap.CompressFormat.PNG)
        val stillWebp = TestImages.encode(TestImages.cornered(16, 16, Color.BLUE, Color.RED, cornerSize = 4), Bitmap.CompressFormat.WEBP_LOSSY)
        val animated = listOf(
            TestImages.gif(16, 16, frames = 2),
            TestImages.animatedWebp(stillWebp, 16, 16),
            TestImages.withChunkAfterIhdr(png, "acTL", ByteBuffer.allocate(8).putInt(2).putInt(0).array()),
        )

        eachPath { reencoder ->
            animated.forEach { source ->
                val (outcome, _) = reencode(reencoder, source)

                assertEquals(ReencodeOutcome.Refused(ReencodeRefusal.ANIMATED), outcome)
            }
        }
    }

    @Test
    fun `should refuse bytes that start like a JPEG but are not one as undecodable`() {
        val broken = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xD9.toByte()) + ByteArray(16)

        eachPath { reencoder ->
            val (outcome, output) = reencode(reencoder, broken)

            assertEquals(ReencodeOutcome.Refused(ReencodeRefusal.UNDECODABLE), outcome)
            assertEquals(0, output.size)
        }
    }

    private enum class Corner(val x: (Int) -> Int, val y: (Int) -> Int) {
        TOP_LEFT({ 4 }, { 4 }),
        TOP_RIGHT({ it - 5 }, { 4 }),
        BOTTOM_RIGHT({ it - 5 }, { it - 5 }),
        BOTTOM_LEFT({ 4 }, { it - 5 }),
    }

    private fun reencoder(
        sdkInt: Int = Build.VERSION.SDK_INT,
        maxSourceBytes: Int = PhotoSizing.MAX_SOURCE_BYTES,
        maxOutputBytes: Int = PhotoSizing.MAX_OUTPUT_BYTES,
    ) = ImageReencoder(sdkInt, ImageReencoder.PLATFORM_ENCODER, maxSourceBytes, maxOutputBytes)

    /** Runs [block] once for each decode path, naming the path in a failure. */
    private fun eachPath(block: (ImageReencoder) -> Unit) {
        paths.forEach { (name, reencoder) ->
            try {
                block(reencoder)
            } catch (failure: AssertionError) {
                throw AssertionError("$name: ${failure.message}", failure)
            }
        }
    }

    /** Re-encodes [source]; the outcome and a copy of what it encoded, empty when it was refused. */
    private fun reencode(reencoder: ImageReencoder, source: ByteArray, sizeHint: Long? = source.size.toLong(), geometry: ImageGeometry = ImageGeometry.Chat): Pair<ReencodeOutcome, ByteArray> {
        val outcome = reencoder.reencode(ByteArrayInputStream(source), sizeHint, geometry)
        return outcome to ((outcome as? ReencodeOutcome.Reencoded)?.encoded?.inputStream()?.readBytes() ?: ByteArray(0))
    }

    /** An RGB PNG, colour type 2: no alpha channel, every pixel the same grey. */
    private fun rgbPng(width: Int, height: Int): ByteArray {
        val raw = ByteArray(height * (1 + 3 * width)) { index -> if (index % (1 + 3 * width) == 0) 0 else 0x40 }
        val ihdr = ByteBuffer.allocate(13).putInt(width).putInt(height).put(8).put(2).put(0).put(0).put(0).array()
        val deflater = java.util.zip.Deflater().apply {
            setInput(raw)
            finish()
        }
        val buffer = ByteArray(raw.size + 64)
        val length = deflater.deflate(buffer)
        deflater.end()
        return byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A) +
            TestImages.chunk("IHDR", ihdr) + TestImages.chunk("IDAT", buffer.copyOf(length)) + TestImages.chunk("IEND", ByteArray(0))
    }

    private fun isRed(pixel: Int) = Color.red(pixel) > 180 && Color.blue(pixel) < 90

    private fun assertRed(pixel: Int, what: String = "") {
        assertTrue("$what: not red: ${Integer.toHexString(pixel)}", Color.red(pixel) > 180 && Color.blue(pixel) < 90)
    }

    private fun assertBlue(pixel: Int, what: String = "") {
        assertTrue("$what: not blue: ${Integer.toHexString(pixel)}", Color.blue(pixel) > 180 && Color.red(pixel) < 90)
    }

    /** [bytes] as a stream that counts how many of them were read. */
    private class CountingCopy(bytes: ByteArray) : ByteArrayInputStream(bytes) {
        val bytesRead get() = pos
    }
}
