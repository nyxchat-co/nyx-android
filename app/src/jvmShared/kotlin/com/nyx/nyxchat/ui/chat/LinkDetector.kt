package com.nyx.nyxchat.ui.chat

import androidx.compose.runtime.Immutable
import com.nyx.nyxchat.domain.model.LinkPreviewCodec
import java.net.IDN

/**
 * The web links in a message's text: what the bubble makes clickable and what the composer builds
 * a preview of.
 *
 * Found with [PATTERN] (no platform class, so it runs the same in a JVM test) in the first [MAX_SCAN_CHARS] characters. Only http and https
 * count: an `rtsp://` match is left as text. A match without a scheme (`example.com/path`) is a
 * link too and opens as `https://example.com/path`, but the text keeps what the sender typed. An
 * address with a user name in it and no scheme (`ana@example.com`) is an email address, not a
 * link. Trailing punctuation is not part of a link, and neither is a closing bracket its text
 * never opened.
 */
internal object LinkDetector {

    /** A long message is not scanned past this: the pattern's cost grows with the text. */
    const val MAX_SCAN_CHARS = 32_768

    /**
     * One link in a text.
     *
     * @property start where it begins in the text.
     * @property end where it ends in the text, exclusive.
     * @property url what opening it opens: the text of the link, with `https://` put in front of a
     *   bare domain and a scheme in capitals made lower case (Android matches schemes case-sensitively).
     * @property shown the link exactly as the text has it.
     */
    @Immutable
    data class TextLink(val start: Int, val end: Int, val url: String, val shown: String) {
        // Fixed text only: the address is what this app keeps out of logs
        override fun toString(): String = "TextLink($start..$end)"
    }

    /**
     * A spelled-out `http(s)://` address up to the next space, or a bare domain: bounded labels, a
     * letters-only top-level domain of 2 to 24, an optional port and path. Every repeat is bounded
     * or ends on a character the next part cannot start with, so a hostile text costs linear time.
     */
    private val PATTERN = Regex(
        "(?<![\\p{L}\\p{N}@._%+\\-])(?:(?i:https?)://[^\\s<>/?#]+(?:[/?#][^\\s<>]*)?" +
            "|(?:[\\p{L}\\p{N}](?:[\\p{L}\\p{N}\\-]{0,61}[\\p{L}\\p{N}])?\\.){1,10}\\p{L}{2,24}(?::[0-9]{1,5})?(?:[/?#][^\\s<>]*)?)",
    )
    private val SCHEME = Regex("^([A-Za-z][A-Za-z0-9+.\\-]*)://")
    private const val TRAILING_PUNCTUATION = ".,;:!?'\"’”»"

    /** Every link in [text], in order. */
    fun links(text: String): List<TextLink> {
        if (text.isEmpty()) return emptyList()
        val scanned = if (text.length > MAX_SCAN_CHARS) text.substring(0, MAX_SCAN_CHARS) else text
        var result: ArrayList<TextLink>? = null
        for (match in PATTERN.findAll(scanned)) {
            val start = match.range.first
            val end = trimmedEnd(scanned, start, match.range.last + 1)
            if (end <= start) continue
            // `ana.bc@example.com`: the front of an email address
            if (end < scanned.length && scanned[end] == '@') continue
            val link = linkOf(scanned.substring(start, end), start, end) ?: continue
            (result ?: ArrayList<TextLink>().also { result = it }).add(link)
        }
        return result ?: emptyList()
    }

    /**
     * The first link of [text] that spells out `https://`, exactly as the text has it, or null. The
     * link a preview is built for: a bare domain is clickable but not previewed, because a preview
     * names its link verbatim and only the spelled-out form is in the text.
     */
    fun firstHttpsUrl(text: String): String? = links(text)
        .firstOrNull { it.shown.startsWith("https://", ignoreCase = true) }
        ?.shown
        ?.takeIf(LinkPreviewCodec::isPreviewableUrl)

    /**
     * The host [url] reaches, as written in it, without a user name, a port or brackets. A user
     * name before an `@` is not the host: `https://bank.com@evil.example/` is `evil.example`.
     */
    fun hostOf(url: String): String = asciiHost(url.substring(hostRange(url)))

    /**
     * [url] as it is shown to be confirmed, and where its host sits in that text: a host with
     * non-ASCII characters in its punycode form (`xn--pple-43d.com`), so a look-alike spelling
     * shows as what it is. Whatever else the address says stays as received.
     */
    fun displayUrl(url: String): Pair<String, IntRange> {
        val range = hostRange(url)
        if (range.isEmpty()) return url to range
        val host = url.substring(range)
        val ascii = asciiHost(host)
        if (ascii == host) return url to range
        return (url.substring(0, range.first) + ascii + url.substring(range.last + 1)) to (range.first until range.first + ascii.length)
    }

    /** [host] in punycode when it has non-ASCII characters; as it is when that fails. */
    private fun asciiHost(host: String): String = if (host.all { it.code < 0x80 }) {
        host
    } else {
        try {
            IDN.toASCII(host, IDN.ALLOW_UNASSIGNED)
        } catch (e: IllegalArgumentException) {
            host
        }
    }

    /** Where [hostOf] sits in [url]; an empty range when the address has no host. */
    fun hostRange(url: String): IntRange {
        val schemeEnd = url.indexOf("://").let { if (it < 0) 0 else it + 3 }
        val authorityEnd = url.indexOfAny(charArrayOf('/', '\\', '?', '#'), schemeEnd).let { if (it < 0) url.length else it }
        val at = url.lastIndexOf('@', authorityEnd - 1)
        var from = if (at >= schemeEnd) at + 1 else schemeEnd
        var to = authorityEnd
        if (from < to && url[from] == '[') {
            val close = url.indexOf(']', from)
            if (close in from until to) {
                to = close
                from += 1
            }
        } else {
            val colon = url.indexOf(':', from)
            if (colon in from until to) to = colon
        }
        return from until to
    }

    private fun linkOf(raw: String, start: Int, end: Int): TextLink? {
        val scheme = SCHEME.find(raw)?.groupValues?.get(1)
        if (scheme == null) {
            // `ana@example.com` is an address, not a link
            if (raw.contains('@')) return null
            return TextLink(start, end, "https://$raw", raw)
        }
        val lower = scheme.lowercase()
        if (lower != "http" && lower != "https") return null
        return TextLink(start, end, lower + raw.substring(scheme.length), raw)
    }

    /** [end] moved back over trailing punctuation and over a closing bracket the link never opened. */
    private fun trimmedEnd(text: String, start: Int, end: Int): Int {
        var e = end
        while (e > start) {
            val c = text[e - 1]
            val opener = when (c) {
                ')' -> '('
                ']' -> '['
                '}' -> '{'
                else -> null
            }
            when {
                c in TRAILING_PUNCTUATION -> e--
                opener != null && text.substring(start, e - 1).none { it == opener } -> e--
                else -> return e
            }
        }
        return e
    }
}
