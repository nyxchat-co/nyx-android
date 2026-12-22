package com.nyx.nyxchat.data.prekey

import com.nyx.nyxchat.TestNyxChatApplication
import com.nyx.nyxchat.utils.Base64Url
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The frames of navia-server's `tests/fixtures/prekey/`, read and written as the mediator defines them. */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class)
class PrekeyCodecTest {

    private fun fixture(name: String): JSONObject = JSONObject(checkNotNull(javaClass.getResourceAsStream("/prekey/$name")).use { String(it.readBytes(), Charsets.UTF_8) })

    private fun bodyOf(name: String): JSONObject = fixture(name).getJSONObject("body")

    @Test
    fun `a put is written with the members the server reads`() {
        val put = bodyOf("prekey-put.json")
        val kem = checkNotNull(Base64Url.decode(put.getString("kem"), 1184))

        val members = checkNotNull(PrekeyCodec.putMembers(put.getString("did"), kem))

        assertEquals(put.getString("did"), members.getString("did"))
        assertEquals(put.getString("kem"), members.getString("kem"))
        assertEquals(setOf("did", "kem"), members.keys().asSequence().toSet())
    }

    @Test
    fun `the reply of a stored put and the reply of a get are read`() {
        val did = bodyOf("prekey-put.json").getString("did")
        val stored = bodyOf("prekey-put-reply.json").toString()
        val got = bodyOf("prekey-reply.json")

        assertEquals(PrekeyCodec.TYPE_PREKEY, fixture("prekey-reply.json").getString("type"))
        assertTrue(PrekeyCodec.isStoredReply(stored, did))
        assertFalse(PrekeyCodec.isStoredReply(stored, "did:peer:2.EzOther"))
        assertNull(PrekeyCodec.kemOf(stored, did))
        assertArrayEquals(Base64Url.decode(got.getString("kem")), PrekeyCodec.kemOf(got.toString(), did))
        assertNull(PrekeyCodec.kemOf(got.toString(), "did:peer:2.EzOther"))
    }

    @Test
    fun `a key that is not 1184 canonical bytes is not read`() {
        val got = bodyOf("prekey-reply.json")
        val did = got.getString("did")
        val kem = checkNotNull(Base64Url.decode(got.getString("kem")))

        assertNotNull(PrekeyCodec.kemOf(got.toString(), did))
        for (bad in listOf(Base64Url.encode(kem.copyOf(1183)), Base64Url.encode(kem + 0), java.util.Base64.getUrlEncoder().encodeToString(kem))) {
            assertNull(PrekeyCodec.kemOf(JSONObject(got.toString()).put("kem", bad).toString(), did))
        }
        assertNull(PrekeyCodec.putMembers(did, kem.copyOf(1183)))
    }
}
