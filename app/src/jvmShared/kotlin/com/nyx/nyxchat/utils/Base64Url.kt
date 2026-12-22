package com.nyx.nyxchat.utils

import java.util.Base64

/**
 * Base64url without padding (RFC 4648 §5), the encoding of every binary member of a descriptor.
 *
 * Decoding is strict: only the 64 URL-safe characters, no padding, and only the canonical
 * spelling, where the unused low bits of the last character are zero. Two different strings
 * therefore never decode to the same bytes, which matches the Rust `base64` crate's default that
 * the gateway decodes with. The control and verification frames use it too.
 */
internal object Base64Url {

    private val ALPHABET = Regex("[A-Za-z0-9_-]*")

    fun encode(bytes: ByteArray): String = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)

    /** The bytes [text] encodes, or null when it is not canonical unpadded base64url. */
    fun decode(text: String): ByteArray? {
        // A length of 4k + 1 leaves a character that encodes no whole byte.
        if (text.length % 4 == 1 || !ALPHABET.matches(text)) return null
        val bytes = try {
            Base64.getUrlDecoder().decode(text)
        } catch (e: IllegalArgumentException) {
            return null
        }
        return bytes.takeIf { encode(it) == text }
    }

    /** [decode], and only when the result is exactly [length] bytes. */
    fun decode(text: String, length: Int): ByteArray? = decode(text)?.takeIf { it.size == length }
}
