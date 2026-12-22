package com.nyx.nyxchat.domain.invite

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.gson.JsonParser
import com.nyx.nyxchat.data.crypto.NaviaArgon2Kdf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Replays `word_code_fixture.json` through the app's [InviteSlotCodec] on Navia's real Argon2id, the derivation the unit tests
 * stand in for with a table: the code, slot id, key and blob must be the independent reference's, byte for byte.
 */
@RunWith(AndroidJUnit4::class)
class WordCodeVectorDeviceTest {
    private val context = InstrumentationRegistry.getInstrumentation().context
    private val fixture = JsonParser.parseString(
        context.assets.open("word_code_fixture.json").use { String(it.readBytes(), Charsets.UTF_8) },
    ).asJsonObject
    private val seal = fixture.getAsJsonObject("seal")
    private val codec = InviteSlotCodec(NaviaArgon2Kdf(Dispatchers.IO))
    private val code = hex(seal["c"].asString)

    @Test
    fun a_payload_seals_to_the_reference_code_slot_and_blob() = runBlocking {
        val payload = seal["payload"].asString.toByteArray(Charsets.UTF_8)

        val sealed = checkNotNull(codec.seal(payload, hex(seal["nonce"].asString)))

        assertArrayEquals(code, sealed.code)
        assertEquals(seal["id"].asString, sealed.id)
        assertEquals(seal["blob"].asString, sealed.blob)
    }

    @Test
    fun the_reference_code_locates_the_slot_and_opens_the_blob() = runBlocking {
        val keys = codec.locate(code)

        assertEquals(seal["id"].asString, keys.id)
        assertEquals(seal["key"].asString, hex(keys.key))
        assertArrayEquals(seal["payload"].asString.toByteArray(Charsets.UTF_8), codec.open(code, keys, seal["blob"].asString))
    }

    private fun hex(text: String) = ByteArray(text.length / 2) { text.substring(2 * it, 2 * it + 2).toInt(16).toByte() }

    private fun hex(bytes: ByteArray) = bytes.joinToString("") { "%02x".format(it) }
}
