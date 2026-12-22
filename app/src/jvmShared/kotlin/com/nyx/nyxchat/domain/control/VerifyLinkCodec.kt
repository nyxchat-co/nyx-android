package com.nyx.nyxchat.domain.control

import com.nyx.nyxchat.domain.invite.InviteLinkCodec
import com.nyx.nyxchat.utils.Base64Url
import java.net.URI
import java.net.URISyntaxException

/**
 * What a verification link names: the fingerprint of the DID of the device that made it, and that of
 * the DID it was made for (`ContactFingerprint.fp`). The link holds no DID and no nonce, so it
 * connects nothing and means nothing to anyone outside the chat it belongs to.
 */
class VerifyLink(val sender: ByteArray, val receiver: ByteArray) {
    // Fingerprints of the DIDs of a chat
    override fun toString(): String = "VerifyLink"
}

/**
 * The verification link, `https://<INVITE_HOST>/v#<payload>`, with the payload of
 * [ContactFingerprint.linkPayload]: version `0x01`, then the sender's fingerprint, then the
 * recipient's. The payload sits in the fragment, so the host that serves the page never sees it.
 *
 * [decode] reads text a stranger chose: it takes one exact host and path and a payload of exactly
 * the right size, returns null for anything else, and never throws or logs the input.
 */
object VerifyLinkCodec {

    const val VERIFY_PATH = "/v"

    /** A payload is 1 + 2 * 32 bytes, 87 characters; the bound leaves room for nothing else. */
    private const val MAX_FRAGMENT_LENGTH = 96
    private const val MAX_URI_LENGTH = 256 + MAX_FRAGMENT_LENGTH
    private const val SCHEME = "https"
    private const val VERSION: Byte = 0x01
    private val WHITESPACE = Regex("\\s+")

    /** The link [mine] sends to [theirs], both pairwise DIDs of one chat. */
    fun encode(mine: String, theirs: String): String = "$SCHEME://${InviteLinkCodec.INVITE_HOST}$VERIFY_PATH#${ContactFingerprint.linkPayload(mine, theirs)}"

    /**
     * Whether [text] holds a verification link as one of its words. Sharing one into Nyx is refused:
     * a link only verifies from the outside channel it was sent over, and one passed on through a
     * Nyx chat would say nothing about who sent it.
     */
    fun appearsIn(text: String): Boolean = text.contains("$VERIFY_PATH#") && text.split(WHITESPACE).any { decode(it.trim('<', '>', '(', ')', '.', ',', ';')) != null }

    /**
     * Whether opening [uri] would reach Nyx's own verification page, whatever its spelling or
     * payload: the scheme and host are compared without regard to case, as the system does when it
     * picks the app for a link. Nothing opened from inside a chat may do that. It never throws, and
     * an address it cannot parse that names the host counts as a yes.
     */
    fun pointsAtVerification(uri: String): Boolean {
        val parsed = try {
            URI(uri.trim())
        } catch (e: URISyntaxException) {
            return uri.contains(InviteLinkCodec.INVITE_HOST, ignoreCase = true)
        }
        val web = parsed.scheme.equals(SCHEME, ignoreCase = true) || parsed.scheme.equals("http", ignoreCase = true)
        return web && parsed.host.equals(InviteLinkCodec.INVITE_HOST, ignoreCase = true) && parsed.rawPath == VERIFY_PATH
    }

    /** The fingerprints inside [uri], or null when it is not a verification link. */
    fun decode(uri: String): VerifyLink? {
        if (uri.length > MAX_URI_LENGTH) return null
        val parsed = try {
            URI(uri)
        } catch (e: URISyntaxException) {
            return null
        }
        if (parsed.scheme != SCHEME || parsed.host != InviteLinkCodec.INVITE_HOST) return null
        if (parsed.port != -1 || parsed.rawUserInfo != null || parsed.rawQuery != null) return null
        if (parsed.rawPath != VERIFY_PATH) return null
        val fragment = parsed.rawFragment ?: return null
        if (fragment.isEmpty() || fragment.length > MAX_FRAGMENT_LENGTH) return null
        val bytes = Base64Url.decode(fragment, 1 + 2 * ContactFingerprint.FP_BYTES) ?: return null
        if (bytes[0] != VERSION) return null
        val sender = bytes.copyOfRange(1, 1 + ContactFingerprint.FP_BYTES)
        val receiver = bytes.copyOfRange(1 + ContactFingerprint.FP_BYTES, bytes.size)
        return VerifyLink(sender, receiver)
    }
}
