package com.nyx.nyxchat.domain.qr

import java.util.BitSet

/** A square QR code, a pixel to a cell, quiet zone included. A set cell is dark. */
class QrMatrix(val side: Int, private val dark: BitSet) {
    operator fun get(x: Int, y: Int): Boolean = dark[y * side + x]
}
