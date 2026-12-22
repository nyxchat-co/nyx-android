package com.nyx.nyxchat.domain.hidden

/**
 * Makes the tag of the secret code under the data keys the key vault holds. The code is never
 * stored: a row holds `tag(salt, code)`, and a candidate matches when its tag is equal.
 */
interface HiddenCodeTagger {
    /**
     * `HMAC-SHA256(HKDF-SHA256(data keys, "nyx-hidden-code-v1"), salt || code)`, or null while no
     * keys are held (a locked app, or the keys a duress unlock destroyed). The caller zeroes it.
     */
    fun hiddenCodeTag(salt: ByteArray, code: ByteArray): ByteArray?
}
