package com.nyx.nyxchat.ui.chat

import android.graphics.Paint

/** Whether this device's font draws a glyph for a whole emoji sequence. */
internal fun emojiGlyphCheck(): (String) -> Boolean {
    val paint = Paint()
    return paint::hasGlyph
}
