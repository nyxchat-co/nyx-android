package com.nyx.nyxchat.domain.backup

import java.security.MessageDigest
import java.security.SecureRandom

/** Why a typed recovery phrase was refused; checked before the backup file is opened. */
sealed interface PhraseProblem {
    data object WordCount : PhraseProblem

    /** The word at [position], counted from 1, is not in the word list. */
    data class UnknownWord(val position: Int) : PhraseProblem

    data object Checksum : PhraseProblem
}

/** The result of reading typed text as a recovery phrase. */
sealed interface PhraseParse {
    class Valid(val phrase: RecoveryPhrase) : PhraseParse

    data class Invalid(val problem: PhraseProblem) : PhraseParse
}

/**
 * The 2048 words of the BIP-39 English list, in the file's order: a word's line number minus one is
 * its index. A recovery phrase is 12 of them, 128 bits from [SecureRandom] followed by the first 4
 * bits of their SHA-256, cut into 11-bit indices, so a mistyped word is mostly caught before the
 * slow key derivation runs. About one wrong word in sixteen still passes the checksum.
 *
 * The phrase is the backup's passphrase as it is: [RecoveryPhrase.chars] always rebuilds the
 * lowercase words joined by single spaces, and the Android and iOS apps feed those exact bytes to
 * the same Argon2id.
 */
class RecoveryWordlist(private val words: List<String>) {
    init {
        require(words.size == LIST_SIZE) { "The list has $LIST_SIZE words" }
    }

    /** A new phrase from 16 fresh bytes of [random]. */
    fun newPhrase(random: SecureRandom): RecoveryPhrase {
        val entropy = ByteArray(ENTROPY_BYTES)
        try {
            random.nextBytes(entropy)
            return phraseOf(entropy)
        } finally {
            entropy.fill(0)
        }
    }

    /** The phrase that encodes [entropy], 16 bytes. */
    fun phraseOf(entropy: ByteArray): RecoveryPhrase {
        require(entropy.size == ENTROPY_BYTES) { "A phrase takes $ENTROPY_BYTES bytes" }
        val bits = entropy.copyOf(ENTROPY_BYTES + 1)
        bits[ENTROPY_BYTES] = (checksumByte(entropy).toInt() and CHECKSUM_MASK).toByte()
        val indices = IntArray(WORD_COUNT) { word ->
            var index = 0
            for (bit in word * WORD_BITS until (word + 1) * WORD_BITS) {
                index = index shl 1 or (bits[bit / 8].toInt() shr (7 - bit % 8) and 1)
            }
            index
        }
        bits.fill(0)
        return RecoveryPhrase(indices, words)
    }

    /**
     * Reads [text] as a phrase: words split on any white space, upper case folded, so a paste or a
     * keyboard's capital letter does no harm. Nothing of [text] is kept; the caller wipes it. The
     * count is checked first, then each word, then the checksum.
     */
    fun parse(text: CharArray): PhraseParse {
        val bounds = IntArray(2 * (WORD_COUNT + 1))
        var count = 0
        var at = 0
        while (count <= WORD_COUNT) {
            while (at < text.size && isSeparator(text[at])) at++
            if (at == text.size) break
            bounds[2 * count] = at
            while (at < text.size && !isSeparator(text[at])) at++
            bounds[2 * count + 1] = at
            count++
        }
        if (count != WORD_COUNT) return PhraseParse.Invalid(PhraseProblem.WordCount)

        val indices = IntArray(WORD_COUNT)
        for (word in 0 until WORD_COUNT) {
            indices[word] = indexOf(text, bounds[2 * word], bounds[2 * word + 1])
            if (indices[word] < 0) {
                indices.fill(-1)
                return PhraseParse.Invalid(PhraseProblem.UnknownWord(word + 1))
            }
        }
        if (!checksumHolds(indices)) {
            indices.fill(-1)
            return PhraseParse.Invalid(PhraseProblem.Checksum)
        }
        return PhraseParse.Valid(RecoveryPhrase(indices, words))
    }

    /** Up to [limit] words that start with [prefix], in list order. */
    fun startingWith(prefix: CharSequence, limit: Int): List<String> {
        if (prefix.isEmpty()) return emptyList()
        val folded = prefix.map(::fold).joinToString("")
        var low = 0
        var high = words.size
        while (low < high) {
            val mid = (low + high) ushr 1
            if (words[mid] < folded) low = mid + 1 else high = mid
        }
        return words.subList(low, words.size).asSequence().takeWhile { it.startsWith(folded) }.take(limit).toList()
    }

    private fun checksumHolds(indices: IntArray): Boolean {
        val bits = ByteArray(ENTROPY_BYTES + 1)
        for (bit in 0 until WORD_COUNT * WORD_BITS) {
            val set = indices[bit / WORD_BITS] shr (WORD_BITS - 1 - bit % WORD_BITS) and 1
            bits[bit / 8] = (bits[bit / 8].toInt() or (set shl (7 - bit % 8))).toByte()
        }
        val entropy = bits.copyOf(ENTROPY_BYTES)
        val holds = (checksumByte(entropy).toInt() and CHECKSUM_MASK) == (bits[ENTROPY_BYTES].toInt() and CHECKSUM_MASK)
        bits.fill(0)
        entropy.fill(0)
        return holds
    }

    private fun checksumByte(entropy: ByteArray): Byte {
        val digest = MessageDigest.getInstance("SHA-256").digest(entropy)
        val first = digest[0]
        digest.fill(0)
        return first
    }

    /** Binary search of the folded `text[start, end)` in the sorted list; -1 when it is not there. */
    private fun indexOf(text: CharArray, start: Int, end: Int): Int {
        var low = 0
        var high = words.size - 1
        while (low <= high) {
            val mid = (low + high) ushr 1
            val order = compare(text, start, end, words[mid])
            when {
                order == 0 -> return mid
                order < 0 -> high = mid - 1
                else -> low = mid + 1
            }
        }
        return -1
    }

    private fun compare(text: CharArray, start: Int, end: Int, word: String): Int {
        val shared = minOf(end - start, word.length)
        for (i in 0 until shared) {
            val order = fold(text[start + i]) - word[i]
            if (order != 0) return order
        }
        return (end - start) - word.length
    }
}

/**
 * Twelve words of a [RecoveryWordlist], held as indices so no `String` carries the phrase until the
 * user taps Copy. [wipe] drops them; a wiped phrase has no words.
 */
class RecoveryPhrase internal constructor(private val indices: IntArray, private val list: List<String>) {
    /** The words in order, entries of the word list. */
    val words: List<String> get() = indices.filter { it >= 0 }.map { list[it] }

    /** The key-derivation input: the words joined by single spaces. The caller wipes the array. */
    fun chars(): CharArray {
        val words = words
        val out = CharArray(words.sumOf { it.length } + maxOf(words.size - 1, 0))
        var at = 0
        for ((n, word) in words.withIndex()) {
            if (n > 0) out[at++] = ' '
            word.toCharArray(out, at, 0, word.length)
            at += word.length
        }
        return out
    }

    /** Whether [typed], ignoring case and surrounding white space, is the word at [position], counted from 1. */
    fun hasWordAt(position: Int, typed: CharArray): Boolean {
        val word = words.getOrNull(position - 1) ?: return false
        var start = 0
        var end = typed.size
        while (start < end && isSeparator(typed[start])) start++
        while (end > start && isSeparator(typed[end - 1])) end--
        return end - start == word.length && word.indices.all { fold(typed[start + it]) == word[it] }
    }

    fun wipe() {
        indices.fill(-1)
    }

    override fun toString() = "RecoveryPhrase(${indices.count { it >= 0 }} words)"
}

private fun isSeparator(c: Char) = Character.isWhitespace(c) || Character.isSpaceChar(c)

/** Lower case for A-Z only, with no locale in play: the list is plain ASCII. */
private fun fold(c: Char) = if (c in 'A'..'Z') c + ('a' - 'A') else c

private const val LIST_SIZE = 2048
private const val ENTROPY_BYTES = 16
private const val WORD_COUNT = 12
private const val WORD_BITS = 11

/** The top four bits of a byte: the checksum of a 12-word phrase. */
private const val CHECKSUM_MASK = 0xF0
