package com.nyx.nyxchat.data.qr

import android.graphics.Color
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.ResultMetadataType
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import com.nyx.nyxchat.TestNyxChatApplication
import com.nyx.nyxchat.ui.common.toBitmap
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class)
class QrCodeGeneratorTest {

    // The screens draw the bitmap as it is, on a white square. A single colour here, or modules
    // that are not dark on light, would show a blank code.
    @Test
    fun `rendered code has opaque dark modules on a light background`() = runTest {
        val bitmap = QrCodeGenerator().render("payload", 200).toBitmap(UnconfinedTestDispatcher(testScheduler))
        val pixels = IntArray(bitmap.width * bitmap.height).also { bitmap.getPixels(it, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height) }
        assertTrue(pixels.all { Color.alpha(it) == 255 })
        assertTrue(pixels.any { it == Color.BLACK })
        assertTrue(pixels.any { it == Color.WHITE })
    }

    // Level L and a four module margin are what a camera reading another screen needs: fewer modules, and a
    // margin the finder detection can rely on
    @Test
    fun `code is level L with a four module quiet zone`() {
        val matrix = QrCodeGenerator().encode("payload", 400)
        val pixels = IntArray(matrix.width * matrix.height) { if (matrix.get(it % matrix.width, it / matrix.width)) Color.BLACK else Color.WHITE }

        val firstDark = (0 until matrix.width).first { matrix.get(it, it) }
        val finderRun = (firstDark until matrix.width).takeWhile { matrix.get(it, firstDark) }.size
        assertEquals(QrCodeGenerator.QUIET_ZONE_MODULES, firstDark / (finderRun / 7))

        val decoded = QRCodeReader().decode(
            BinaryBitmap(HybridBinarizer(RGBLuminanceSource(matrix.width, matrix.height, pixels))),
            mapOf(DecodeHintType.PURE_BARCODE to true),
        )
        assertEquals("payload", decoded.text)
        assertEquals("L", decoded.resultMetadata[ResultMetadataType.ERROR_CORRECTION_LEVEL])
    }
}
