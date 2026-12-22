package com.nyx.nyxchat.domain.model

import com.nyx.nyxchat.TEST_PEER_BUNDLE
import com.nyx.nyxchat.TestNyxChatApplication
import com.nyx.nyxchat.utils.Base64Url
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Base64

/** Robolectric supplies a working `org.json`. */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class)
class PeerBundleTest {

    private val vectors = JSONObject(checkNotNull(javaClass.getResourceAsStream("/ratchet-v3.json")).use { String(it.readBytes(), Charsets.UTF_8) })

    private fun vector(key: String): ByteArray = Base64.getDecoder().decode(vectors.getString(key))

    private fun bundleOfVector() = PeerBundle(vector("bob_ik"), vector("bob_otk"), vector("bob_kem"), vectors.getInt("bob_caps"))

    @Test
    fun `the bundle of the v3 vector round-trips and its kh is the vector's`() {
        val bundle = bundleOfVector()

        assertArrayEquals(vector("kh"), bundle.inviteKeys().kh)
        assertEquals(bundle, PeerBundle.decode(bundle.encoded()))
        assertEquals(bundle, bundle.inviteKeys().bundleWith(vector("bob_kem")))
    }

    @Test
    fun `an rk that is not a whole canonical bundle is refused`() {
        val good = TEST_PEER_BUNDLE.encoded()
        fun edited(change: JSONObject.() -> Unit) = JSONObject(good.toString()).apply(change)

        assertNotNull(PeerBundle.decode(good))
        val refused = listOf(
            "no rk" to null,
            "version 1, no kem" to edited { remove("kem") },
            "no caps" to edited { remove("caps") },
            "caps over a byte" to edited { put("caps", 256) },
            "negative caps" to edited { put("caps", -1) },
            "fractional caps" to edited { put("caps", 0.5) },
            "caps that is a whole fraction" to edited { put("caps", 1.0) },
            "caps as a boolean" to edited { put("caps", true) },
            "caps as text" to edited { put("caps", "0") },
            "short kem" to edited { put("kem", Base64Url.encode(ByteArray(1183))) },
            "long kem" to edited { put("kem", Base64Url.encode(ByteArray(1185))) },
            "padded kem" to edited { put("kem", Base64.getUrlEncoder().encodeToString(TEST_PEER_BUNDLE.kem)) },
            "short ik" to edited { put("ik", Base64Url.encode(ByteArray(31))) },
            "short otk" to edited { put("otk", "short") },
        )
        for ((name, rk) in refused) assertNull(name, PeerBundle.decode(rk))
    }

    @Test
    fun `a fetched key opens the invite keys only when it is the one the code names`() {
        val keys = TEST_PEER_BUNDLE.inviteKeys()
        val flipped = TEST_PEER_BUNDLE.kem.copyOf().also { it[0] = (it[0] + 1).toByte() }

        assertEquals(TEST_PEER_BUNDLE, keys.bundleWith(TEST_PEER_BUNDLE.kem))
        assertNull(keys.bundleWith(flipped))
        assertNull(keys.bundleWith(TEST_PEER_BUNDLE.kem.copyOf(1183)))
        assertNull(keys.bundleWith(null))
    }

    @Test
    fun `an rk of a code holds a fingerprint and no kem`() {
        val code = TEST_PEER_BUNDLE.inviteKeys().encoded()
        assertNotNull(InviteKeys.decode(code))

        // A whole bundle has no kh, and an object with both is not one a peer of ours writes
        assertNull(InviteKeys.decode(TEST_PEER_BUNDLE.encoded()))
        assertNull(InviteKeys.decode(JSONObject(code.toString()).put("kem", Base64Url.encode(TEST_PEER_BUNDLE.kem))))
        assertNull(InviteKeys.decode(JSONObject(code.toString()).apply { remove("kh") }))
    }

    @Test
    fun `a capability byte with high bits and its own kem survive encode, decode and bundleWith`() {
        val kem = ByteArray(PeerBundle.KEM_BYTES) { (it * 7).toByte() }
        val bundle = PeerBundle(ByteArray(32) { 5 }, ByteArray(32) { 6 }, kem, 0xA5)

        assertEquals(0xA5, PeerBundle.decode(bundle.encoded())?.caps)
        val keys = InviteKeys.decode(bundle.inviteKeys().encoded())!!
        assertEquals(0xA5, keys.caps)
        assertEquals(bundle, keys.bundleWith(kem))
        // Another bundle's key, or a byte that is not the bundle's, is not the same bundle
        assertNull(keys.bundleWith(TEST_PEER_BUNDLE.kem))
        assertNotEquals(bundle, PeerBundle(bundle.ik, bundle.otk, kem, 0xA4))
    }
}
