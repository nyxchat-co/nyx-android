package com.nyx.nyxchat

import org.json.JSONObject

/**
 * The known-answer vector of the call ring token, as navia 6.1.0 ships it (`call_token_kat.json`, the fixture the
 * Rust tests and both apps replay). Alice rings Bob with [aliceRingsBob]; Bob's DID is advertised with its verifier.
 */
internal object CallTokenKat {
    private val root = JSONObject(checkNotNull(CallTokenKat::class.java.getResourceAsStream("/call_token_kat.json")) { "the call token fixture is missing" }.use { String(it.readBytes(), Charsets.UTF_8) })

    val aliceDid: String = root.getJSONObject("alice").getString("did")
    val bobDid: String = root.getJSONObject("bob").getString("did")

    /** What one direction of the vector says: who rings whom, and the token and its verifier in hex and in base64url. */
    class Ring(private val json: JSONObject) {
        val callee: String = json.getString("callee")
        val caller: String = json.getString("caller")
        val token: ByteArray = hex(json.getString("token"))
        val tokenB64Url: String = json.getString("token_b64url")
        val verifier: ByteArray = hex(json.getString("verifier"))
        val verifierB64Url: String = json.getString("verifier_b64url")
    }

    val aliceRingsBob = Ring(root.getJSONObject("alice_rings_bob"))
    val bobRingsAlice = Ring(root.getJSONObject("bob_rings_alice"))

    private fun hex(text: String): ByteArray = ByteArray(text.length / 2) { text.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
}
