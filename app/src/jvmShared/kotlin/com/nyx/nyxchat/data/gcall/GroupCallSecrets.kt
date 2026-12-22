package com.nyx.nyxchat.data.gcall

import com.nyx.nyxchat.data.attachments.crypto.Hkdf
import com.nyx.nyxchat.utils.Base64Url
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * What a call's 32-byte `secret` becomes (`docs/protocols/group-calls.md`, "Group frames"): HKDF-SHA256 with an empty salt and
 * the `info` words below. `docs/protocols/group-calls-vectors.json` pins every output, and the iOS app
 * checks the same file.
 */
internal object GroupCallSecrets {

    const val SECRET_BYTES = 32
    private const val INFO_JOIN = "navia/gcall-join/1"
    private const val INFO_ROOM = "navia/gcall-room/1"
    private const val INFO_PID = "navia/gcall-pid/1"
    private const val INFO_SALT = "navia/gcall-salt/1"
    private const val INFO_VERIFIER = "navia/gcall-verifier/1"
    private const val NONCE_BYTES = 8
    private const val TAG_BYTES = 8

    private val random = SecureRandom()

    fun newSecret(): ByteArray = ByteArray(SECRET_BYTES).also(random::nextBytes)

    /** The token the join request proves knowledge of the secret with. */
    fun joinToken(secret: ByteArray): ByteArray = derive(secret, INFO_JOIN)

    /** The room id: 32 lowercase hex characters, the first 16 bytes of the derivation. */
    fun room(secret: ByteArray): String = hex(derive(secret, INFO_ROOM).copyOf(16))

    /** The key a participant id's tag is made under. */
    fun pidKey(secret: ByteArray): ByteArray = derive(secret, INFO_PID)

    /** The key of the data channel's outer layer ([GroupCallEnvelope]). */
    fun dcKey(secret: ByteArray): ByteArray = derive(secret, GroupCallEnvelope.INFO)

    /** The salt FrameCryptor's key ratchet runs under. */
    fun ratchetSalt(secret: ByteArray): ByteArray = derive(secret, INFO_SALT)

    /** What `gcall-open` carries as `room_auth`: base64url of SHA-256 of the verifier label and the join token. */
    fun roomAuth(joinToken: ByteArray): String = Base64Url.encode(
        MessageDigest.getInstance("SHA-256").run {
            update(INFO_VERIFIER.toByteArray(Charsets.US_ASCII))
            digest(joinToken)
        },
    )

    /** `hex(nonce ‖ tag)`: a new pseudonym for [groupDid], 8 random bytes of nonce and 8 of tag. */
    fun newPid(secret: ByteArray, groupDid: String): String {
        val nonce = ByteArray(NONCE_BYTES).also(random::nextBytes)
        return pidOf(secret, nonce, groupDid)
    }

    /** The pid [nonce] and [groupDid] make; the vector file pins it. */
    fun pidOf(secret: ByteArray, nonce: ByteArray, groupDid: String): String = hex(nonce + tag(pidKey(secret), nonce, groupDid))

    /**
     * Which of [roster] [pid] belongs to, by checking its tag against each of them; null for a pid that
     * is not 32 hex characters or that none of them made. The server cannot do this: it never has the key.
     */
    fun memberOf(secret: ByteArray, pid: String, roster: Collection<String>): String? {
        val bytes = unhex(pid) ?: return null
        if (bytes.size != NONCE_BYTES + TAG_BYTES) return null
        val nonce = bytes.copyOfRange(0, NONCE_BYTES)
        val tag = bytes.copyOfRange(NONCE_BYTES, bytes.size)
        val key = pidKey(secret)
        return roster.firstOrNull { MessageDigest.isEqual(tag, tag(key, nonce, it)) }
    }

    private fun tag(key: ByteArray, nonce: ByteArray, groupDid: String): ByteArray {
        val mac = Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(key, "HmacSHA256")) }
        mac.update(nonce)
        return mac.doFinal(groupDid.toByteArray(Charsets.UTF_8)).copyOf(TAG_BYTES)
    }

    private fun derive(secret: ByteArray, info: String): ByteArray {
        require(secret.size == SECRET_BYTES) { "a call secret is $SECRET_BYTES bytes" }
        return Hkdf.expand(Hkdf.extract(ByteArray(0), secret), info.toByteArray(Charsets.US_ASCII), 32)
    }

    fun hex(bytes: ByteArray): String = bytes.joinToString("") { "%02x".format(it) }

    fun unhex(text: String): ByteArray? {
        if (text.length % 2 != 0 || !text.all { it in '0'..'9' || it in 'a'..'f' }) return null
        return ByteArray(text.length / 2) { text.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
    }
}
