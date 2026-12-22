package com.nyx.nyxchat.domain.qr

/** Reads the QR code in a still picture, for a code that arrives as an image instead of a camera frame. */
interface QrImageDecoder {
    /**
     * @param argb [width] × [height] pixels, row by row, as 0xAARRGGBB.
     * @return the code's text, or null when the picture holds none.
     */
    fun decode(argb: IntArray, width: Int, height: Int): String?
}
