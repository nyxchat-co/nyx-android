package com.nyx.nyxchat.domain.invite

import com.nyx.nyxchat.TestNyxChatApplication
import com.nyx.nyxchat.domain.invite.WordCodeTestKit.hex
import com.nyx.nyxchat.utils.Base64Url
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/** [InviteSlotCodec] against the vectors of `word_code_fixture.json`: the same payload gives the same code, id, key and blob on both platforms. */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class)
class InviteSlotCodecTest {
    private val codec = InviteSlotCodec(WordCodeTestKit.fixtureArgon2)
    private val seal = WordCodeTestKit.fixture.getAsJsonObject("seal")
    private val payload = seal["payload"].asString.toByteArray(Charsets.UTF_8)
    private val code = hex(seal["c"].asString)
    private val blob = seal["blob"].asString

    @Test
    fun `a payload seals to the fixture's code, slot id and blob`() = runTest {
        val sealed = checkNotNull(codec.seal(payload, hex(seal["nonce"].asString)))

        assertArrayEquals(code, sealed.code)
        assertEquals(seal["id"].asString, sealed.id)
        assertEquals(seal["blob"].asString, sealed.blob)
        assertEquals(4134, sealed.blob.length)
    }

    @Test
    fun `a code locates the fixture's slot and opens its blob to the payload`() = runTest {
        val keys = codec.locate(code)

        assertEquals(seal["id"].asString, keys.id)
        assertEquals(seal["key"].asString, hex(keys.key))
        assertArrayEquals(payload, codec.open(code, keys, blob))
    }

    @Test
    fun `a blob whose payload differs in one byte fails the commitment`() = runTest {
        val keys = codec.locate(code)
        val plain = ByteArray(3072).also {
            it[0] = (payload.size shr 8).toByte()
            it[1] = payload.size.toByte()
            payload.copyInto(it, 2)
            it[2 + 10] = (it[2 + 10] + 1).toByte()
        }
        val nonce = hex(seal["nonce"].asString)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(keys.key, "AES"), GCMParameterSpec(128, nonce))
        cipher.updateAAD(keys.idBytes)
        val forged = Base64Url.encode(nonce + cipher.doFinal(plain))

        assertNull("the key opens it, the commitment does not", codec.open(code, keys, forged))
    }

    @Test
    fun `a blob does not open under the keys of another code or with a flipped byte`() = runTest {
        val other = codec.locate(code.copyOf().also { it[0] = (it[0] + 1).toByte() })
        val flipped = Base64Url.decode(blob)!!.also { it[100] = (it[100] + 1).toByte() }.let(Base64Url::encode)

        assertNull(codec.open(code, other, blob))
        assertNull(codec.open(code, codec.locate(code), flipped))
    }

    @Test
    fun `a payload past 3070 bytes makes no code`() = runTest {
        assertNull(codec.seal(ByteArray(InviteSlotCodec.MAX_PAYLOAD + 1)))
        assertNotNull(codec.seal(ByteArray(InviteSlotCodec.MAX_PAYLOAD)))
    }

    @Test
    fun `the payload of a code is read only with a DID, keys and a key that hashes to kh, and no name`() {
        val parsed = checkNotNull(InviteCodePayload.parse(payload))
        assertEquals(JSONObject(String(payload)).getString("did"), parsed.did)
        assertEquals(1184, parsed.kem.size)

        val withName = JSONObject(String(payload)).put("name", "Sara").toString().toByteArray()
        val otherKem = JSONObject(String(payload)).put("kem", Base64Url.encode(ByteArray(1184))).toString().toByteArray()
        assertNull(InviteCodePayload.parse(withName))
        assertNull(InviteCodePayload.parse(otherKem))
        assertNull(InviteCodePayload.parse("not json".toByteArray()))
    }
}
