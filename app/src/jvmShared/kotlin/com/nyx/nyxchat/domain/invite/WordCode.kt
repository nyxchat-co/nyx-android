package com.nyx.nyxchat.domain.invite

import com.nyx.nyxchat.domain.backup.Bip39Words
import java.security.MessageDigest
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton

/** The result of reading typed or pasted text as a one-time code. */
sealed interface WordCodeParse {
    /** The 10 bytes of the code; the caller wipes them. */
    class Valid(val code: ByteArray) : WordCodeParse {
        override fun toString(): String = "Valid"
    }

    /** The word at [position], counted from 1, is not in the list and is not one edit from a word. */
    data class UnknownWord(val position: Int) : WordCodeParse

    /** The words or letters read, but their check byte does not hold. */
    data object Checksum : WordCodeParse

    /** Neither eight words nor 18 letters. */
    data object Length : WordCodeParse
}

/**
 * The shown forms of a one-time code `c` (80 bits) and the reading of text back into it
 * (`docs/protocols/word-codes.md`). The 88 bits `c || chk` with `chk = SHA-256("nyx-code/1 check" || c)[0]` are
 * eight 11-bit indices into the BIP-39 English list, or 18 Crockford base32 characters.
 *
 * Reading is for text a person typed or pasted: case, spacing, numbering and punctuation do not
 * matter, a word may be cut to its first four letters or be one edit off, and eight words inside a
 * longer text are found. A bad check is told here, before any network or Argon2 work.
 */
@Singleton
class WordCode @Inject constructor(words: Bip39Words) {
    private val words = words.list
    private val indexOf = this.words.withIndex().associate { it.value to it.index }
    private val byPrefix = this.words.withIndex().groupBy({ it.value.take(PREFIX) }, { it.index })

    /** The eight words of [code]. */
    fun words(code: ByteArray): List<String> {
        val bits = bitsOf(code)
        return List(WORDS) { words[readBits(bits, it * WORD_BITS, WORD_BITS)] }
    }

    /** The 18 letters of [code], as `XXXXXX-XXXXXX-XXXXXX`. */
    fun letters(code: ByteArray): String {
        val bits = bitsOf(code)
        return List(LETTERS) { CROCKFORD[readBits(bits, it * 5, 5)] }.chunked(6).joinToString("-") { it.joinToString("") }
    }

    fun parse(text: String): WordCodeParse {
        val tokens = Regex("[a-z]+").findAll(text.lowercase(Locale.ROOT)).map { it.value }.toList()
        val fromWords = if (tokens.size >= WORDS) readWords(tokens) else null
        if (fromWords is WordCodeParse.Valid) return fromWords
        val fromLetters = readLetters(text)
        return if (fromLetters is WordCodeParse.Valid || fromWords == null) fromLetters else fromWords
    }

    private fun readWords(tokens: List<String>): WordCodeParse {
        val resolved = tokens.map(::resolve)
        if (tokens.size == WORDS) {
            val missing = resolved.indexOf(null)
            if (missing >= 0) return WordCodeParse.UnknownWord(missing + 1)
            return codeOf(resolved.map { it!! })?.let { WordCodeParse.Valid(it) } ?: WordCodeParse.Checksum
        }
        var windows = 0
        val found = mutableListOf<ByteArray>()
        for (start in 0..tokens.size - WORDS) {
            val window = resolved.subList(start, start + WORDS)
            if (null in window) continue
            windows++
            codeOf(window.map { it!! })?.let(found::add)
        }
        if (found.isNotEmpty() && found.all { it.contentEquals(found[0]) }) {
            found.drop(1).forEach { it.fill(0) }
            return WordCodeParse.Valid(found[0])
        }
        found.forEach { it.fill(0) }
        return if (windows > 0) WordCodeParse.Checksum else WordCodeParse.Length
    }

    /** The list index of [token]: the word itself, else the one word that starts with its first four letters, else the one word an edit away. */
    private fun resolve(token: String): Int? {
        indexOf[token]?.let { return it }
        if (token.length >= PREFIX) byPrefix[token.take(PREFIX)]?.singleOrNull()?.let { return it }
        return words.indices.filter { withinOneEdit(token, words[it]) }.singleOrNull()
    }

    /** The code the eight [indices] spell, or null when their check byte does not hold. */
    private fun codeOf(indices: List<Int>): ByteArray? {
        val bits = ByteArray(WORDS * WORD_BITS / 8)
        indices.forEachIndexed { word, index ->
            for (bit in 0 until WORD_BITS) {
                if (index shr (WORD_BITS - 1 - bit) and 1 == 1) setBit(bits, word * WORD_BITS + bit)
            }
        }
        return codeIfChecked(bits)
    }

    private fun readLetters(text: String): WordCodeParse {
        val flat = text.filter { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' }.uppercase(Locale.ROOT).map {
            when (it) {
                'O' -> '0'
                'I', 'L' -> '1'
                else -> it
            }
        }
        if (flat.size != LETTERS) return WordCodeParse.Length
        val values = flat.map { CROCKFORD.indexOf(it) }
        if (values.any { it < 0 }) return WordCodeParse.Length
        val bits = ByteArray(LETTERS * 5 / 8 + 1)
        values.forEachIndexed { letter, value ->
            for (bit in 0 until 5) {
                if (value shr (4 - bit) and 1 == 1) setBit(bits, letter * 5 + bit)
            }
        }
        // The two bits after the 88 are padding and must be zero
        if (readBits(bits, CHECKED_BITS, 2) != 0) return WordCodeParse.Checksum
        return codeIfChecked(bits.copyOf(CHECKED_BITS / 8))?.let { WordCodeParse.Valid(it) } ?: WordCodeParse.Checksum
    }

    private fun codeIfChecked(bits: ByteArray): ByteArray? {
        val code = bits.copyOf(CODE_BYTES)
        return if (MessageDigest.isEqual(byteArrayOf(bits[CODE_BYTES]), byteArrayOf(checkByte(code)))) code else null
    }

    private fun bitsOf(code: ByteArray): ByteArray {
        require(code.size == CODE_BYTES) { "A code is $CODE_BYTES bytes" }
        return code + checkByte(code) + 0
    }

    private fun readBits(bits: ByteArray, from: Int, count: Int): Int {
        var value = 0
        for (bit in from until from + count) {
            value = value shl 1 or (bits[bit / 8].toInt() shr (7 - bit % 8) and 1)
        }
        return value
    }

    private fun setBit(bits: ByteArray, at: Int) {
        bits[at / 8] = (bits[at / 8].toInt() or (0x80 shr (at % 8))).toByte()
    }

    private companion object {
        const val CODE_BYTES = 10
        const val WORDS = 8
        const val WORD_BITS = 11
        const val LETTERS = 18
        const val CHECKED_BITS = 88
        const val PREFIX = 4
        const val CROCKFORD = "0123456789ABCDEFGHJKMNPQRSTVWXYZ"
        val CHECK_LABEL = "nyx-code/1 check".toByteArray(Charsets.UTF_8)

        fun checkByte(code: ByteArray): Byte = MessageDigest.getInstance("SHA-256").digest(CHECK_LABEL + code)[0]

        /** Whether [a] and [b] differ by one substitution, insertion, deletion or swap of neighbours. */
        fun withinOneEdit(a: String, b: String): Boolean {
            if (a == b || kotlin.math.abs(a.length - b.length) > 1) return false
            if (a.length == b.length) {
                val diff = a.indices.filter { a[it] != b[it] }
                return diff.size == 1 || (diff.size == 2 && diff[1] == diff[0] + 1 && a[diff[0]] == b[diff[1]] && a[diff[1]] == b[diff[0]])
            }
            val (short, long) = if (a.length < b.length) a to b else b to a
            return long.indices.any { long.removeRange(it, it + 1) == short }
        }
    }
}
