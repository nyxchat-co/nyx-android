package com.nyx.nyxchat.domain.search

import java.text.Normalizer

/**
 * The one matcher every search in the app uses, so a name, a message and a language are found by
 * the same rule and a highlight marks exactly what found it.
 *
 * A match ignores case and the diacritics of Latin-style scripts: "cafe" finds "Café", and
 * "dorde" finds "Đorđe", so "sasa" finds "Saša". Scripts where the mark or the syllable block
 * is the letter itself are left whole: a Hangul syllable never matches another, and Japanese kana keep
 * their dakuten. Cyrillic is not transliterated, and "dj" does not find "đ".
 */
object SearchText {

    /** The text as the matcher compares it, plus where each of its chars came from. */
    private class Folded(val text: String, val origin: IntArray)

    /** Combining blocks that carry accents. Kana's U+3099/309A are not in them on purpose. */
    private fun isCombiningDiacritic(ch: Char): Boolean = ch.code in 0x0300..0x036F ||
        ch.code in 0x1AB0..0x1AFF ||
        ch.code in 0x1DC0..0x1DFF ||
        ch.code in 0x20D0..0x20FF ||
        ch.code in 0xFE20..0xFE2F

    private fun isHangulSyllable(cp: Int): Boolean = cp in 0xAC00..0xD7A3

    /** Letters that do not decompose into a base and a mark but are read as their base letter. */
    private fun strokedLetter(cp: Int): Char? = when (cp) {
        0x0111, 0x0110 -> 'd' // đ, Đ
        0x0142, 0x0141 -> 'l' // ł, Ł
        0x00F8, 0x00D8 -> 'o' // ø, Ø
        else -> null
    }

    /** One code point, folded; the result is what the matcher compares. */
    private fun foldCodePoint(cp: Int): String {
        // Plain ASCII is most of any chat, and has nothing to decompose
        if (cp < 0x80) return cp.toChar().lowercaseChar().toString()
        val original = String(Character.toChars(cp))
        if (isHangulSyllable(cp)) return original
        strokedLetter(cp)?.let { return it.toString() }
        val stripped = StringBuilder()
        var keptMark = false
        for (ch in Normalizer.normalize(original, Normalizer.Form.NFD)) {
            if (isCombiningDiacritic(ch)) continue
            // A mark that survives (kana's dakuten) is part of the letter: keep it whole
            if (Character.getType(ch).let { it == Character.NON_SPACING_MARK.toInt() || it == Character.COMBINING_SPACING_MARK.toInt() }) {
                keptMark = true
            }
            stripped.append(ch.lowercaseChar())
        }
        return if (keptMark) original.lowercase() else stripped.toString()
    }

    /**
     * Folds one code point at a time rather than the whole string, so every folded char can be
     * traced back to the char it came from. A whole-string NFD would shift every offset after the
     * first accent, and highlights would land on the wrong letters.
     */
    private fun fold(text: String, withOrigin: Boolean): Folded {
        val out = StringBuilder(text.length)
        val origin = if (withOrigin) IntArray(text.length * MAX_FOLD_EXPANSION + 1) else IntArray(0)
        var i = 0
        while (i < text.length) {
            val cp = text.codePointAt(i)
            val len = Character.charCount(cp)
            for (ch in foldCodePoint(cp)) {
                if (withOrigin) {
                    if (out.length >= origin.size - 1) break
                    origin[out.length] = i
                }
                out.append(ch)
            }
            i += len
        }
        if (withOrigin && out.length < origin.size) origin[out.length] = text.length
        return Folded(out.toString(), origin)
    }

    /**
     * The query as it is compared. Trimmed, because a keyboard that adds a space after a word
     * would otherwise turn "hello" into "hello " and find nothing.
     */
    private fun needleOf(query: String): String = fold(query.trim(), withOrigin = false).text

    /** Whether [text] contains [query]; a blank query matches nothing. */
    fun matches(text: String, query: String): Boolean {
        val needle = needleOf(query)
        if (needle.isEmpty() || text.isEmpty()) return false
        return fold(text, withOrigin = false).text.contains(needle)
    }

    /**
     * [matches] for one query over many texts: the query is folded once. A blank query matches
     * nothing, so a caller that shows the full list for it checks that first.
     */
    fun matcherFor(query: String): (String) -> Boolean {
        val needle = needleOf(query)
        if (needle.isEmpty()) return { false }
        return { text -> text.isNotEmpty() && fold(text, withOrigin = false).text.contains(needle) }
    }

    /** Ranges of [text], as start (inclusive) to end (inclusive), where [query] matches. */
    fun matchRanges(text: String, query: String): List<IntRange> {
        val needle = needleOf(query)
        if (needle.isEmpty() || text.isEmpty()) return emptyList()
        val haystack = fold(text, withOrigin = true)
        val ranges = mutableListOf<IntRange>()
        var from = 0
        while (true) {
            val at = haystack.text.indexOf(needle, from)
            if (at < 0) break
            val start = haystack.origin[at]
            val end = haystack.origin[at + needle.length]
            if (end > start) ranges += start until end
            from = at + needle.length
        }
        return ranges
    }

    // NFD of one code point stays far below this; the cap only keeps the origin array bounded
    private const val MAX_FOLD_EXPANSION = 4
}
