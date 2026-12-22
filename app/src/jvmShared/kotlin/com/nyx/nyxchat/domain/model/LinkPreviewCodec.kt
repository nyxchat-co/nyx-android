package com.nyx.nyxchat.domain.model

import org.json.JSONException
import org.json.JSONObject
import java.util.Base64

/**
 * The `link_preview` object a message body carries next to its text (`docs/protocols/whistles.md`, "Messages, receipts and the ratchet"):
 * `{"url": "https://…", "title": "…", "description": "…"?, "thumb": "<base64 JPEG>"?}`. No `site`
 * is sent; a receiver derives the host from `url`.
 *
 * The same codec reads the object off the wire, with the receiver's rules ([decode]), and keeps a
 * preview in the database, where the thumbnail lives in a column of its own ([encodeStored],
 * [decodeStored]). Pure `org.json` and the JDK, so the domain's inbound handler and the data layer
 * share one definition.
 */
object LinkPreviewCodec {

    /** Longest title, in code points. A longer one is cut. */
    const val MAX_TITLE_CODE_POINTS = 200

    /** Longest description, in code points. A longer one is cut. */
    const val MAX_DESCRIPTION_CODE_POINTS = 300

    /** Largest thumbnail, in bytes of JPEG. */
    const val MAX_THUMB_BYTES = 32_768

    /** Longest `url`, in UTF-16 units; a longer one is neither previewed nor accepted. */
    const val MAX_URL_LENGTH = 2_048

    const val FIELD_LINK_PREVIEW = "link_preview"
    private const val FIELD_URL = "url"
    private const val FIELD_TITLE = "title"
    private const val FIELD_DESCRIPTION = "description"
    private const val FIELD_THUMB = "thumb"
    private const val FIELD_HAS_THUMB = "has_thumb"

    private const val HTTPS_PREFIX = "https://"

    // Base64 of MAX_THUMB_BYTES bytes, padded, with a little slack so an exact fit is never refused
    private const val MAX_THUMB_BASE64_LENGTH = (MAX_THUMB_BYTES + 2) / 3 * 4

    /** Whether [url] is one a preview may name: https with something after the scheme, and not over [MAX_URL_LENGTH]. */
    fun isPreviewableUrl(url: String): Boolean = url.length in (HTTPS_PREFIX.length + 1)..MAX_URL_LENGTH &&
        url.startsWith(HTTPS_PREFIX, ignoreCase = true) &&
        hasPlainAuthority(url)

    /**
     * Whether the address names its host plainly: no backslash anywhere (a browser reads `\` as `/`,
     * so `https://evil.com\@bank.com` goes to evil.com) and no user info before an `@` in the
     * authority, which ends at the first `/`, `?` or `#`.
     */
    private fun hasPlainAuthority(url: String): Boolean {
        if (url.indexOf('\\') >= 0) return false
        val authorityEnd = url.indexOfAny(charArrayOf('/', '?', '#'), HTTPS_PREFIX.length).let { if (it < 0) url.length else it }
        return url.indexOf('@', HTTPS_PREFIX.length).let { it < 0 || it >= authorityEnd }
    }

    /**
     * [text] without what could make it read differently from what it is: control characters
     * become a space and every format character (bidi controls, zero-width characters, the byte
     * order mark) goes. The title and description of a preview are peer-written words.
     */
    private fun cleaned(text: String): String {
        val out = StringBuilder(text.length)
        var i = 0
        while (i < text.length) {
            val cp = text.codePointAt(i)
            i += Character.charCount(cp)
            when {
                Character.isISOControl(cp) -> out.append(' ')
                Character.getType(cp) == Character.FORMAT.toInt() -> Unit
                else -> out.appendCodePoint(cp)
            }
        }
        return out.toString()
    }

    /** Whether [bytes] open like a JPEG: the start-of-image marker and the one that follows it. */
    fun looksLikeJpeg(bytes: ByteArray): Boolean = bytes.size > 3 &&
        bytes[0] == 0xFF.toByte() &&
        bytes[1] == 0xD8.toByte() &&
        bytes[2] == 0xFF.toByte()

    /**
     * [preview] as its wire object: U+0000 removed from every string, the title and description
     * cut to their limits, and a thumbnail over [MAX_THUMB_BYTES] left out.
     */
    fun toJson(preview: LinkPreview): JSONObject = JSONObject().apply {
        put(FIELD_URL, MessageText.withoutNul(preview.url))
        put(FIELD_TITLE, cut(MessageText.withoutNul(preview.title), MAX_TITLE_CODE_POINTS))
        preview.description?.let { cut(MessageText.withoutNul(it), MAX_DESCRIPTION_CODE_POINTS) }
            ?.takeIf { it.isNotEmpty() }
            ?.let { put(FIELD_DESCRIPTION, it) }
        preview.thumb?.takeIf { it.size <= MAX_THUMB_BYTES && looksLikeJpeg(it) }
            ?.let { put(FIELD_THUMB, Base64.getEncoder().encodeToString(it)) }
    }

    /**
     * The preview [json] holds for a message with [text], or null when the receiver drops it
     * (the text stays): the conversation is a whistle, `url` is not https or does not occur
     * verbatim in [text], the title is blank, or the thumbnail is over [MAX_THUMB_BYTES] or is
     * not a JPEG. An over-long title or description is cut.
     */
    fun decode(json: JSONObject, text: String, isWhistle: Boolean): LinkPreview? {
        if (isWhistle) return null
        val url = (json.opt(FIELD_URL) as? String)?.let(MessageText::withoutNul) ?: return null
        if (!isPreviewableUrl(url) || !text.contains(url)) return null
        val title = (json.opt(FIELD_TITLE) as? String)?.let(MessageText::withoutNul)?.let(::cleaned)?.let { cut(it, MAX_TITLE_CODE_POINTS) }
            ?.takeIf { it.isNotBlank() } ?: return null
        val description = (json.opt(FIELD_DESCRIPTION) as? String)?.let(MessageText::withoutNul)?.let(::cleaned)
            ?.let { cut(it, MAX_DESCRIPTION_CODE_POINTS) }?.takeIf { it.isNotBlank() }
        val thumb = when (val raw = json.opt(FIELD_THUMB)) {
            null, JSONObject.NULL -> null
            is String -> thumbOf(raw) ?: return null
            else -> return null
        }
        return LinkPreview(url, title, description, thumb)
    }

    /** The url, title and description of [preview] as the JSON the database keeps; the thumbnail has its own column. */
    fun encodeStored(preview: LinkPreview): String = toJson(preview.copy(thumb = null)).apply {
        if (preview.hasThumb) put(FIELD_HAS_THUMB, true)
    }.toString()

    /** The preview a row keeps: [stored] and [thumb], or null when [stored] is missing or unreadable. */
    fun decodeStored(stored: String?): LinkPreview? {
        if (stored.isNullOrBlank()) return null
        val json = try {
            JSONObject(stored)
        } catch (e: JSONException) {
            return null
        }
        val url = json.opt(FIELD_URL) as? String ?: return null
        val title = json.opt(FIELD_TITLE) as? String ?: return null
        if (!isPreviewableUrl(url) || title.isBlank()) return null
        return LinkPreview(
            url = url,
            title = cut(title, MAX_TITLE_CODE_POINTS),
            description = (json.opt(FIELD_DESCRIPTION) as? String)?.let { cut(it, MAX_DESCRIPTION_CODE_POINTS) },
            hasThumb = json.optBoolean(FIELD_HAS_THUMB, false),
        )
    }

    /** The bytes of a base64 thumbnail, or null when it is not base64, is over the limit or does not open like a JPEG. */
    private fun thumbOf(encoded: String): ByteArray? {
        // Measured before decoding, so a huge string costs no allocation
        if (encoded.length > MAX_THUMB_BASE64_LENGTH) return null
        val bytes = try {
            Base64.getDecoder().decode(encoded)
        } catch (e: IllegalArgumentException) {
            return null
        }
        return bytes.takeIf { it.size <= MAX_THUMB_BYTES && looksLikeJpeg(it) }
    }

    /** [text] cut to [limit] code points without splitting a surrogate pair. */
    private fun cut(text: String, limit: Int): String {
        if (text.codePointCount(0, text.length) <= limit) return text
        return text.substring(0, text.offsetByCodePoints(0, limit))
    }
}
