package com.nyx.nyxchat.domain.invite

import com.nyx.nyxchat.constants.AppConstants
import com.nyx.nyxchat.domain.crypto.Argon2Kdf
import com.nyx.nyxchat.domain.crypto.Argon2Params
import com.nyx.nyxchat.domain.model.InviteKeys
import com.nyx.nyxchat.domain.model.PeerBundle
import com.nyx.nyxchat.utils.Base64Url
import org.json.JSONObject
import java.security.GeneralSecurityException
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import javax.inject.Inject
import javax.inject.Singleton

/** A sealed code: its 10 bytes, the slot id to put it under and the blob to put. The caller wipes [code]. */
class SealedCode(val code: ByteArray, val id: String, val blob: String) {
    override fun toString(): String = "SealedCode"
}

/** What a code names at the mediator: the 16-byte slot id and the key that opens the blob. The caller wipes both. */
class SlotKeys(val idBytes: ByteArray, val key: ByteArray) {
    val id: String get() = Base64Url.encode(idBytes)

    override fun toString(): String = "SlotKeys"
}

/** The invite a one-time code carries: the QR payload without a name, and with the ML-KEM key itself. */
class InviteCodePayload(val did: String, val nonce: String, val keys: InviteKeys, val kem: ByteArray) {
    override fun toString(): String = "InviteCodePayload"

    companion object {
        /** The JSON of a code's invite: `{did, nonce, rk: {ik, otk, caps, kh}, kem, s}`, `s` being 16 random bytes that make equal invites differ. */
        fun encode(did: String, nonce: String, bundle: PeerBundle, salt: ByteArray): ByteArray = JSONObject()
            .put("did", did)
            .put("nonce", nonce)
            .put("rk", bundle.inviteKeys().encoded())
            .put("kem", Base64Url.encode(bundle.kem))
            .put("s", Base64Url.encode(salt))
            .toString()
            .toByteArray(Charsets.UTF_8)

        /**
         * Reads an opened payload strictly: a DID, a nonce, keys, a 1184-byte ML-KEM key that hashes to the keys' `kh`,
         * and no name. Null for anything else.
         */
        fun parse(bytes: ByteArray): InviteCodePayload? {
            val json = try {
                JSONObject(String(bytes, Charsets.UTF_8))
            } catch (e: org.json.JSONException) {
                return null
            }
            val did = json.optString("did")
            if (!did.startsWith(AppConstants.Invite.DID_PEER_PREFIX) || did.length <= AppConstants.Invite.DID_PEER_PREFIX.length) return null
            val nonce = json.optString("nonce")
            if (!Regex("^[0-9a-f]{${AppConstants.Invite.NONCE_HEX_LENGTH}}$").matches(nonce)) return null
            if (json.has("name")) return null
            val keys = InviteKeys.decode(json.optJSONObject("rk")) ?: return null
            val kem = Base64Url.decode(json.optString("kem"), PeerBundle.KEM_BYTES) ?: return null
            if (keys.bundleWith(kem) == null) return null
            return InviteCodePayload(did, nonce, keys, kem)
        }
    }
}

/**
 * The sealing of a one-time word code (`docs/protocols/word-codes.md`). The invite's payload is padded to 3072 bytes
 * and committed to by an Argon2id hash whose first 10 bytes are the code; a second Argon2id of the code gives the
 * slot id the mediator knows it by and the key that seals the blob. The mediator sees an id and a fixed-size
 * ciphertext, a code holder can take the slot but cannot put another invite under the same code, and guessing a code
 * costs 2^80 memory-hard runs.
 *
 * The two Argon2id runs of a call are sequential, 64 MiB each, through [Argon2Kdf] (Navia's, off the main thread).
 */
@Singleton
class InviteSlotCodec @Inject constructor(private val argon2: Argon2Kdf) {
    private val random = SecureRandom()

    /** Seals [payload] under a fresh nonce; null when it is over [MAX_PAYLOAD] bytes, which no code can carry. */
    suspend fun seal(payload: ByteArray, nonce: ByteArray = ByteArray(NONCE_BYTES).also(random::nextBytes)): SealedCode? {
        if (payload.size > MAX_PAYLOAD) return null
        val plain = ByteArray(PLAIN_BYTES)
        plain[0] = (payload.size shr 8).toByte()
        plain[1] = payload.size.toByte()
        payload.copyInto(plain, 2)
        var code: ByteArray? = null
        var keys: SlotKeys? = null
        try {
            code = commit(plain)
            keys = locate(code)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(keys.key, "AES"), GCMParameterSpec(TAG_BITS, nonce))
            cipher.updateAAD(keys.idBytes)
            val sealed = SealedCode(code, keys.id, Base64Url.encode(nonce + cipher.doFinal(plain)))
            // The caller owns the code now
            code = null
            return sealed
        } finally {
            code?.fill(0)
            keys?.idBytes?.fill(0)
            keys?.key?.fill(0)
            plain.fill(0)
        }
    }

    suspend fun locate(code: ByteArray): SlotKeys {
        val prk = argon2.derive(code, LOCATE_SALT, PARAMS)
        try {
            return SlotKeys(hmac(prk, "id").copyOf(ID_BYTES), hmac(prk, "key"))
        } finally {
            prk.fill(0)
        }
    }

    /**
     * The payload [blob] holds, or null when it does not open under [keys] or does not commit to [code]. The commitment
     * is checked before any byte of the payload is used.
     */
    suspend fun open(code: ByteArray, keys: SlotKeys, blob: String): ByteArray? {
        val bytes = Base64Url.decode(blob, BLOB_BYTES) ?: return null
        val plain = try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(keys.key, "AES"), GCMParameterSpec(TAG_BITS, bytes, 0, NONCE_BYTES))
            cipher.updateAAD(keys.idBytes)
            cipher.doFinal(bytes, NONCE_BYTES, bytes.size - NONCE_BYTES)
        } catch (e: GeneralSecurityException) {
            return null
        }
        try {
            val length = (plain[0].toInt() and 0xff shl 8) or (plain[1].toInt() and 0xff)
            if (plain.size != PLAIN_BYTES || length > MAX_PAYLOAD) return null
            val committed = commit(plain)
            try {
                return if (MessageDigest.isEqual(committed, code)) plain.copyOfRange(2, 2 + length) else null
            } finally {
                committed.fill(0)
            }
        } finally {
            plain.fill(0)
        }
    }

    private suspend fun commit(plain: ByteArray): ByteArray {
        val pass = MessageDigest.getInstance("SHA-256").digest(COMMIT_LABEL + plain)
        val full = argon2.derive(pass, COMMIT_SALT, PARAMS)
        try {
            return full.copyOf(CODE_BYTES)
        } finally {
            pass.fill(0)
            full.fill(0)
        }
    }

    private fun hmac(key: ByteArray, label: String): ByteArray = Mac.getInstance("HmacSHA256").run {
        init(SecretKeySpec(key, "HmacSHA256"))
        doFinal(label.toByteArray(Charsets.UTF_8))
    }

    companion object {
        const val CODE_BYTES = 10
        const val PLAIN_BYTES = 3072

        /** The longest payload: the 2-byte length takes the rest of [PLAIN_BYTES]. */
        const val MAX_PAYLOAD = PLAIN_BYTES - 2
        const val BLOB_BYTES = 12 + PLAIN_BYTES + 16
        private const val NONCE_BYTES = 12
        private const val TAG_BITS = 128
        private const val ID_BYTES = 16
        private val PARAMS = Argon2Params(memoryKib = 65536, iterations = 3, parallelism = 1)
        private val COMMIT_LABEL = "nyx-code/1 commit".toByteArray(Charsets.UTF_8)
        private val COMMIT_SALT = "nyx-code/1/commit".toByteArray(Charsets.UTF_8)
        private val LOCATE_SALT = "nyx-code/1/locate".toByteArray(Charsets.UTF_8)
    }
}
