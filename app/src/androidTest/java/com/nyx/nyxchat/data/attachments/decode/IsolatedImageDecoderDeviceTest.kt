package com.nyx.nyxchat.data.attachments.decode

import android.app.ActivityManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.os.Build
import android.os.Process
import android.os.SystemClock
import android.util.Log
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream

/**
 * The isolated decoder on a device (`docs/protocols/attachments.md`, "On the device"): the real
 * bind, the real isolated process, and a decode through the pipes. The `Application` starts in
 * that process too and has to return early there, or the bind dies before any reply.
 *
 * It logs the round-trip time of one 2 560 px JPEG decode; run it on API 26 and
 * on API 34.
 */
@RunWith(AndroidJUnit4::class)
class IsolatedImageDecoderDeviceTest {

    private val context: Context = ApplicationProvider.getApplicationContext()

    private val decoder = IsolatedImageDecoder(context, Dispatchers.IO)

    @Test
    fun decodes_a_2560_px_jpeg_in_the_isolated_process_to_the_display_size() = runBlocking {
        val jpeg = encode(gradient(2_560, 1_440), Bitmap.CompressFormat.JPEG)

        val started = SystemClock.elapsedRealtime()
        val result = decoder.decode(ImageSource.of(jpeg)!!, DecodeKind.IMAGE, 1_080, 1_920)
        val elapsed = SystemClock.elapsedRealtime() - started
        Log.i(TAG, "isolated decode of a 2 560 px JPEG (${jpeg.size} bytes) on API ${Build.VERSION.SDK_INT}: $elapsed ms, bind included")

        val bitmap = (result as DecodeResult.Decoded).bitmap
        assertEquals(1_080, bitmap.width)
        assertEquals(607, bitmap.height)
        assertTrue("$elapsed ms", elapsed < IsolatedImageDecoder.DECODE_TIMEOUT_MS)
    }

    @Test
    fun decodes_a_png_with_transparency_and_a_jpeg_thumbnail() = runBlocking {
        val png = encode(Bitmap.createBitmap(40, 20, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.TRANSPARENT) }, Bitmap.CompressFormat.PNG)
        val thumbnail = encode(gradient(96, 64), Bitmap.CompressFormat.JPEG, quality = 40)

        val image = decoder.decode(ImageSource.of(png)!!, DecodeKind.IMAGE, 100, 100)
        val thumb = decoder.decode(ImageSource.of(thumbnail)!!, DecodeKind.THUMBNAIL, 128, 128)

        assertEquals(Color.TRANSPARENT, (image as DecodeResult.Decoded).bitmap.getPixel(5, 5))
        assertEquals(96, (thumb as DecodeResult.Decoded).bitmap.width)
    }

    @Test
    fun refuses_a_jpeg_whose_header_names_more_than_16384_px() = runBlocking {
        val jpeg = withFrameSize(encode(gradient(16, 16), Bitmap.CompressFormat.JPEG), width = 20_000, height = 16)

        val result = decoder.decode(ImageSource.of(jpeg)!!, DecodeKind.IMAGE, 1_080, 1_920)

        assertEquals(DecodeResult.Failed(DecodeFailure.REFUSED_DIMENSIONS), result)
    }

    @Suppress("DEPRECATION") // getRunningServices still lists the caller's own services
    @Test
    fun the_decoder_runs_in_an_isolated_process_of_its_own() = runBlocking {
        decoder.decode(ImageSource.of(encode(gradient(8, 8), Bitmap.CompressFormat.JPEG))!!, DecodeKind.IMAGE, 8, 8)

        val services = context.getSystemService(ActivityManager::class.java).getRunningServices(Int.MAX_VALUE)
        val service = services.firstOrNull { it.service.className == IsolatedImageDecoderService::class.java.name }
        assertNotNull("the decoder is not running", service)
        assertTrue(service!!.process, service.process.endsWith(IsolatedProcess.DECODER_PROCESS_SUFFIX))
        assertNotEquals("the decoder runs under the app's own uid", Process.myUid(), service.uid)
        assertNotEquals(Process.myPid(), service.pid)
    }

    private fun gradient(width: Int, height: Int): Bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).apply {
        for (x in 0 until width step 16) for (y in 0 until height step 16) setPixel(x, y, Color.rgb(x % 256, y % 256, (x + y) % 256))
    }

    private fun encode(bitmap: Bitmap, format: Bitmap.CompressFormat, quality: Int = 90): ByteArray = ByteArrayOutputStream().also { bitmap.compress(format, quality, it) }.toByteArray()

    /** [jpeg] with its baseline frame header rewritten to name [width] × [height]. */
    private fun withFrameSize(jpeg: ByteArray, width: Int, height: Int): ByteArray {
        val copy = jpeg.copyOf()
        val sof = (2 until copy.size - 9).first { copy[it] == 0xFF.toByte() && copy[it + 1] == 0xC0.toByte() }
        copy[sof + 5] = (height shr 8).toByte()
        copy[sof + 6] = height.toByte()
        copy[sof + 7] = (width shr 8).toByte()
        copy[sof + 8] = width.toByte()
        return copy
    }

    private companion object {
        const val TAG = "IsolatedDecoderTest"
    }
}
