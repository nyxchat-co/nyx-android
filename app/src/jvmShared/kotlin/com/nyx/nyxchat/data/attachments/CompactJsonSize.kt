package com.nyx.nyxchat.data.attachments

import com.nyx.nyxchat.utils.memberNames
import org.json.JSONArray
import org.json.JSONObject

/**
 * The byte length of a JSON value this app built, written compactly, the way it crosses the wire.
 *
 * Navia packs a body as serde_json's compact form: no whitespace, `"`, `\` and the C0 controls
 * escaped (`\b \f \n \r \t` as two bytes, the other C0 controls as six), everything else written
 * as UTF-8 as it is. `JSONObject.toString()` does not measure that: it escapes `/` and U+2028 too.
 * Member order does not change the length.
 *
 * The count is exact for strings, booleans, null and `Int` or `Long` integers, which is all an
 * outgoing descriptor holds ([AttachmentDescriptorCodec.build]). Any other value, a `Double`
 * above all, reads as over the limit: `org.json` keeps an integer beyond `Long`, and every
 * number with a fraction or an exponent, as a `Double`, and writes it back in its own form, so
 * the digits the sender wrote are gone. This is therefore no measure of a peer's body; a receiver
 * measures the text Navia hands over instead ([AttachmentDescriptorCodec.parse]).
 */
internal object CompactJsonSize {

    /**
     * The compact UTF-8 length of [value], or some number above [limit] as soon as the count
     * passes it or [value] holds a value this cannot measure exactly: a 64 KiB cap needs no more
     * than that to answer.
     *
     * @throws IllegalArgumentException if [limit] is negative or `Int.MAX_VALUE`, which leaves
     * no number above it.
     */
    fun of(value: JSONObject, limit: Int): Int {
        require(limit in 0 until Int.MAX_VALUE) { "The limit needs a number above it" }
        val counter = Counter(limit)
        counter.measure(value)
        return counter.total
    }

    private class Counter(private val limit: Int) {
        var total = 0
            private set

        private val over get() = total > limit

        fun measure(value: Any?) {
            if (over) return
            when (value) {
                null, JSONObject.NULL -> add(NULL_LENGTH)
                is String -> string(value)
                is Boolean -> add(if (value) TRUE_LENGTH else FALSE_LENGTH)
                is Int, is Long -> add(value.toString().length)
                is JSONObject -> obj(value)
                is JSONArray -> array(value)
                else -> total = limit + 1
            }
        }

        private fun obj(value: JSONObject) {
            add(2)
            var first = true
            for (name in value.memberNames()) {
                if (over) break
                if (!first) add(1)
                first = false
                string(name)
                add(1)
                measure(value.opt(name))
            }
        }

        private fun array(value: JSONArray) {
            add(2)
            for (index in 0 until value.length()) {
                if (over) return
                if (index > 0) add(1)
                measure(value.opt(index))
            }
        }

        private fun string(value: String) {
            var length = 2
            var index = 0
            while (index < value.length) {
                val char = value[index]
                length += when {
                    char == '"' || char == '\\' -> 2
                    char == '\b' || char == '\u000C' || char == '\n' || char == '\r' || char == '\t' -> 2
                    char < ' ' -> 6
                    char.code < 0x80 -> 1
                    char.code < 0x800 -> 2
                    Character.isHighSurrogate(char) && index + 1 < value.length && Character.isLowSurrogate(value[index + 1]) -> {
                        index++
                        4
                    }
                    else -> 3
                }
                index++
                if (total + length > limit) break
            }
            add(length)
        }

        private fun add(bytes: Int) {
            total += bytes
        }
    }

    private const val NULL_LENGTH = 4
    private const val TRUE_LENGTH = 4
    private const val FALSE_LENGTH = 5
}
