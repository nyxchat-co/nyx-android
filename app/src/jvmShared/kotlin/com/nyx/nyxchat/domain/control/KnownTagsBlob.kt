package com.nyx.nyxchat.domain.control

import com.nyx.nyxchat.utils.Base64Url
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * The sealed set of recognition tags a QR or link invite publishes at the mediator beside its ML-KEM
 * key (`docs/protocols/whistles.md`, "Contact verification"): an open slot of `slot/1` that anyone
 * may read and nobody can take.
 *
 * - `k = SHA-256("nyx-known/3 locate" || 0x00 || code_did || 0x00 || nonce)`, UTF-8.
 * - `id = HMAC-SHA256(k, "id")[0..16]` is the slot id and `key = HMAC-SHA256(k, "key")` the AES-256
 *   key. The nonce is 128 random bits, so no memory-hard hash is needed: the mediator cannot guess a
 *   code it never saw.
 * - The blob is `n12 || AES-256-GCM(set) || tag16` with `aad = id`, in unpadded base64url:
 *   [KnownTags.BYTE_COUNT] + 28 bytes, 4134 characters, the size of a word-code slot.
 *
 * A holder of the code opens it, and so does anyone who read the code; what it reveals is whether the
 * reader holds one of the owner's chats, to the reader alone.
 */
object KnownTagsBlob {

    /** What a code names at the mediator: the slot [id], as `slot/1` writes it, and the key. */
    class Locator internal constructor(val id: String, internal val idBytes: ByteArray, internal val key: ByteArray) {
        override fun toString(): String = "KnownTagsBlob.Locator"
    }

    private const val LOCATE_CONTEXT = "nyx-known/3 locate"
    private const val NONCE_BYTES = 12
    private const val TAG_BYTES = 16
    private const val ID_BYTES = 16

    fun locate(codeDid: String, nonce: String): Locator {
        val k = MessageDigest.getInstance("SHA-256").apply {
            update(LOCATE_CONTEXT.toByteArray(Charsets.UTF_8))
            update(0)
            update(codeDid.toByteArray(Charsets.UTF_8))
            update(0)
        }.digest(nonce.toByteArray(Charsets.UTF_8))
        val idBytes = hmac(k, "id").copyOf(ID_BYTES)
        return Locator(Base64Url.encode(idBytes), idBytes, hmac(k, "key"))
    }

    /** The blob of [set], [KnownTags.BYTE_COUNT] bytes, sealed under [locator]. */
    fun seal(set: ByteArray, locator: Locator, nonce: ByteArray = ByteArray(NONCE_BYTES).also(SecureRandom()::nextBytes)): String {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(locator.key, "AES"), GCMParameterSpec(TAG_BYTES * 8, nonce))
        cipher.updateAAD(locator.idBytes)
        return Base64Url.encode(nonce + cipher.doFinal(set))
    }

    /** The set [blob] holds, or null when it is not a blob of the right size that opens under [locator]. */
    fun open(blob: String, locator: Locator): KnownTags? {
        val bytes = Base64Url.decode(blob, NONCE_BYTES + KnownTags.BYTE_COUNT + TAG_BYTES) ?: return null
        return try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(locator.key, "AES"), GCMParameterSpec(TAG_BYTES * 8, bytes, 0, NONCE_BYTES))
            cipher.updateAAD(locator.idBytes)
            KnownTags.of(cipher.doFinal(bytes, NONCE_BYTES, bytes.size - NONCE_BYTES))
        } catch (e: java.security.GeneralSecurityException) {
            null
        }
    }

    private fun hmac(key: ByteArray, label: String): ByteArray = Mac.getInstance("HmacSHA256").apply {
        init(SecretKeySpec(key, "HmacSHA256"))
    }.doFinal(label.toByteArray(Charsets.UTF_8))
}
