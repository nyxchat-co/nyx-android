package com.nyx.nyxchat.domain.chat

/**
 * Inline text formatting with WhatsApp's markers: `*bold*`, `_italic_`, `~strike~`, `` `mono` `` and
 * a triple-backtick block. The markers travel as typed; this only decides how a bubble shows them.
 *
 * A marker opens at a word boundary (start of the text, or after a character that is not a letter
 * or digit) when text that is not a space follows, and closes before a word boundary when text that
 * is not a space precedes it. Single-line markers do not cross a line break; the block does. An
 * unmatched marker stays as typed. Bold, italic and strike nest; mono and the block show their
 * content as typed. Characters in a `skip` range (a link), and a marker right next to one, neither open nor close.
 * Characters in an `opaque` range (a mention) neither open nor close either, but a marker right next to one still can.
 *
 * Offsets are UTF-16 code units. The vectors in `text_formatting_vectors.json` are shared with iOS.
 */
object TextFormatting {

    enum class Style(val marker: String) {
        Bold("*"),
        Italic("_"),
        Strike("~"),
        Mono("`"),
        Block("```"),
    }

    /** [style] over `start until end` of [Formatted.text]. */
    data class Span(val style: Style, val start: Int, val end: Int)

    /**
     * A text with its markers taken out.
     *
     * @property text what the bubble shows.
     * @property spans the styled ranges of [text], outer ones before the ones inside them.
     */
    class Formatted internal constructor(val text: String, val spans: List<Span>, private val kept: IntArray) {

        /** Where [rawOffset] of the typed text sits in [text]. */
        fun shown(rawOffset: Int): Int = kept[rawOffset]
    }

    fun parse(raw: String, skip: List<IntRange> = emptyList(), opaque: List<IntRange> = emptyList()): Formatted {
        val beside = BooleanArray(raw.length)
        skip.forEach { range -> for (i in range.first..minOf(range.last, raw.lastIndex)) beside[i] = true }
        val blocked = beside.copyOf()
        opaque.forEach { range -> for (i in range.first..minOf(range.last, raw.lastIndex)) blocked[i] = true }
        val found = ArrayList<Pair<Style, IntRange>>()
        scan(raw, 0, raw.length, Ranges(blocked, beside), found)

        val removed = BooleanArray(raw.length)
        found.forEach { (style, range) ->
            val length = style.marker.length
            for (i in 0 until length) {
                removed[range.first + i] = true
                removed[range.last - i] = true
            }
        }
        val kept = IntArray(raw.length + 1)
        val text = StringBuilder(raw.length)
        for (i in raw.indices) {
            kept[i] = text.length
            if (!removed[i]) text.append(raw[i])
        }
        kept[raw.length] = text.length
        return Formatted(text.toString(), found.map { (style, range) -> Span(style, kept[range.first], kept[range.last + 1]) }, kept)
    }

    /** The characters no marker may be, and the ones no marker may sit next to. */
    private class Ranges(val blocked: BooleanArray, val beside: BooleanArray)

    private fun scan(raw: String, from: Int, to: Int, ranges: Ranges, out: MutableList<Pair<Style, IntRange>>) {
        // A closer is valid whatever opens it, so after a failed search no opener of that style
        // before the same line break (anywhere, for the block) can find one
        val failedUntil = IntArray(Style.entries.size)
        var i = from
        while (i < to) {
            val style = if (ranges.blocked[i]) null else styleAt(raw, i)
            if (style == null || i < failedUntil[style.ordinal] || !opens(raw, i, style, to, ranges)) {
                i++
                continue
            }
            val length = style.marker.length
            val close = closeOf(raw, i + length, to, style, ranges)
            if (close < 0) {
                failedUntil[style.ordinal] = if (style == Style.Block) to else raw.indexOf('\n', i).let { if (it < 0 || it > to) to else it }
                i += length
                continue
            }
            out.add(style to (i..close + length - 1))
            if (style != Style.Mono && style != Style.Block) scan(raw, i + length, close, ranges, out)
            i = close + length
        }
    }

    private fun styleAt(raw: String, i: Int): Style? = when (raw[i]) {
        '*' -> Style.Bold
        '_' -> Style.Italic
        '~' -> Style.Strike
        '`' -> if (raw.startsWith("```", i)) Style.Block else Style.Mono
        else -> null
    }

    private fun opens(raw: String, i: Int, style: Style, to: Int, ranges: Ranges): Boolean {
        val next = i + style.marker.length
        if (next >= to || (i > 0 && (raw[i - 1].isLetterOrDigit() || ranges.beside[i - 1])) || ranges.beside[next]) return false
        return style == Style.Block || !raw[next].isWhitespace()
    }

    private fun closeOf(raw: String, from: Int, to: Int, style: Style, ranges: Ranges): Int {
        for (j in from until to) {
            if (style != Style.Block && raw[j] == '\n') return -1
            if (ranges.blocked[j] || j == from || !raw.startsWith(style.marker, j)) continue
            val after = j + style.marker.length
            if (ranges.beside[j - 1] || (after < raw.length && ranges.beside[after])) continue
            val beforeOk = style == Style.Block || !raw[j - 1].isWhitespace()
            if (beforeOk && (after >= raw.length || !raw[after].isLetterOrDigit())) return j
        }
        return -1
    }
}
