package com.nyx.nyxchat.data.attachments.crypto

import java.text.Normalizer
import java.util.Locale

/**
 * The filename rules of `docs/protocols/attachments.md`, "Descriptor: `navia-media/1.0/attachment`", applied by the sender before packing and again by
 * every receiver, which never trusts the sender's pass.
 *
 * 1. Normalise to NFC.
 * 2. Remove every code point of general category Cc, Cf, Zl or Zp and every
 *    `Default_Ignorable_Code_Point`: NUL and the C0 and C1 controls, the bidi controls, the
 *    zero-width characters, the tag characters, the Hangul fillers, the variation selectors.
 * 3. Replace `/ \ : * ? " < > |` with `_`.
 * 4. Trim whitespace and dots from both ends.
 * 5. Replace an empty name with `file`, and a Windows-reserved stem in any case with `file`.
 * 6. Keep at most 128 code points and 255 UTF-8 bytes, cutting the stem and keeping an extension
 *    of up to 16 characters.
 * 7. Apply step 5 again. The cut can leave a bare reserved stem: `AUX`, 130 spaces and `y.pdf`
 *    pass step 5, and step 6 cuts them to `AUX.pdf`. Such a stem is at most four characters
 *    before an extension of at most 16, so `file` in its place stays within the step 6 limits.
 *    Step 5 still runs before step 6, because `file` is one code point longer than `AUX`: a
 *    reserved name at the limit is replaced first and then cut.
 *
 * The result is a display string only. Local files are named by a random id, never by this
 *.
 *
 * Readings this code takes where the attachments protocol leaves room, each the stricter one:
 * - After step 2 the name is normalised to NFC again, because removing a character can leave a
 *   letter next to a combining mark it now composes with. The result is then the same when
 *   sanitised twice.
 * - An unpaired surrogate is removed with the step 2 characters. It encodes to no UTF-8 at all, so
 *   the Rust gateway can never hold one.
 * - The reserved-stem check reads the stem as the part before the *first* dot, with trailing
 *   whitespace ignored, because that is how Windows resolves `NUL.tar.gz` and `CON .txt`. The
 *   step 6 extension is the part after the *last* dot.
 * - The step 6 cut can end the stem in whitespace or a dot; those are trimmed again.
 */
object FilenameSanitizer {

    const val MAX_CODE_POINTS = 128
    const val MAX_UTF8_BYTES = 255

    /** An extension of up to this many characters survives truncation. */
    const val MAX_KEPT_EXTENSION = 16

    const val FALLBACK = "file"

    private const val REPLACEMENT = '_'
    private const val REPLACED = "/\\:*?\"<>|"
    private const val ASCII_END = 0x80

    private val RESERVED_STEMS: Set<String> =
        setOf("CON", "PRN", "AUX", "NUL") + (1..9).map { "COM$it" } + (1..9).map { "LPT$it" }

    /**
     * `Default_Ignorable_Code_Point` (Unicode `DerivedCoreProperties.txt`). Most of it is Cf,
     * which step 2 removes by category anyway; listing the whole property keeps the result
     * the same on devices whose Unicode tables predate a character.
     */
    private val DEFAULT_IGNORABLE: List<IntRange> = listOf(
        0x00AD..0x00AD,
        0x034F..0x034F,
        0x061C..0x061C,
        0x115F..0x1160,
        0x17B4..0x17B5,
        0x180B..0x180F,
        0x200B..0x200F,
        0x202A..0x202E,
        0x2060..0x206F,
        0x3164..0x3164,
        0xFE00..0xFE0F,
        0xFEFF..0xFEFF,
        0xFFA0..0xFFA0,
        0xFFF0..0xFFF8,
        0x1BCA0..0x1BCA3,
        0x1D173..0x1D17A,
        0xE0000..0xE0FFF,
    )

    /** The sanitised form of [name]: never empty, never a path, never invisible. */
    fun sanitize(name: String): String {
        val normalised = Normalizer.normalize(name, Normalizer.Form.NFC)

        val visible = StringBuilder(normalised.length)
        var index = 0
        while (index < normalised.length) {
            val codePoint = normalised.codePointAt(index)
            index += Character.charCount(codePoint)
            when {
                isRemoved(codePoint) -> Unit
                codePoint < ASCII_END && REPLACED.indexOf(codePoint.toChar()) >= 0 -> visible.append(REPLACEMENT)
                else -> visible.appendCodePoint(codePoint)
            }
        }

        val trimmed = Normalizer.normalize(visible, Normalizer.Form.NFC).trim(::isTrimmed)
        return withoutReservedStem(truncate(withoutReservedStem(trimmed)))
    }

    private fun isRemoved(codePoint: Int): Boolean {
        when (Character.getType(codePoint)) {
            Character.CONTROL.toInt(),
            Character.FORMAT.toInt(),
            Character.LINE_SEPARATOR.toInt(),
            Character.PARAGRAPH_SEPARATOR.toInt(),
            Character.SURROGATE.toInt(),
            -> return true
        }
        return DEFAULT_IGNORABLE.any { codePoint in it }
    }

    /** Whitespace (after step 2 that is the space separators) or a dot. */
    private fun isTrimmed(char: Char): Boolean = char == '.' || char.isWhitespace()

    private fun withoutReservedStem(name: String): String {
        if (name.isEmpty()) return FALLBACK
        val firstDot = name.indexOf('.')
        val stem = if (firstDot < 0) name else name.substring(0, firstDot)
        if (stem.trimEnd().uppercase(Locale.ROOT) !in RESERVED_STEMS) return name
        return FALLBACK + name.substring(stem.length)
    }

    private fun truncate(name: String): String {
        if (fits(name, MAX_CODE_POINTS, MAX_UTF8_BYTES)) return name

        val lastDot = name.lastIndexOf('.')
        val extension = if (lastDot > 0) name.substring(lastDot + 1) else ""
        if (extension.isNotEmpty() && extension.codePointCount(0, extension.length) <= MAX_KEPT_EXTENSION) {
            val suffix = ".$extension"
            val stem = prefix(
                name.substring(0, lastDot),
                maxCodePoints = MAX_CODE_POINTS - suffix.codePointCount(0, suffix.length),
                maxBytes = MAX_UTF8_BYTES - utf8Length(suffix),
            )
            return stem.trimEnd(::isTrimmed) + suffix
        }
        return prefix(name, MAX_CODE_POINTS, MAX_UTF8_BYTES).trimEnd(::isTrimmed)
    }

    private fun fits(text: String, maxCodePoints: Int, maxBytes: Int): Boolean = text.codePointCount(0, text.length) <= maxCodePoints && utf8Length(text) <= maxBytes

    /** The longest prefix of [text], in whole code points, within both limits. */
    private fun prefix(text: String, maxCodePoints: Int, maxBytes: Int): String {
        var end = 0
        var codePoints = 0
        var bytes = 0
        while (end < text.length) {
            val codePoint = text.codePointAt(end)
            val size = utf8Length(codePoint)
            if (codePoints + 1 > maxCodePoints || bytes + size > maxBytes) break
            codePoints++
            bytes += size
            end += Character.charCount(codePoint)
        }
        return text.substring(0, end)
    }

    private fun utf8Length(text: String): Int {
        var bytes = 0
        var index = 0
        while (index < text.length) {
            val codePoint = text.codePointAt(index)
            bytes += utf8Length(codePoint)
            index += Character.charCount(codePoint)
        }
        return bytes
    }

    private fun utf8Length(codePoint: Int): Int = when {
        codePoint < 0x80 -> 1
        codePoint < 0x800 -> 2
        codePoint < 0x10000 -> 3
        else -> 4
    }
}
