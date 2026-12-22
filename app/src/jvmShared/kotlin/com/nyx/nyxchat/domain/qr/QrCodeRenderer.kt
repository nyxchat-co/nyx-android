package com.nyx.nyxchat.domain.qr

/** Encodes text as a QR code. */
interface QrCodeRenderer {
    /**
     * @param content The text to encode.
     * @param sizePixels The side to aim for. Each module is a whole number of pixels, so the code is the largest
     *   that fits, or its own width if that is larger.
     * @throws Exception when encoding fails.
     */
    fun render(content: String, sizePixels: Int): QrMatrix
}
