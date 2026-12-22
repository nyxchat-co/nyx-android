package com.nyx.nyxchat.domain.invite

import com.nyx.nyxchat.domain.backup.TestRecoveryWordlist
import com.nyx.nyxchat.domain.invite.WordCodeTestKit.hex
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import java.security.MessageDigest

/** [WordCode] against `word_code_fixture.json`, whose vectors and parse cases an independent reference wrote and nyx-ios reads too. */
class WordCodeTest {
    private val wordCode = WordCodeTestKit.wordCode
    private val seal = WordCodeTestKit.fixture.getAsJsonObject("seal")
    private val code = hex(seal["c"].asString)

    @Test
    fun `the word list is the BIP-39 file the fixture was made from`() {
        assertEquals(
            WordCodeTestKit.fixture["wordlist_sha256"].asString,
            hex(MessageDigest.getInstance("SHA-256").digest(TestRecoveryWordlist.file.readBytes())),
        )
    }

    @Test
    fun `a code shows as the fixture's eight words and 18 letters`() {
        assertEquals(seal.getAsJsonArray("words").map { it.asString }, wordCode.words(code))
        assertEquals(seal["letters"].asString, wordCode.letters(code))
    }

    @Test
    fun `every typed form reads as the fixture says`() {
        for (case in WordCodeTestKit.fixture.getAsJsonArray("parse").map { it.asJsonObject }) {
            val input = case["input"].asString
            val parsed = wordCode.parse(input)
            when (case["result"].asString) {
                "valid" -> assertArrayEquals("'$input'", hex(case["detail"].asString), (parsed as WordCodeParse.Valid).code)
                "unknown_word" -> assertEquals("'$input'", WordCodeParse.UnknownWord(case["detail"].asInt), parsed)
                "checksum" -> assertEquals("'$input'", WordCodeParse.Checksum, parsed)
                "length" -> assertEquals("'$input'", WordCodeParse.Length, parsed)
                else -> error("a case the fixture should not have")
            }
        }
    }
}
