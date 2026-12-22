package com.nyx.nyxchat.domain.invite

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.nyx.nyxchat.domain.backup.Bip39Words
import com.nyx.nyxchat.domain.backup.TestRecoveryWordlist
import com.nyx.nyxchat.domain.crypto.Argon2Kdf
import com.nyx.nyxchat.domain.crypto.Argon2Params
import java.security.MessageDigest

/** The BIP-39 list, the shared word-code fixture and a stand-in for Navia's Argon2id, for the tests of word codes. */
object WordCodeTestKit {
    val wordCode = WordCode(Bip39Words(TestRecoveryWordlist.file.readLines()))

    val fixture: JsonObject = JsonParser.parseString(
        WordCodeTestKit::class.java.classLoader!!.getResourceAsStream("word_code_fixture.json")!!.use { String(it.readBytes(), Charsets.UTF_8) },
    ).asJsonObject

    fun hex(text: String) = ByteArray(text.length / 2) { text.substring(2 * it, 2 * it + 2).toInt(16).toByte() }

    fun hex(bytes: ByteArray) = bytes.joinToString("") { "%02x".format(it) }

    /** SHA-256 of the secret and the salt: fast, and a function of both, which is all a test that does not read the fixture's vectors needs of Argon2id. */
    val hashArgon2 = object : Argon2Kdf {
        override suspend fun derive(secret: ByteArray, salt: ByteArray, params: Argon2Params): ByteArray = MessageDigest.getInstance("SHA-256").digest(secret + salt)
    }

    /**
     * Answers the Argon2id calls the fixture lists with the outputs the independent reference computed, and any other call with
     * [hashArgon2]'s answer, so a changed input changes the output as it would with Argon2id.
     */
    val fixtureArgon2 = object : Argon2Kdf {
        private val table = fixture.getAsJsonArray("argon2_calls").associate {
            val call = it.asJsonObject
            (call["secret"].asString + "/" + call["salt"].asString) to hex(call["out"].asString)
        }

        override suspend fun derive(secret: ByteArray, salt: ByteArray, params: Argon2Params): ByteArray {
            check(params == Argon2Params(65536, 3, 1)) { "The cost of a word code is fixed" }
            return table[hex(secret) + "/" + hex(salt)]?.copyOf() ?: hashArgon2.derive(secret, salt, params)
        }
    }
}
