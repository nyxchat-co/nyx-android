package com.nyx.nyxchat.domain.model

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/**
 * One `@Name` of a group message: [len] UTF-16 code units of the wire text from [start], naming the
 * member whose group DID is [did].
 */
data class Mention(val start: Int, val len: Int, val did: String) {
    // A DID names a member of a private group
    override fun toString(): String = "Mention(start=$start, len=$len)"

    val end: Int get() = start + len
}

/**
 * The `mentions` field of a group message body: `[{"start", "len", "did"}]`, offsets in UTF-16 code
 * units of the wire `text` (after U+0000 removal, formatting markers included).
 *
 * One structural check, [decode], for the wire, the database and the composer alike. Membership is
 * not part of it: rosters lag and differ per member, so a DID this device does not know un-styles
 * that one entry when the bubble is drawn, and never costs a recipient the rest.
 */
object MentionsCodec {

    const val FIELD_MENTIONS = "mentions"
    const val MAX_MENTIONS = 20

    private const val FIELD_START = "start"
    private const val FIELD_LEN = "len"
    private const val FIELD_DID = "did"
    private const val MIN_LEN = 2

    // An `@` and the 64 code points a display name holds, every one of them outside the BMP
    private const val MAX_LEN = 129

    /**
     * The mentions [value] holds, checked against [text]; empty when [value] is not an array or
     * any of it breaks a rule, so a bad entry drops the whole array and never the text.
     */
    fun decode(value: Any?, text: String): List<Mention> {
        val array = value as? JSONArray ?: return emptyList()
        if (array.length() !in 1..MAX_MENTIONS) return emptyList()
        val out = ArrayList<Mention>(array.length())
        var previousEnd = 0L
        for (i in 0 until array.length()) {
            val entry = array.opt(i) as? JSONObject ?: return emptyList()
            val start = wholeNumber(entry.opt(FIELD_START)) ?: return emptyList()
            val len = wholeNumber(entry.opt(FIELD_LEN)) ?: return emptyList()
            val did = entry.opt(FIELD_DID) as? String ?: return emptyList()
            // Compared by subtraction: start + len overflows for a start near Long.MAX_VALUE
            if (start < previousEnd || start >= text.length || len !in MIN_LEN..MAX_LEN || len > text.length - start) return emptyList()
            val end = start + len
            if (text[start.toInt()] != '@' || splitsPair(text, end.toInt())) return emptyList()
            if (!did.startsWith("did:") || did.indexOf('\u0000') >= 0 || did.toByteArray(Charsets.UTF_8).size > ReplyToCodec.MAX_DID_BYTES) return emptyList()
            out += Mention(start.toInt(), len.toInt(), did)
            previousEnd = end
        }
        return out
    }

    /** The field value of [mentions], in the member order the wire fixes. */
    fun toJson(mentions: List<Mention>): JSONArray = JSONArray().apply {
        mentions.forEach { put(JSONObject().put(FIELD_START, it.start).put(FIELD_LEN, it.len).put(FIELD_DID, it.did)) }
    }

    /** What the database keeps for [mentions]: the array as text, or null for none. */
    fun encodeStored(mentions: List<Mention>): String? = mentions.takeIf { it.isNotEmpty() }?.let { toJson(it).toString() }

    /** The mentions a row kept, checked again against [text]: a stored range that no longer fits is none. */
    fun decodeStored(json: String?, text: String): List<Mention> {
        if (json.isNullOrEmpty()) return emptyList()
        return try {
            decode(JSONArray(json), text)
        } catch (e: JSONException) {
            emptyList()
        }
    }

    /** [mentions] as [decode] would read them from the wire under [text]: all of them, or none. */
    fun checked(mentions: List<Mention>, text: String): List<Mention> = if (mentions.isEmpty()) mentions else decode(toJson(mentions), text)

    // Int and Long only: a Double or a String is not an offset, and Long keeps 2^32 + 3 from wrapping to 3
    private fun wholeNumber(value: Any?): Long? = when (value) {
        is Int -> value.toLong()
        is Long -> value
        else -> null
    }

    private fun splitsPair(text: String, end: Int): Boolean = end in 1 until text.length && text[end].isLowSurrogate() && text[end - 1].isHighSurrogate()
}
