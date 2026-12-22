package com.nyx.nyxchat.utils

/**
 * Makes a name that came from another person safe to put on screen: no control, format, line or
 * paragraph separator characters (the bidi overrides U+202A to U+202E and U+2066 to U+2069 are
 * format characters, Cf), whitespace collapsed to single spaces, and at most [MAX_CODE_POINTS]
 * (or the caller's limit) code points, never cutting a surrogate pair in two.
 *
 * The result may be empty; the caller decides what a blank name means.
 */
object DisplayNameSanitizer {
    const val MAX_CODE_POINTS = 64

    fun sanitize(raw: String, limit: Int = MAX_CODE_POINTS): String {
        val out = StringBuilder(raw.length)
        var pendingSpace = false
        var count = 0
        var i = 0
        while (i < raw.length && count < limit) {
            val cp = raw.codePointAt(i)
            i += Character.charCount(cp)
            if (cp.isStrippedCategory()) continue
            if (Character.isWhitespace(cp) || Character.isSpaceChar(cp)) {
                pendingSpace = out.isNotEmpty()
                continue
            }
            if (pendingSpace) {
                out.append(' ')
                count++
                pendingSpace = false
                if (count >= limit) break
            }
            out.appendCodePoint(cp)
            count++
        }
        return out.toString()
    }

    /** [text] cut to [limit] code points, never inside a surrogate pair. */
    fun cut(text: String, limit: Int): String = if (text.codePointCount(0, text.length) <= limit) text else text.substring(0, text.offsetByCodePoints(0, limit))

    private fun Int.isStrippedCategory(): Boolean = when (Character.getType(this).toByte()) {
        // A lone surrogate is what is left of a pair cut in two; a whole pair is read as one code point above
        Character.CONTROL, Character.FORMAT, Character.LINE_SEPARATOR, Character.PARAGRAPH_SEPARATOR, Character.SURROGATE -> true
        else -> false
    }
}
