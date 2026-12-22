package com.nyx.nyxchat.ui.common

import android.graphics.Bitmap
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap

/** A QR code drawn as pixels. */
typealias QrBitmap = Bitmap

fun QrBitmap.toImageBitmap(): ImageBitmap = asImageBitmap()
