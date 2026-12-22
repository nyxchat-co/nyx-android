package com.nyx.nyxchat.ui.qrscan

import android.graphics.Bitmap
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.nyx.nyxchat.data.qr.QrCodeGenerator
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import zxingcpp.BarcodeReader

/**
 * The scanner reads what a phone camera makes of another phone's screen: few pixels per module, soft
 * edges, and a flat contrast. The native decoder cannot load in a unit test, so this runs on a device.
 */
@RunWith(AndroidJUnit4::class)
class QrDecodeDegradedTest {

    // The shape and size of a contact code, with made-up key material
    private val contact = buildString {
        val alphabet = "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789-_"
        fun key(length: Int) = String(CharArray(length) { alphabet[(it * 7 + it / 5) % alphabet.length] })
        append("""{"did":"did:peer:2.Ez6LS${key(404)}","nonce":"9f86d081884c7d659a2feaa0c55ad015","name":"Test","rk":""")
        append("""{"ik":"${key(43)}","otk":"${key(43)}","caps":3,"kh":"${key(43)}"}}""")
    }

    private fun scan(pixelsPerModule: Int, blurRadius: Int, dark: Int, light: Int): String? {
        val generator = QrCodeGenerator()
        val modules = generator.encode(contact, 0).width
        val code = generator.generateQrCode(contact, sizePixels = modules * pixelsPerModule)
        val width = 640
        val height = 480
        val luma = IntArray(width * height) { (dark + light) / 2 }
        val left = (width - code.width) / 2
        val top = (height - code.height) / 2
        val pixels = IntArray(code.width * code.height).also { code.getPixels(it, 0, code.width, 0, 0, code.width, code.height) }
        for (y in 0 until code.height) {
            for (x in 0 until code.width) {
                luma[(top + y) * width + left + x] = if ((pixels[y * code.width + x] and 0xFF) < 0x80) dark else light
            }
        }
        val frame = Bitmap.createBitmap(blur(luma, width, height, blurRadius), width, height, Bitmap.Config.ARGB_8888)
        val reader = BarcodeReader(qrScanOptions(BarcodeReader.Binarizer.LOCAL_AVERAGE, denoise = false))
        return reader.read(frame).firstOrNull()?.text
    }

    /** A box blur of [radius] pixels as ARGB grey. */
    private fun blur(luma: IntArray, width: Int, height: Int, radius: Int): IntArray = IntArray(width * height) { index ->
        val x = index % width
        val y = index / width
        var sum = 0
        var count = 0
        for (dy in -radius..radius) {
            for (dx in -radius..radius) {
                sum += luma[(y + dy).coerceIn(0, height - 1) * width + (x + dx).coerceIn(0, width - 1)]
                count++
            }
        }
        val grey = sum / count
        0xFF shl 24 or (grey shl 16) or (grey shl 8) or grey
    }

    @Test
    fun two_pixels_per_module_decodes() {
        assertEquals(contact, scan(pixelsPerModule = 2, blurRadius = 0, dark = 20, light = 235))
    }

    @Test
    fun low_contrast_two_pixels_per_module_decodes() {
        assertEquals(contact, scan(pixelsPerModule = 2, blurRadius = 0, dark = 95, light = 160))
    }

    @Test
    fun blurred_low_contrast_code_decodes() {
        assertEquals(contact, scan(pixelsPerModule = 3, blurRadius = 1, dark = 95, light = 160))
    }
}
