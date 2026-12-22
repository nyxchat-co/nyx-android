package com.nyx.nyxchat.domain.backup

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.MessageDigest
import java.security.SecureRandom

/**
 * The recovery phrase against `recovery_phrase_fixture.json`, which nyx-ios reuses: the same
 * entropy gives the same words, and the same words give the same key, on both platforms. The key
 * column needs Navia's Argon2id and is asserted by the iOS tests.
 */
class RecoveryPhraseTest {
    private val listFile = TestRecoveryWordlist.file
    private val fixture: JsonObject = JsonParser.parseString(
        RecoveryPhraseTest::class.java.classLoader!!.getResourceAsStream("recovery_phrase_fixture.json")!!.use { String(it.readBytes(), Charsets.UTF_8) },
    ).asJsonObject
    private val wordlist = TestRecoveryWordlist.wordlist

    private fun JsonObject.objects(name: String) = getAsJsonArray(name).map { it.asJsonObject }

    private fun JsonObject.text(name: String) = get(name).asString

    private fun hex(text: String) = ByteArray(text.length / 2) { text.substring(2 * it, 2 * it + 2).toInt(16).toByte() }

    private fun valid(parse: PhraseParse): RecoveryPhrase = (parse as PhraseParse.Valid).phrase

    @Test
    fun `the word list is the BIP-39 English file`() {
        val words = listFile.readLines()

        assertEquals(fixture.text("wordlist_sha256"), MessageDigest.getInstance("SHA-256").digest(listFile.readBytes()).joinToString("") { "%02x".format(it) })
        assertEquals(2048, words.size)
        assertEquals(words.sorted(), words)
        assertTrue(words.all { Regex("[a-z]{3,8}").matches(it) })
    }

    @Test
    fun `entropy gives the fixture's words and the words read back as the same phrase`() {
        for (vector in fixture.objects("vectors")) {
            val expected = vector.text("phrase").toCharArray()

            assertArrayEquals(vector.text("phrase"), expected, wordlist.phraseOf(hex(vector.text("entropy"))).chars())
            assertArrayEquals(vector.text("phrase"), expected, valid(wordlist.parse(vector.text("phrase").toCharArray())).chars())
        }
    }

    @Test
    fun `a phrase that is not twelve listed words with a matching checksum is refused`() {
        val problems = mapOf(
            "checksum" to PhraseProblem.Checksum,
            "word_count" to PhraseProblem.WordCount,
        )
        for (reject in fixture.objects("rejects")) {
            val expected = if (reject.text("problem") == "unknown_word") PhraseProblem.UnknownWord(reject.get("position").asInt) else problems.getValue(reject.text("problem"))

            assertEquals(reject.text("phrase"), PhraseParse.Invalid(expected), wordlist.parse(reject.text("phrase").toCharArray()))
        }
    }

    @Test
    fun `capitals, tabs, line breaks and padding read as the canonical phrase`() {
        for (accept in fixture.objects("accepts")) {
            val phrase = valid(wordlist.parse(accept.text("phrase").toCharArray()))

            assertArrayEquals(accept.text("canonical").toCharArray(), phrase.chars())
        }
    }

    @Test
    fun `a new phrase takes 16 bytes of the random source`() {
        val bytes = hex("7f7f7f7f7f7f7f7f7f7f7f7f7f7f7f7f")
        val random = object : SecureRandom() {
            override fun nextBytes(target: ByteArray) {
                bytes.copyInto(target)
            }
        }

        assertArrayEquals(wordlist.phraseOf(bytes).chars(), wordlist.newPhrase(random).chars())
    }

    @Test
    fun `a wiped phrase holds no words and a phrase never prints them`() {
        val phrase = wordlist.phraseOf(ByteArray(16))
        val printed = phrase.toString()

        phrase.wipe()

        assertTrue(phrase.words.isEmpty())
        assertEquals(0, phrase.chars().size)
        assertFalse(printed.contains("abandon"))
    }

    @Test
    fun `typed words are checked by position, ignoring case and padding`() {
        val phrase = wordlist.phraseOf(hex("7f7f7f7f7f7f7f7f7f7f7f7f7f7f7f7f"))

        assertTrue(phrase.hasWordAt(2, " WINNER ".toCharArray()))
        assertFalse(phrase.hasWordAt(2, "legal".toCharArray()))
        assertFalse(phrase.hasWordAt(2, "winne".toCharArray()))
    }

    @Test
    fun `suggestions are the first words with the prefix, in any case`() {
        assertEquals(listOf("abandon", "ability", "able", "about"), wordlist.startingWith("Ab", 4))
        assertEquals(listOf("zoo"), wordlist.startingWith("zoo", 4))
        assertTrue(wordlist.startingWith("qq", 4).isEmpty())
    }
}
