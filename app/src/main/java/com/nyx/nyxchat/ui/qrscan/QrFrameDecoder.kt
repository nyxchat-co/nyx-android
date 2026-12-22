package com.nyx.nyxchat.ui.qrscan

import android.graphics.Rect
import androidx.camera.core.ImageProxy
import zxingcpp.BarcodeReader

/** The zxing-cpp settings for one frame; the wrapper's own defaults leave every `try` option off. */
internal fun qrScanOptions(binarizer: BarcodeReader.Binarizer, denoise: Boolean) = BarcodeReader.Options().apply {
    formats = setOf(BarcodeReader.Format.QR_CODE)
    tryHarder = true
    tryInvert = true
    tryDownscale = true
    tryDenoise = denoise
    this.binarizer = binarizer
}

class QrFrameDecoder {

    private val reader = BarcodeReader()
    private var frames = 0
    private var misses = 0

    /**
     * A code is held in the middle of the view, so the centred square is tried on every frame and the
     * whole frame on every [FULL_FRAME_EVERY]th one, the first included. Each failed frame switches
     * the binarizer, and every [DENOISE_EVERY]th one also denoises, which costs more time.
     */
    fun decode(frame: ImageProxy): String? {
        val original = Rect(frame.cropRect)
        try {
            reader.options = qrScanOptions(
                binarizer = if (misses % 2 == 0) BarcodeReader.Binarizer.LOCAL_AVERAGE else BarcodeReader.Binarizer.GLOBAL_HISTOGRAM,
                denoise = misses % DENOISE_EVERY == DENOISE_EVERY - 1,
            )
            val side = minOf(frame.width, frame.height) * CENTER_PERCENT / 100
            val left = (frame.width - side) / 2
            val top = (frame.height - side) / 2
            val found = read(frame, Rect(left, top, left + side, top + side))
                ?: if (frames++ % FULL_FRAME_EVERY == 0) read(frame, Rect(0, 0, frame.width, frame.height)) else null
            misses = if (found == null) misses + 1 else 0
            return found
        } finally {
            frame.setCropRect(original)
        }
    }

    private fun read(frame: ImageProxy, area: Rect): String? = try {
        frame.setCropRect(area)
        reader.read(frame).firstOrNull()?.text
    } catch (_: RuntimeException) {
        // A crafted code can make the decoder throw; it is not a code
        null
    }
}

private const val CENTER_PERCENT = 80
private const val FULL_FRAME_EVERY = 3
private const val DENOISE_EVERY = 3
