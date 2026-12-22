package com.nyx.nyxchat.ui.common

import android.graphics.Bitmap
import android.graphics.Color
import com.nyx.nyxchat.domain.qr.QrMatrix
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext

/** The code as black modules on white, which is how the screens draw it, built on [dispatcher]. */
suspend fun QrMatrix.toBitmap(dispatcher: CoroutineDispatcher): Bitmap = withContext(dispatcher) {
    val pixels = IntArray(side * side)
    for (y in 0 until side) {
        for (x in 0 until side) pixels[y * side + x] = if (get(x, y)) Color.BLACK else Color.WHITE
    }
    Bitmap.createBitmap(pixels, side, side, Bitmap.Config.ARGB_8888)
}
