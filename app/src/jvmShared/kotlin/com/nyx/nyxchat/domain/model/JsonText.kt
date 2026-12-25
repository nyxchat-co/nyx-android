package com.nyx.nyxchat.domain.model

import org.json.JSONException
import org.json.JSONObject

/**
 * Cheap checks on JSON text from a peer, run before `org.json` parses it.
 *
 * `org.json` recurses once per nesting level, so a few thousand `[` in a message body overflow the
 * stack, and it reads forms JSON does not have (unquoted words, single quotes, comments, `=` and
 * `;`). The checks pass over the characters and need no recursion.
 */
object JsonText {

    /** Deeper than any body the app or the gateway writes; anything past it stays plain text. */
    const val MAX_DEPTH = 64

    /**
     * Objects and arrays one text may hold. The largest frame the app writes is a device sync of one
     * oversized item: the device lists of all our chats, or the member rows of a group. The outgoing
     * frame budget keeps either to a few thousand.
     */
    const val MAX_CONTAINERS = 50_000

    /** Whether [text] is past the limits a received text is parsed under. In text that is not strict JSON every opening bracket counts as a level. */
    fun exceedsLimits(text: String): Boolean = when (scan(text)) {
        Scan.OK -> false
        Scan.OVER_LIMIT -> true
        Scan.LENIENT -> text.count { it == '{' || it == '[' } > MAX_DEPTH
    }

    /**
     * Whether [text] stays inside strict JSON's vocabulary and within the limits: outside strings
     * only structure characters, digits and number signs, whitespace and the words `true`, `false`
     * and `null`. It does not check the grammar; the parser still does. Its job is to refuse what
     * the parser would read as something else, such as `{text:hi}` or `{'text':'hi'}`.
     */
    fun isStrictBounded(text: String): Boolean = scan(text) == Scan.OK

    /** The object [text] holds, or null when it holds none or [exceedsLimits]. */
    fun objectOf(text: String): JSONObject? = try {
        if (exceedsLimits(text)) null else JSONObject(text)
    } catch (e: JSONException) {
        null
    }

    private fun isTokenChar(c: Char): Boolean = c.isLetterOrDigit() || c == '.' || c == '-' || c == '+'

    private enum class Scan { OK, OVER_LIMIT, LENIENT }

    private fun scan(text: String): Scan {
        var depth = 0
        var containers = 0
        var i = 0
        while (i < text.length) {
            val c = text[i]
            when {
                c == '"' -> {
                    i++
                    while (i < text.length && text[i] != '"') i += if (text[i] == '\\') 2 else 1
                    if (i >= text.length) return Scan.LENIENT
                }
                c == '{' || c == '[' -> if (++depth > MAX_DEPTH || ++containers > MAX_CONTAINERS) return Scan.OVER_LIMIT
                c == '}' || c == ']' -> depth--
                c == ',' || c == ':' || c == ' ' || c == '\t' || c == '\n' || c == '\r' -> Unit
                c.isLetterOrDigit() || c == '-' -> {
                    val start = i
                    while (i + 1 < text.length && isTokenChar(text[i + 1])) i++
                    if (i + 1 < text.length && text[i + 1] == '"') return Scan.LENIENT
                    val word = text.substring(start, i + 1)
                    if (c.isLetter() && word != "true" && word != "false" && word != "null") return Scan.LENIENT
                }
                else -> return Scan.LENIENT
            }
            i++
        }
        return Scan.OK
    }
}
