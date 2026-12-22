package com.nyx.nyxchat.data.qr

import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.LuminanceSource
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.ReaderException
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import com.nyx.nyxchat.domain.qr.QrImageDecoder
import javax.inject.Inject

/** Reads the QR code in a pasted or dropped picture with the ZXing core reader, a light code on a dark ground included. */
class DesktopQrImageDecoder @Inject constructor() : QrImageDecoder {
    override fun decode(argb: IntArray, width: Int, height: Int): String? {
        require(argb.size >= width.toLong() * height) { "Fewer pixels than the size says" }
        val source = RGBLuminanceSource(width, height, argb)
        return read(source) ?: read(source.invert())
    }

    private fun read(source: LuminanceSource): String? = try {
        QRCodeReader().decode(BinaryBitmap(HybridBinarizer(source)), HINTS).text
    } catch (e: ReaderException) {
        null
    }

    private companion object {
        val HINTS = mapOf(DecodeHintType.TRY_HARDER to true, DecodeHintType.CHARACTER_SET to "UTF-8")
    }
}
