package com.nyx.nyxchat.data.ratchet

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import uniffi.navia_core.RatchetEngine
import java.util.Base64

/**
 * Replays `ratchet-v3.json`, the file navia-ratchet's own tests replay, through the app's
 * [NaviaRatchetCrypto]: every message decrypts to its plaintext in delivery order from the
 * receiver's blob the file records with the post-quantum epoch the file records for the session
 * after it, and every negative case fails with the app's own failure.
 * The native engine does not load on the host JVM, so this runs on a device or emulator.
 */
@RunWith(AndroidJUnit4::class)
class RatchetVectorDeviceTest {

    private val vectors = JSONObject(
        InstrumentationRegistry.getInstrumentation().context.assets.open("ratchet-v3.json")
            .use { String(it.readBytes(), Charsets.UTF_8) },
    )

    private fun JSONObject.bytes(key: String): ByteArray = Base64.getDecoder().decode(getString(key))

    private fun crypto(key: ByteArray = vectors.bytes("pickle_key")) = NaviaRatchetCrypto(RatchetEngine(key))

    private fun engine() = RatchetEngine(vectors.bytes("pickle_key"))

    @Test
    fun everyMessageOfTheFileDecryptsInOrder() {
        val aliceIk = vectors.bytes("alice_ik")
        val sessionId = vectors.getString("session_id")
        engine().use { engine ->
            val crypto = NaviaRatchetCrypto(engine)
            val messages = vectors.getJSONArray("messages")
            for (n in 0 until messages.length()) {
                val step = messages.getJSONObject(n)
                val ct = step.bytes("ct")
                val session: ByteArray
                val plaintext: ByteArray
                if (n == 0) {
                    val inbound = crypto.acceptInbound(step.bytes("state"), aliceIk, ct)
                    session = inbound.session
                    plaintext = inbound.plaintext
                } else {
                    val decrypted = crypto.decrypt(step.bytes("state"), ct)
                    session = decrypted.session
                    plaintext = decrypted.plaintext
                }
                assertEquals("epoch after message $n", step.getInt("epoch").toUInt(), engine.sessionPqEpoch(session))
                assertArrayEquals("message $n", step.bytes("plaintext"), plaintext)
                assertEquals(step.getString("kind") == "pre_key", crypto.isPreKey(ct))
                if (crypto.isPreKey(ct)) assertEquals(sessionId, crypto.preKeySessionId(ct))
            }
        }
    }

    @Test
    fun theVectorsBundleStartsASessionBobAccepts() {
        crypto().use { crypto ->
            val session = crypto.startOutbound(
                vectors.bytes("alice_account"),
                vectors.bytes("bob_ik"),
                vectors.bytes("bob_otk"),
                vectors.bytes("bob_kem"),
                vectors.getInt("bob_caps"),
            )
            val sent = crypto.encrypt(session, "fresh".toByteArray())
            val got = crypto.acceptInbound(vectors.bytes("bob_account"), vectors.bytes("alice_ik"), sent.ct)
            assertEquals("fresh", String(got.plaintext))
        }
    }

    @Test
    fun everyNegativeCaseFailsWithItsCode() {
        val cases = vectors.getJSONArray("negative")
        assertTrue(cases.length() >= 5)
        for (i in 0 until cases.length()) {
            val case = cases.getJSONObject(i)
            val name = case.getString("name")
            val key = if (case.isNull("pickle_key")) vectors.bytes("pickle_key") else case.bytes("pickle_key")
            val failure = crypto(key).use { crypto ->
                try {
                    when (case.getString("op")) {
                        "accept_inbound" -> crypto.acceptInbound(case.bytes("state"), if (case.isNull("pinned_ik")) null else case.bytes("pinned_ik"), case.bytes("ct"))
                        else -> crypto.decrypt(case.bytes("state"), case.bytes("ct"))
                    }
                    null
                } catch (e: RatchetCryptoException) {
                    e.failure
                }
            }
            assertEquals(name, RatchetFailure.valueOf(case.getString("expect").uppercase()), failure)
        }
    }
}
