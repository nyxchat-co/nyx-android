package com.nyx.nyxchat.data.linkpreview

/** What the `<head>` of a page says about it, each field already decoded, cleaned and cut. */
internal class PageMeta(val title: String?, val description: String?, val image: String?)

/**
 * A bounded, linear-time reader of the `<head>` of an HTML page, for a link preview
 * (`docs/protocols/whistles.md`, "Messages, receipts and the ratchet"). Not an HTML parser: it lexes tags and attributes, reads the few
 * `<meta>` and `<title>` values a preview needs, and stops at `</head>` or `<body`.
 *
 * - **Linear.** The cursor only moves forward. Every search runs from the cursor to one fixed
 *   delimiter and the cursor moves past it, so no byte is looked at more than a constant number of
 *   times, whatever the page holds (a long run of `<`, of quotes or of `&` costs the same per byte
 *   as prose). An unterminated comment, tag, quote or `<script>` ends the scan.
 * - **Entities.** `&amp; &lt; &gt; &quot; &#39; &apos; &#N; &#xH;` are decoded. The `;` is looked for
 *   in at most [MAX_ENTITY_LENGTH] characters after the `&`, never to the end of the text: a search
 *   to the end from every `&` is quadratic on a page of `&` signs. Anything else stays as written.
 * - **Bounded values.** A raw value is cut to four times its field's limit before it is decoded
 *   (an entity is at most nine characters for one, so four to one is generous), and the decoded
 *   text is cut to the limit.
 * - **Script and style.** Their bodies are skipped to the closing tag, so a `<meta>` inside one is
 *   not read.
 */
internal object HeadTagScanner {

    /** Longest entity looked at, `&` and `;` included: `&#x10FFFF;` is 10 characters. */
    const val MAX_ENTITY_LENGTH = 11

    const val MAX_TITLE_CODE_POINTS = 200
    const val MAX_DESCRIPTION_CODE_POINTS = 300
    const val MAX_IMAGE_URL_LENGTH = 2_048

    /** How much of the start of a page the charset of `<meta charset>` is looked for in. */
    private const val CHARSET_WINDOW = 1_024

    private val CHARSET = Regex("""charset\s*=\s*["']?([A-Za-z0-9_.:\-]{1,40})""", RegexOption.IGNORE_CASE)

    /** The charset a `<meta>` in the first bytes of [head] names, or null. */
    fun sniffCharset(head: ByteArray, length: Int = head.size): String? {
        val window = String(head, 0, minOf(length, CHARSET_WINDOW, head.size), Charsets.ISO_8859_1)
        var searchFrom = 0
        while (true) {
            val meta = window.indexOf("<meta", searchFrom, ignoreCase = true)
            if (meta < 0) return null
            val end = window.indexOf('>', meta).let { if (it < 0) window.length else it }
            CHARSET.find(window.substring(meta, end))?.let { return it.groupValues[1] }
            searchFrom = meta + 1
        }
    }

    /** The title, description and image of the `<head>` of [html]. */
    fun scan(html: String): PageMeta {
        val found = HashMap<String, RawValue>()
        val limit = html.length
        var i = 0
        while (i < limit) {
            val lt = html.indexOf('<', i)
            if (lt < 0 || lt + 1 >= limit) break
            val c = html[lt + 1]
            i = when {
                html.startsWith("<!--", lt) -> {
                    val close = html.indexOf("-->", lt + 4)
                    if (close < 0) break else close + 3
                }
                c == '!' || c == '?' -> {
                    val close = html.indexOf('>', lt + 2)
                    if (close < 0) break else close + 1
                }
                c == '/' -> {
                    val nameEnd = nameEnd(html, lt + 2)
                    if (html.regionMatches(lt + 2, "head", 0, 4, ignoreCase = true) && nameEnd - (lt + 2) == 4) break
                    val close = html.indexOf('>', nameEnd)
                    if (close < 0) break else close + 1
                }
                c.isAsciiLetter() -> {
                    val nameStart = lt + 1
                    val nameEnd = nameEnd(html, nameStart)
                    val name = html.substring(nameStart, nameEnd).lowercase()
                    if (name == "body") break
                    val tag = readAttributes(html, nameEnd)
                    if (tag.end < 0) break
                    when (name) {
                        "meta" -> {
                            recordMeta(html, tag, found)
                            tag.end
                        }
                        "title" -> {
                            val close = indexOfIgnoreCase(html, "</title", tag.end)
                            found.putIfAbsent(KEY_TITLE_TAG, RawValue(tag.end, if (close < 0) limit else close))
                            if (close < 0) break
                            close
                        }
                        "script", "style" -> {
                            val close = indexOfIgnoreCase(html, "</$name", tag.end)
                            if (close < 0) break
                            close
                        }
                        else -> tag.end
                    }
                }
                else -> lt + 1
            }
        }
        return PageMeta(
            title = pick(html, found, MAX_TITLE_CODE_POINTS, KEY_OG_TITLE, KEY_TWITTER_TITLE, KEY_TITLE_TAG),
            description = pick(html, found, MAX_DESCRIPTION_CODE_POINTS, KEY_OG_DESCRIPTION, KEY_TWITTER_DESCRIPTION, KEY_DESCRIPTION),
            image = pick(html, found, MAX_IMAGE_URL_LENGTH, KEY_OG_IMAGE_SECURE, KEY_OG_IMAGE, KEY_TWITTER_IMAGE, KEY_TWITTER_IMAGE_SRC, collapse = false),
        )
    }

    private fun recordMeta(html: String, tag: Tag, found: MutableMap<String, RawValue>) {
        val key = (tag.valueOf(html, "property") ?: tag.valueOf(html, "name") ?: tag.valueOf(html, "itemprop"))
            ?.let { html.substring(it.start, minOf(it.end, it.start + MAX_KEY_LENGTH)).trim().lowercase() } ?: return
        if (key !in WANTED) return
        val content = tag.valueOf(html, "content") ?: return
        found.putIfAbsent(key, content)
    }

    private fun pick(html: String, found: Map<String, RawValue>, maxCodePoints: Int, vararg keys: String, collapse: Boolean = true): String? {
        for (key in keys) {
            val raw = found[key] ?: continue
            // Four to one: cut before decoding, so a huge value costs no more than a limit-sized one
            val cut = html.substring(raw.start, minOf(raw.end, raw.start + 4 * maxCodePoints))
            val text = clean(decodeEntities(cut), maxCodePoints, collapse)
            if (text.isNotBlank()) return text
        }
        return null
    }

    // lexing

    private class RawValue(val start: Int, val end: Int)

    /** A tag's attributes as ranges of the page, and where the tag ends (after the `>`), or -1. */
    private class Tag(val names: List<String>, val values: List<RawValue?>, val end: Int) {
        fun valueOf(html: String, name: String): RawValue? {
            val index = names.indexOf(name)
            return if (index < 0) null else values[index]
        }
    }

    private fun readAttributes(html: String, from: Int): Tag {
        val names = ArrayList<String>(4)
        val values = ArrayList<RawValue?>(4)
        var i = from
        val limit = html.length
        while (i < limit) {
            val c = html[i]
            when {
                c == '>' -> return Tag(names, values, i + 1)
                c.isHtmlSpace() || c == '/' -> i++
                else -> {
                    val nameStart = i
                    while (i < limit && !html[i].isHtmlSpace() && html[i] != '=' && html[i] != '>' && html[i] != '/') i++
                    val name = html.substring(nameStart, minOf(i, nameStart + MAX_ATTRIBUTE_NAME)).lowercase()
                    while (i < limit && html[i].isHtmlSpace()) i++
                    var value: RawValue? = null
                    if (i < limit && html[i] == '=') {
                        i++
                        while (i < limit && html[i].isHtmlSpace()) i++
                        if (i < limit && (html[i] == '"' || html[i] == '\'')) {
                            val close = html.indexOf(html[i], i + 1)
                            if (close < 0) return Tag(names, values, -1)
                            value = RawValue(i + 1, close)
                            i = close + 1
                        } else {
                            val valueStart = i
                            while (i < limit && !html[i].isHtmlSpace() && html[i] != '>') i++
                            value = RawValue(valueStart, i)
                        }
                    }
                    // The first of a repeated attribute wins, as in HTML
                    if (names.size < MAX_ATTRIBUTES && name !in names) {
                        names.add(name)
                        values.add(value)
                    }
                }
            }
        }
        return Tag(names, values, -1)
    }

    private fun nameEnd(html: String, from: Int): Int {
        var i = from
        while (i < html.length && (html[i].isAsciiLetter() || html[i] in '0'..'9' || html[i] == '-' || html[i] == ':')) i++
        return i
    }

    private fun indexOfIgnoreCase(text: String, needle: String, from: Int): Int = text.indexOf(needle, from, ignoreCase = true)

    private fun Char.isAsciiLetter() = this in 'a'..'z' || this in 'A'..'Z'

    private fun Char.isHtmlSpace() = this == ' ' || this == '\t' || this == '\n' || this == '\r' || this == '\u000C'

    // values

    /** [raw] with its entities decoded; a `&` that starts none stays a `&`. */
    fun decodeEntities(raw: String): String {
        if (raw.indexOf('&') < 0) return raw
        val out = StringBuilder(raw.length)
        var i = 0
        while (i < raw.length) {
            val c = raw[i]
            if (c != '&') {
                out.append(c)
                i++
                continue
            }
            // The `;` is searched in a window of MAX_ENTITY_LENGTH characters, never to the end
            val windowEnd = minOf(raw.length, i + MAX_ENTITY_LENGTH)
            var semicolon = -1
            var j = i + 1
            while (j < windowEnd) {
                if (raw[j] == ';') {
                    semicolon = j
                    break
                }
                j++
            }
            val decoded = if (semicolon < 0) null else entity(raw, i + 1, semicolon)
            if (decoded == null) {
                out.append('&')
                i++
            } else {
                out.appendCodePoint(decoded)
                i = semicolon + 1
            }
        }
        return out.toString()
    }

    /** The code point of the entity named by `raw[from until to]`, or null. */
    private fun entity(raw: String, from: Int, to: Int): Int? {
        if (from >= to) return null
        if (raw[from] == '#') {
            val hex = from + 1 < to && (raw[from + 1] == 'x' || raw[from + 1] == 'X')
            val digitsFrom = if (hex) from + 2 else from + 1
            if (digitsFrom >= to) return null
            var value = 0L
            for (k in digitsFrom until to) {
                val digit = Character.digit(raw[k], if (hex) 16 else 10)
                if (digit < 0) return null
                value = value * (if (hex) 16 else 10) + digit
                if (value > Character.MAX_CODE_POINT) return null
            }
            val code = value.toInt()
            return code.takeIf { it != 0 && Character.isValidCodePoint(it) && it !in Character.MIN_SURROGATE.code..Character.MAX_SURROGATE.code }
        }
        return when (raw.substring(from, to)) {
            "amp" -> '&'.code
            "lt" -> '<'.code
            "gt" -> '>'.code
            "quot" -> '"'.code
            "apos" -> '\''.code
            else -> null
        }
    }

    /**
     * [text] made safe to show: control characters and the bidirectional overrides removed,
     * whitespace runs (when [collapse]) made one space, trimmed, and cut to [limit] code points
     * (UTF-16 units for an address).
     */
    private fun clean(text: String, limit: Int, collapse: Boolean): String {
        val out = StringBuilder(minOf(text.length, limit * 2))
        var pendingSpace = false
        var i = 0
        var count = 0
        while (i < text.length && count < limit) {
            val cp = text.codePointAt(i)
            i += Character.charCount(cp)
            when {
                cp == ' '.code || cp == '\t'.code || cp == '\n'.code || cp == '\r'.code || cp == 0x0C || cp == 0xA0 -> {
                    // An address has no whitespace; a title or description keeps one space per run
                    if (collapse) pendingSpace = out.isNotEmpty()
                }
                Character.isISOControl(cp) || isBidiControl(cp) -> Unit
                else -> {
                    if (pendingSpace) {
                        out.append(' ')
                        pendingSpace = false
                        count++
                        if (count >= limit) break
                    }
                    out.appendCodePoint(cp)
                    count++
                }
            }
        }
        return out.toString().trim()
    }

    private fun isBidiControl(cp: Int) = cp in 0x202A..0x202E || cp in 0x2066..0x2069 || cp == 0x200E || cp == 0x200F || cp == 0x061C || cp in 0x200B..0x200D || cp == 0xFEFF

    private const val MAX_ATTRIBUTE_NAME = 64

    // Past this many attributes a tag's are still lexed but not kept, so the duplicate check stays constant
    private const val MAX_ATTRIBUTES = 32
    private const val MAX_KEY_LENGTH = 64

    private const val KEY_TITLE_TAG = "<title>"
    private const val KEY_OG_TITLE = "og:title"
    private const val KEY_TWITTER_TITLE = "twitter:title"
    private const val KEY_OG_DESCRIPTION = "og:description"
    private const val KEY_TWITTER_DESCRIPTION = "twitter:description"
    private const val KEY_DESCRIPTION = "description"
    private const val KEY_OG_IMAGE_SECURE = "og:image:secure_url"
    private const val KEY_OG_IMAGE = "og:image"
    private const val KEY_TWITTER_IMAGE = "twitter:image"
    private const val KEY_TWITTER_IMAGE_SRC = "twitter:image:src"

    private val WANTED = setOf(
        KEY_OG_TITLE, KEY_TWITTER_TITLE, KEY_OG_DESCRIPTION, KEY_TWITTER_DESCRIPTION, KEY_DESCRIPTION,
        KEY_OG_IMAGE_SECURE, KEY_OG_IMAGE, KEY_TWITTER_IMAGE, KEY_TWITTER_IMAGE_SRC,
    )
}
