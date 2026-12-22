package com.nyx.nyxchat.data.qr

import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.MultiFormatWriter
import com.google.zxing.common.BitMatrix
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import com.nyx.nyxchat.domain.qr.QrCodeRenderer
import com.nyx.nyxchat.domain.qr.QrMatrix
import java.util.BitSet
import javax.inject.Inject
import javax.inject.Singleton

/** Encodes QR codes with the ZXing core library. */
@Singleton
class QrCodeGenerator @Inject constructor() : QrCodeRenderer {

    override fun render(content: String, sizePixels: Int): QrMatrix = try {
        encode(content, sizePixels).toQrMatrix()
    } catch (e: Exception) {
        throw Exception("Failed to generate QR code: ${e.message}", e)
    }

    /**
     * The code with [QUIET_ZONE_MODULES] of light margin, each module a whole number of pixels so
     * the screen shows sharp edges: the largest scale that fits [sizePixels], and at least one.
     */
    internal fun encode(content: String, sizePixels: Int): BitMatrix {
        val hints = hashMapOf<EncodeHintType, Any>(
            EncodeHintType.CHARACTER_SET to "UTF-8",
            EncodeHintType.ERROR_CORRECTION to ERROR_CORRECTION,
            EncodeHintType.MARGIN to QUIET_ZONE_MODULES,
        )
        require(sizePixels >= 0) { "Requested dimensions are too small: ${sizePixels}x$sizePixels" }
        val modules = MultiFormatWriter().encode(content, BarcodeFormat.QR_CODE, 0, 0, hints)
        val scale = maxOf(1, sizePixels / modules.width)
        val scaled = BitMatrix(modules.width * scale)
        for (y in 0 until modules.height) {
            for (x in 0 until modules.width) {
                if (modules.get(x, y)) scaled.setRegion(x * scale, y * scale, scale, scale)
            }
        }
        return scaled
    }

    private fun BitMatrix.toQrMatrix(): QrMatrix {
        val dark = BitSet(width * height)
        for (y in 0 until height) {
            for (x in 0 until width) if (get(x, y)) dark.set(y * width + x)
        }
        return QrMatrix(width, dark)
    }

    internal companion object {
        // L: the contact code is about 650 characters, and every step up in correction adds modules
        // that a phone camera has to resolve from the other screen
        val ERROR_CORRECTION = ErrorCorrectionLevel.L
        const val QUIET_ZONE_MODULES = 4
    }
}
