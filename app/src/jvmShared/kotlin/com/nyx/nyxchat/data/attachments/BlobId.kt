package com.nyx.nyxchat.data.attachments

import com.nyx.nyxchat.utils.Base64Url

/**
 * The mediator-minted blob id (`docs/protocols/attachments.md`, "Descriptor: `navia-media/1.0/attachment`", `blob`): base64url without padding of
 * 16 random bytes, so exactly 22 characters of `[A-Za-z0-9_-]`, in the canonical spelling
 * [Base64Url] decodes.
 *
 * The id is a bearer capability: anyone who holds it can ask for a download grant. It stays
 * in the data layer and out of every log line.
 */
internal object BlobId {

    /** The id's length in characters. */
    const val LENGTH = 22

    private const val BYTES = 16

    private val PATTERN = Regex("[A-Za-z0-9_-]{$LENGTH}")

    /** Whether [text] is a blob id: 22 characters of base64url that decode canonically to 16 bytes. */
    fun isValid(text: String): Boolean = PATTERN.matches(text) && Base64Url.decode(text, BYTES) != null
}
