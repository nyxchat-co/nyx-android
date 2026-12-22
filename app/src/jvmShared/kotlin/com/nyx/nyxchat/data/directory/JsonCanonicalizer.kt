package com.nyx.nyxchat.data.directory

import com.nyx.nyxchat.utils.memberNames
import org.json.JSONArray
import org.json.JSONObject
import java.math.BigInteger
import java.util.Locale

/**
 * RFC 8785 JSON Canonicalization Scheme (JCS), restricted to the grammar the signed organisation
 * directory uses (`docs/protocols/whistles.md`, "Signed directory").
 *
 * The signature covers *bytes*, not a JSON document, so the app and the Rust signer have to agree
 * on exactly one serialisation of the same values. Round-tripping through
 * [JSONObject.toString] would not do: `org.json` neither sorts keys nor pins the escaping, so two
 * runs of the same parser can produce different bytes for one document.
 *
 * What this implementation guarantees, and what the shared test vector in
 * `app/src/test/resources/directory_fixture.json` pins byte for byte:
 *
 * - object members sorted by the UTF-16 code units of their names (Kotlin's [String.compareTo]);
 * - no whitespace anywhere;
 * - strings carry only the mandatory JSON escapes — `\"`, `\\`, and U+0000–U+001F using
 *   `\b \t \n \f \r` where those exist and a lowercase four-digit escape otherwise.
 *   Everything else, including all non-ASCII, is written literally and encoded as UTF-8;
 * - numbers are integers written as plain digits, because the directory forbids floats outright.
 *   A non-integral number is a canonicalisation failure rather than something to round.
 *
 * The full RFC 8785 number rules (ECMAScript `Number::toString`) are deliberately not implemented:
 * the directory grammar has no floats, so accepting one would mean signing bytes this code cannot
 * reproduce.
 */
object JsonCanonicalizer {

    /**
     * The canonical UTF-8 bytes of [value].
     *
     * Callers hand this the parsed document **with the `sig` member already removed** — the
     * signature covers the document without its own signature.
     *
     * @throws JsonCanonicalizationException if the document contains a non-integral number or a
     * value type outside the JCS grammar.
     */
    fun canonicalize(value: JSONObject): ByteArray = buildString { writeObject(value, this) }.toByteArray(Charsets.UTF_8)

    private fun writeValue(value: Any?, out: StringBuilder) {
        when {
            value == null || value === JSONObject.NULL -> out.append("null")
            value is JSONObject -> writeObject(value, out)
            value is JSONArray -> writeArray(value, out)
            value is String -> writeString(value, out)
            value is Boolean -> out.append(if (value) "true" else "false")
            value is Int || value is Long || value is Short || value is Byte || value is BigInteger -> out.append(value.toString())
            // org.json parses any number it cannot fit in a Long as a Double, so this is where an
            // out-of-range integer and a genuine float both land. Both are outside the grammar.
            value is Number -> throw JsonCanonicalizationException("Non-integral number in a document that allows integers only")
            else -> throw JsonCanonicalizationException("Unsupported JSON value type: ${value.javaClass.simpleName}")
        }
    }

    private fun writeObject(value: JSONObject, out: StringBuilder) {
        // Sorted by UTF-16 code units, which is what String.compareTo compares on the JVM.
        val names = value.memberNames().sorted()

        out.append('{')
        names.forEachIndexed { index, name ->
            if (index > 0) out.append(',')
            writeString(name, out)
            out.append(':')
            writeValue(value.opt(name), out)
        }
        out.append('}')
    }

    private fun writeArray(value: JSONArray, out: StringBuilder) {
        out.append('[')
        for (index in 0 until value.length()) {
            if (index > 0) out.append(',')
            writeValue(value.opt(index), out)
        }
        out.append(']')
    }

    /**
     * Writes a JSON string with the minimal escape set.
     *
     * Iterating UTF-16 code units rather than code points is correct here: every character that
     * needs escaping is in the BMP, and a surrogate pair passes through untouched to be encoded
     * as UTF-8 by the caller.
     */
    private fun writeString(value: String, out: StringBuilder) {
        out.append('"')
        for (char in value) {
            when {
                char == '"' -> out.append("\\\"")
                char == '\\' -> out.append("\\\\")
                char == '\b' -> out.append("\\b")
                char == '\t' -> out.append("\\t")
                char == '\n' -> out.append("\\n")
                char == FORM_FEED -> out.append("\\f")
                char == '\r' -> out.append("\\r")
                char < ' ' -> out.append(String.format(Locale.ROOT, "\\u%04x", char.code))
                else -> out.append(char)
            }
        }
        out.append('"')
    }

    /** U+000C; spelled out because a literal form feed in source is invisible. */
    private const val FORM_FEED = '\u000C'
}

/** A document that cannot be canonicalised, and therefore cannot be verified. */
class JsonCanonicalizationException(message: String) : Exception(message)
