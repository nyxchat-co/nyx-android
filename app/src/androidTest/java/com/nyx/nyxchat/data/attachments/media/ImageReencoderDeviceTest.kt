package com.nyx.nyxchat.data.attachments.media

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Gainmap
import android.graphics.ImageDecoder
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.exifinterface.media.ExifInterface
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer

/**
 * [ImageReencoder] and [Thumbnailer] on a device (`docs/protocols/attachments.md`, "On the device" "Android
 * instrumented"), for what the host's native graphics cannot run: an HEIC decodes only through the
 * platform's HEIF decoder (API 28+), and only a device build of `Bitmap.compress` writes the gain
 * map of an Ultra HDR bitmap back as a JPEG/R (API 34+). Both must come out as a plain JPEG that
 * [ContainerMetadataGuard] passes. Run it on the API 34 Gradle Managed Device.
 */
@RunWith(AndroidJUnit4::class)
class ImageReencoderDeviceTest {

    @SdkSuppress(minSdkVersion = Build.VERSION_CODES.P)
    @Test
    fun reencodes_a_still_heic_into_a_jpeg_without_its_exif() {
        // 64 x 48, blue with a red 16 px corner at the top left, written by macOS ImageIO with an
        // EXIF Make, Model and GPS position
        val heic = InstrumentationRegistry.getInstrumentation().context.assets.open(HEIC_FIXTURE).use { it.readBytes() }
        assertTrue(String(heic, Charsets.ISO_8859_1).contains(FIXTURE_MAKE))

        val reencoded = ImageReencoder().reencode(ByteArrayInputStream(heic), heic.size.toLong()) as ReencodeOutcome.Reencoded
        val jpeg = reencoded.use { it.encoded.inputStream().readBytes() }

        assertEquals("image/jpeg", reencoded.mediaType)
        assertEquals(64 to 48, reencoded.width to reencoded.height)
        assertEquals(GuardResult.Clean, ContainerMetadataGuard.checkImage(jpeg))
        assertFalse(String(jpeg, Charsets.ISO_8859_1).contains(FIXTURE_MAKE))
        val exif = ExifInterface(ByteArrayInputStream(jpeg))
        assertNull(exif.latLong)
        assertNull(exif.getAttribute(ExifInterface.TAG_MAKE))
        assertNull(exif.getAttribute(ExifInterface.TAG_MODEL))
        val decoded = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size)
        assertTrue(Integer.toHexString(decoded.getPixel(4, 4)), Color.red(decoded.getPixel(4, 4)) > 180)
        assertTrue(Integer.toHexString(decoded.getPixel(59, 43)), Color.blue(decoded.getPixel(59, 43)) > 180)
    }

    @SdkSuppress(minSdkVersion = Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
    @Test
    fun drops_the_gain_map_of_an_ultra_hdr_jpeg_from_the_photo_and_its_thumbnail() {
        // An Ultra HDR JPEG as a Pixel's or a Galaxy's camera saves one, written by this device
        val ultraHdr = ultraHdrJpeg(640, 480)
        assumeTrue("this device writes no JPEG/R", ContainerMetadataGuard.checkImage(ultraHdr) is GuardResult.Rejected)
        assumeTrue("this device decodes no gain map", decodesWithGainmap(ultraHdr))

        val reencoded = ImageReencoder().reencode(ByteArrayInputStream(ultraHdr), ultraHdr.size.toLong()) as ReencodeOutcome.Reencoded

        reencoded.use { photo ->
            assertEquals("image/jpeg", photo.mediaType)
            assertFalse(photo.raster.toBitmap().hasGainmap())
            assertEquals(GuardResult.Clean, photo.encoded.inputStream().use { ContainerMetadataGuard.checkImage(it) })
            val thumbnail = Thumbnailer().thumbnail(photo.raster) as ThumbnailOutcome.Made
            assertEquals(GuardResult.Clean, ContainerMetadataGuard.checkImage(thumbnail.jpeg))
        }
    }

    /** A [width] × [height] opaque gradient with a gain map of a quarter of its size, compressed as a JPEG. */
    @RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
    private fun ultraHdrJpeg(width: Int, height: Int): ByteArray {
        val base = gradient(width, height)
        val contents = Bitmap.createBitmap(width / 4, height / 4, Bitmap.Config.ALPHA_8).apply { eraseColor(Color.argb(128, 0, 0, 0)) }
        base.gainmap = Gainmap(contents).apply {
            setRatioMax(4f, 4f, 4f)
            setDisplayRatioForFullHdr(4f)
        }
        return ByteArrayOutputStream().also { base.compress(Bitmap.CompressFormat.JPEG, 90, it) }.toByteArray()
    }

    @RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
    private fun decodesWithGainmap(jpeg: ByteArray): Boolean = ImageDecoder.decodeBitmap(ImageDecoder.createSource(ByteBuffer.wrap(jpeg))) { decoder, _, _ ->
        decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
    }.hasGainmap()

    private fun gradient(width: Int, height: Int): Bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).apply {
        val row = IntArray(width)
        for (y in 0 until height) {
            for (x in 0 until width) row[x] = Color.rgb(x * 255 / width, y * 255 / height, 0x80)
            setPixels(row, 0, width, 0, y, width, 1)
        }
    }

    private companion object {
        const val HEIC_FIXTURE = "still_exif_gps.heic"
        const val FIXTURE_MAKE = "NyxTestCam"
    }
}
