package com.nyx.nyxchat.domain.model

/**
 * Cheap checks on JSON text from a peer, run before `org.json` parses it.
 *
 * `org.json` recurses once per nesting level, so a few thousand `[` in a message body overflow the
 * stack, and it reads forms JSON does not have (unquoted words, single quotes, comments, `=` and
 * `;`). Both checks are one pass over the characters, outside strings only, and need no recursion.
 */
object JsonText {

    /** Deeper than any body the app or the gateway writes; anything past it stays plain text. */
    const val MAX_DEPTH = 64

    /** Whether [text] nests brackets deeper than [maxDepth], counting only brackets outside strings. */
    fun exceedsDepth(text: String, maxDepth: Int = MAX_DEPTH): Boolean = scan(text, maxDepth, strict = false) == Scan.TOO_DEEP

    /**
     * Whether [text] stays inside strict JSON's vocabulary and within [MAX_DEPTH]: outside strings
     * only structure characters, digits and number signs, whitespace and the words `true`, `false`
     * and `null`. It does not check the grammar; the parser still does. Its job is to refuse what
     * the parser would read as something else, such as `{text:hi}` or `{'text':'hi'}`.
     */
    fun isStrictBounded(text: String): Boolean = scan(text, MAX_DEPTH, strict = true) == Scan.OK

    private fun isTokenChar(c: Char): Boolean = c.isLetterOrDigit() || c == '.' || c == '-' || c == '+'

    private enum class Scan { OK, TOO_DEEP, LENIENT }

    private fun scan(text: String, maxDepth: Int, strict: Boolean): Scan {
        var depth = 0
        var i = 0
        while (i < text.length) {
            val c = text[i]
            when {
                c == '"' -> {
                    i++
                    while (i < text.length && text[i] != '"') i += if (text[i] == '\\') 2 else 1
                    if (i >= text.length) return if (strict) Scan.LENIENT else Scan.OK
                }
                c == '{' || c == '[' -> if (++depth > maxDepth) return Scan.TOO_DEEP
                c == '}' || c == ']' -> depth--
                !strict -> Unit
                c == ',' || c == ':' || c.isWhitespace() -> Unit
                c.isDigit() || c == '-' -> while (i + 1 < text.length && isTokenChar(text[i + 1])) i++ // a number, exponent included
                c.isLetter() -> {
                    val start = i
                    while (i + 1 < text.length && isTokenChar(text[i + 1])) i++
                    val word = text.substring(start, i + 1)
                    if (word != "true" && word != "false" && word != "null") return Scan.LENIENT
                }
                else -> return Scan.LENIENT
            }
            i++
        }
        return Scan.OK
    }
}
